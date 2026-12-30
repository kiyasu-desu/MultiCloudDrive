package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.dto.DedupCleanRequest;
import com.multiclouddrive.dedup.dto.DedupCleanResponse;
import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.dedup.service.DedupCleanService;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 冗余副本安全清洗服务实现
 * <p>严格遵守全局锁序 {@code virtual_node -> dedup_group_item}，先锁全部受影响簇的兄弟节点与活跃祖先，
 * 再锁成员状态行校验「每簇至少保留 1 份完整活跃链路副本」，最后复用回收站软删除写 {@code DEDUP_CLEAN} 快照。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DedupCleanServiceImpl implements DedupCleanService {

    /**
     * 合法主键 ID 最小值
     */
    private static final long MIN_VALID_ID = 1L;

    /**
     * 祖先链追溯最大深度上限（与递归 CTE 对齐）
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 查重冗余簇成员表 Mapper
     */
    private final DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 查重冗余簇表 Mapper
     */
    private final DedupGroupMapper dedupGroupMapper;

    /**
     * 虚拟节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    /**
     * 虚拟回收站批量软删除服务
     */
    private final RecycleSoftDeleteService recycleSoftDeleteService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DedupCleanResponse cleanItems(DedupCleanRequest request) {
        List<Long> uniqueItemIds = validateAndDeduplicateItemIds(request);

        // 第一步：无锁预查受影响簇与兄弟节点集合，用于按全局锁序一次性锁定 virtual_node
        List<DedupGroupItem> previewItems = dedupGroupItemMapper.selectByIds(uniqueItemIds);
        if (previewItems == null || previewItems.size() != uniqueItemIds.size()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "部分待清理的冗余项不存在");
        }
        Set<Long> affectedGroupIds = new TreeSet<>();
        for (DedupGroupItem item : previewItems) {
            affectedGroupIds.add(item.getGroupId());
        }
        Map<Long, DedupGroup> groupById = loadAndValidateSameTaskGroups(affectedGroupIds);
        Long taskId = groupById.values().iterator().next().getTaskId();

        List<DedupGroupItem> previewSiblings = dedupGroupItemMapper.selectByGroupIds(affectedGroupIds);
        Set<Long> allSiblingNodeIds = new TreeSet<>();
        for (DedupGroupItem sibling : previewSiblings) {
            if (sibling != null && sibling.getVirtualNodeId() != null) {
                allSiblingNodeIds.add(sibling.getVirtualNodeId());
            }
        }
        if (allSiblingNodeIds.isEmpty()) {
            throw new BusinessException(ErrorCode.CONFLICT, "待清理的冗余副本已不在活跃状态，请刷新后重试");
        }

        // 第二步：先锁 virtual_node（按 id ASC），再锁 dedup_group_item（按 id ASC）
        Map<Long, VirtualNode> lockedNodesById = indexNodes(
            virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(allSiblingNodeIds, null)
        );
        List<DedupGroupItem> lockedSiblings = dedupGroupItemMapper.selectByGroupIdsForUpdate(affectedGroupIds);
        Map<Long, DedupGroupItem> lockedItemById = HashMap.newHashMap(lockedSiblings.size());
        Map<Long, List<DedupGroupItem>> siblingsByGroupId = new LinkedHashMap<>();
        for (DedupGroupItem item : lockedSiblings) {
            lockedItemById.put(item.getId(), item);
            siblingsByGroupId.computeIfAbsent(item.getGroupId(), key -> new ArrayList<>()).add(item);
        }

        Set<Long> targetNodeIdSet = new LinkedHashSet<>(uniqueItemIds.size());
        for (Long itemId : uniqueItemIds) {
            DedupGroupItem lockedItem = lockedItemById.get(itemId);
            if (lockedItem == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "部分待清理的冗余项不存在");
            }
            VirtualNode targetNode = lockedNodesById.get(lockedItem.getVirtualNodeId());
            if (!isLiveActiveFile(targetNode, lockedNodesById)) {
                throw new BusinessException(ErrorCode.CONFLICT, "选中的冗余副本已不在活跃状态，请刷新列表后重试");
            }
            targetNodeIdSet.add(targetNode.getId());
        }

        // 第三步：逐簇校验至少保留 1 份完整活跃副本，计算 KEPT 项、脏态复位项与物理对象去重释放空间
        List<Long> keptItemIds = new ArrayList<>();
        List<Long> resetPendingItemIds = new ArrayList<>();
        long estimatedReclaimableBytes = 0L;
        for (Long groupId : affectedGroupIds) {
            DedupGroup group = groupById.get(groupId);
            List<DedupGroupItem> siblings = siblingsByGroupId.getOrDefault(groupId, List.of());
            List<DedupGroupItem> survivingActive = new ArrayList<>(siblings.size());
            Set<Long> beforeFoIds = new HashSet<>();
            Set<Long> afterFoIds = new HashSet<>();
            for (DedupGroupItem sibling : siblings) {
                VirtualNode node = lockedNodesById.get(sibling.getVirtualNodeId());
                if (!isLiveActiveFile(node, lockedNodesById)) {
                    continue;
                }
                if (node.getFileObjectId() != null) {
                    beforeFoIds.add(node.getFileObjectId());
                }
                if (!targetNodeIdSet.contains(node.getId())) {
                    survivingActive.add(sibling);
                    if (node.getFileObjectId() != null) {
                        afterFoIds.add(node.getFileObjectId());
                    }
                }
            }
            if (survivingActive.isEmpty()) {
                throw new BusinessException(ErrorCode.CONFLICT, "每个冗余簇至少须保留 1 份活跃副本，禁止整组全删");
            }
            if (survivingActive.size() == 1) {
                keptItemIds.add(survivingActive.getFirst().getId());
            } else {
                // 若仍有多份活跃副本且历史遗留 KEPT/CLEANED 状态，顺带复位回 PENDING 保持语义一致
                for (DedupGroupItem survivor : survivingActive) {
                    if (survivor.getActionStatus() != DedupItemActionStatus.PENDING) {
                        resetPendingItemIds.add(survivor.getId());
                    }
                }
            }
            long fileSize = group.getFileSize() != null ? Math.max(0L, group.getFileSize()) : 0L;
            int freedObjects = Math.max(0, beforeFoIds.size() - afterFoIds.size());
            estimatedReclaimableBytes = Math.addExact(
                estimatedReclaimableBytes, Math.multiplyExact((long) freedObjects, fileSize)
            );
        }

        // 第四步：复用回收站批量软删除写入 DEDUP_CLEAN 操作快照，并原子更新成员处置状态
        RecycleSoftDeleteResponse softDeleteResp = recycleSoftDeleteService.softDeleteNodes(
            new ArrayList<>(targetNodeIdSet), OperationType.DEDUP_CLEAN
        );
        dedupGroupItemMapper.updateActionStatusByIds(uniqueItemIds, DedupItemActionStatus.CLEANED);
        if (!keptItemIds.isEmpty()) {
            dedupGroupItemMapper.updateActionStatusByIds(keptItemIds, DedupItemActionStatus.KEPT);
        }
        if (!resetPendingItemIds.isEmpty()) {
            dedupGroupItemMapper.updateActionStatusByIds(resetPendingItemIds, DedupItemActionStatus.PENDING);
        }
        log.info("冗余副本安全清洗完成: taskId={}, batchId={}, cleaned={}, groups={}, estimatedBytes={}",
            taskId, softDeleteResp.batchId(), uniqueItemIds.size(), affectedGroupIds.size(), estimatedReclaimableBytes);
        return new DedupCleanResponse(
            taskId, softDeleteResp.batchId(), uniqueItemIds.size(), affectedGroupIds.size(), estimatedReclaimableBytes
        );
    }

    private List<Long> validateAndDeduplicateItemIds(DedupCleanRequest request) {
        if (request == null || request.itemIds() == null || request.itemIds().isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "待清理项列表不能为空");
        }
        if (request.itemIds().size() > DedupCleanRequest.MAX_BATCH_CLEAN_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次批量清理项数不能超过 200");
        }
        Set<Long> uniqueIds = LinkedHashSet.newLinkedHashSet(request.itemIds().size());
        for (Long id : request.itemIds()) {
            if (id == null || id < MIN_VALID_ID) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "清理项 ID 非法");
            }
            uniqueIds.add(id);
        }
        return new ArrayList<>(uniqueIds);
    }

    private Map<Long, DedupGroup> loadAndValidateSameTaskGroups(Set<Long> groupIds) {
        List<DedupGroup> groups = dedupGroupMapper.selectByIds(groupIds);
        if (groups == null || groups.size() != groupIds.size()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "部分关联的冗余簇不存在");
        }
        Map<Long, DedupGroup> groupById = HashMap.newHashMap(groups.size());
        Long expectedTaskId = null;
        for (DedupGroup group : groups) {
            if (expectedTaskId == null) {
                expectedTaskId = group.getTaskId();
            } else if (!expectedTaskId.equals(group.getTaskId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "单次清理仅允许操作同一查重任务下的冗余副本");
            }
            groupById.put(group.getId(), group);
        }
        return groupById;
    }

    private Map<Long, VirtualNode> indexNodes(List<VirtualNode> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return Map.of();
        }
        Map<Long, VirtualNode> byId = HashMap.newHashMap(nodes.size());
        for (VirtualNode node : nodes) {
            if (node != null && node.getId() != null) {
                byId.put(node.getId(), node);
            }
        }
        return byId;
    }

    private boolean isLiveActiveFile(VirtualNode node, Map<Long, VirtualNode> lockedNodesById) {
        if (node == null
            || node.getNodeType() != VirtualNodeType.FILE
            || node.getStatus() != VirtualNodeStatus.ACTIVE) {
            return false;
        }
        Set<Long> visited = new HashSet<>();
        visited.add(node.getId());
        Long parentId = node.getParentId();
        int depth = 0;
        while (parentId != null && parentId != VfsPathSupport.ROOT_PARENT_ID) {
            if (parentId < VfsPathSupport.ROOT_PARENT_ID || depth >= MAX_ANCESTOR_DEPTH || !visited.add(parentId)) {
                return false;
            }
            VirtualNode ancestor = lockedNodesById.get(parentId);
            if (ancestor == null) {
                // READ COMMITTED EPQ 防护：等锁期间兄弟节点若被并发迁入/还原到新活跃目录，立即报 409 避免误标 KEPT
                VirtualNode liveAncestor = virtualNodeMapper.selectById(parentId);
                if (liveAncestor != null
                    && liveAncestor.getNodeType() == VirtualNodeType.DIR
                    && liveAncestor.getStatus() == VirtualNodeStatus.ACTIVE) {
                    throw new BusinessException(ErrorCode.CONFLICT, "目录结构正在被并发修改，请刷新后重试");
                }
                return false;
            }
            if (ancestor.getNodeType() != VirtualNodeType.DIR
                || ancestor.getStatus() != VirtualNodeStatus.ACTIVE) {
                return false;
            }
            parentId = ancestor.getParentId();
            depth++;
        }
        return parentId != null;
    }
}
