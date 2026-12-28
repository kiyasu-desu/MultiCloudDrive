package com.multiclouddrive.vfs.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.SqlStateUtils;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse.BreadcrumbItem;
import com.multiclouddrive.vfs.dto.VfsDirectoryItem;
import com.multiclouddrive.vfs.dto.VfsMkdirRequest;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.VfsTreeService;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 逻辑虚拟目录树浏览与建目录服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VfsTreeServiceImpl implements VfsTreeService {

    /**
     * 祖先目录链最大允许深度（与 {@code VARCHAR(2048)} 最短路径 {@code /a} 理论层数上限对齐）
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 逻辑根目录面包屑展示名称
     */
    private static final String ROOT_BREADCRUMB_NAME = "根目录";

    /**
     * 按名称排序字段标识
     */
    private static final String SORT_BY_NAME = "name";

    /**
     * 按文件大小排序字段标识
     */
    private static final String SORT_BY_SIZE = "size";

    /**
     * 按更新时间排序字段标识
     */
    private static final String SORT_BY_UPDATED_AT = "updatedAt";

    /**
     * 升序排序方向标识
     */
    private static final String SORT_ORDER_ASC = "asc";

    /**
     * 降序排序方向标识
     */
    private static final String SORT_ORDER_DESC = "desc";

    /**
     * 目录节点排序优先级
     */
    private static final int DIR_SORT_PRIORITY = 0;

    /**
     * 文件节点排序优先级
     */
    private static final int FILE_SORT_PRIORITY = 1;

    /**
     * 默认空字节大小
     */
    private static final long DEFAULT_SORT_SIZE = 0L;

    /**
     * 虚拟节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    @Override
    public VfsChildrenResponse listChildren(
        Long parentId,
        String keyword,
        VirtualNodeType nodeType,
        String sortBy,
        String sortOrder
    ) {
        long effectiveParentId = parentId != null ? parentId : VfsPathSupport.ROOT_PARENT_ID;
        VfsPathSupport.validateParentId(effectiveParentId);
        String normalizedSortBy = normalizeSortBy(sortBy);
        boolean descending = isDescendingOrder(sortOrder);
        String normalizedKeyword = normalizeKeyword(keyword);

        List<BreadcrumbItem> breadcrumbs = buildBreadcrumbs(effectiveParentId);
        String currentPath = breadcrumbs.getLast().logicalPath();

        List<VfsNodeProjection> rawChildren = virtualNodeMapper.selectActiveChildrenWithMeta(effectiveParentId);
        if (rawChildren == null || rawChildren.isEmpty()) {
            return new VfsChildrenResponse(effectiveParentId, currentPath, breadcrumbs, List.of());
        }

        List<VfsNodeProjection> filtered = new ArrayList<>(rawChildren.size());
        for (VfsNodeProjection item : rawChildren) {
            if (matchesFilter(item, normalizedKeyword, nodeType)) {
                filtered.add(item);
            }
        }
        filtered.sort(buildNodeComparator(normalizedSortBy, descending));

        List<VfsNodeResponse> items = new ArrayList<>(filtered.size());
        for (VfsNodeProjection projection : filtered) {
            items.add(VfsNodeResponse.from(projection));
        }
        return new VfsChildrenResponse(effectiveParentId, currentPath, breadcrumbs, items);
    }

    @Override
    public List<VfsDirectoryItem> listDirectories() {
        List<VirtualNode> directories = virtualNodeMapper.selectAllActiveDirectories();
        if (directories == null || directories.isEmpty()) {
            return List.of();
        }
        List<VfsDirectoryItem> result = new ArrayList<>(directories.size());
        for (VirtualNode directory : directories) {
            result.add(VfsDirectoryItem.from(directory));
        }
        return result;
    }

    @Override
    public VfsNodeResponse getNodeDetail(Long nodeId) {
        VfsPathSupport.validateNodeId(nodeId);
        VfsNodeProjection projection = virtualNodeMapper.selectActiveNodeWithMetaById(nodeId);
        if (projection == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "虚拟节点不存在或已失效");
        }
        Long parentId = projection.getParentId();
        if (parentId != null && parentId > VfsPathSupport.ROOT_PARENT_ID) {
            List<VirtualNode> ancestors = virtualNodeMapper.selectActiveAncestors(parentId);
            if (!isValidDirectoryAncestorChain(ancestors, parentId)) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "虚拟节点或其上级目录已失效");
            }
        }
        return VfsNodeResponse.from(projection);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public VfsNodeResponse createDirectory(VfsMkdirRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "新建目录参数不能为空");
        }
        long parentId = request.effectiveParentId();
        VfsPathSupport.validateParentId(parentId);
        String normalizedName = VfsPathSupport.normalizeAndValidateName(request.name());
        String parentPath = resolveAndLockParentPath(parentId);
        String logicalPath = VfsPathSupport.joinLogicalPath(parentPath, normalizedName);

        VirtualNode existing = virtualNodeMapper.selectActiveByParentIdAndName(parentId, normalizedName);
        if (existing != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前目录下已存在同名节点: " + normalizedName);
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode directory = new VirtualNode();
        directory.setParentId(parentId);
        directory.setNodeType(VirtualNodeType.DIR);
        directory.setName(normalizedName);
        directory.setLogicalPath(logicalPath);
        directory.setFileObjectId(null);
        directory.setStatus(VirtualNodeStatus.ACTIVE);
        directory.setCreatedAt(now);
        directory.setUpdatedAt(now);

        try {
            virtualNodeMapper.insert(directory);
        } catch (DataIntegrityViolationException ex) {
            if (SqlStateUtils.isUniqueViolation(ex)) {
                throw new BusinessException(ErrorCode.CONFLICT, "当前目录下已存在同名节点: " + normalizedName);
            }
            throw ex;
        }

        log.info("创建虚拟目录成功: id={}, parentId={}, path={}", directory.getId(), parentId, logicalPath);
        return VfsNodeResponse.fromDirectory(directory);
    }

    private List<BreadcrumbItem> buildBreadcrumbs(long parentId) {
        BreadcrumbItem rootItem = new BreadcrumbItem(
            VfsPathSupport.ROOT_PARENT_ID,
            ROOT_BREADCRUMB_NAME,
            VfsPathSupport.ROOT_PATH
        );
        if (parentId == VfsPathSupport.ROOT_PARENT_ID) {
            return List.of(rootItem);
        }
        List<VirtualNode> ancestors = virtualNodeMapper.selectActiveAncestors(parentId);
        if (ancestors == null || ancestors.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目录不存在或已失效");
        }
        VirtualNode currentDir = ancestors.getLast();
        if (currentDir == null
            || !Objects.equals(currentDir.getId(), parentId)
            || currentDir.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目录不存在或已失效");
        }
        if (currentDir.getNodeType() != VirtualNodeType.DIR) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标节点不是目录，无法浏览子节点");
        }
        if (!isValidDirectoryAncestorChain(ancestors, parentId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目录或其上级目录已失效");
        }

        List<BreadcrumbItem> breadcrumbs = new ArrayList<>(ancestors.size() + 1);
        breadcrumbs.add(rootItem);
        for (VirtualNode node : ancestors) {
            breadcrumbs.add(new BreadcrumbItem(node.getId(), node.getName(), node.getLogicalPath()));
        }
        return breadcrumbs;
    }

    private boolean isValidDirectoryAncestorChain(List<VirtualNode> ancestors, long targetDirId) {
        if (ancestors == null || ancestors.isEmpty() || ancestors.size() > MAX_ANCESTOR_DEPTH) {
            return false;
        }
        long expectedParentId = VfsPathSupport.ROOT_PARENT_ID;
        for (VirtualNode node : ancestors) {
            if (node == null
                || node.getId() == null
                || node.getStatus() != VirtualNodeStatus.ACTIVE
                || node.getNodeType() != VirtualNodeType.DIR
                || !Objects.equals(node.getParentId(), expectedParentId)) {
                return false;
            }
            expectedParentId = node.getId();
        }
        return expectedParentId == targetDirId;
    }

    private String resolveAndLockParentPath(long parentId) {
        if (parentId == VfsPathSupport.ROOT_PARENT_ID) {
            return VfsPathSupport.ROOT_PATH;
        }
        List<VirtualNode> lockedNodes = virtualNodeMapper.selectActiveAncestorsForShare(parentId);
        if (lockedNodes == null || lockedNodes.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "父目录不存在或已失效");
        }
        Map<Long, VirtualNode> lockedById = HashMap.newHashMap(lockedNodes.size());
        for (VirtualNode node : lockedNodes) {
            if (node != null && node.getId() != null) {
                lockedById.put(node.getId(), node);
            }
        }
        VirtualNode parent = lockedById.get(parentId);
        if (parent == null || parent.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "父目录不存在或已失效");
        }
        if (parent.getNodeType() != VirtualNodeType.DIR) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标父节点不是目录");
        }

        // 从目标父目录逐级上溯复核锁后最新状态，不依赖查询返回顺序
        Set<Long> visited = HashSet.newHashSet(lockedNodes.size());
        VirtualNode cursor = parent;
        int steps = 0;
        while (true) {
            if (cursor == null
                || cursor.getId() == null
                || cursor.getStatus() != VirtualNodeStatus.ACTIVE
                || cursor.getNodeType() != VirtualNodeType.DIR
                || steps >= MAX_ANCESTOR_DEPTH
                || !visited.add(cursor.getId())) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "父目录或其上级目录已失效");
            }
            Long nextParentId = cursor.getParentId();
            if (nextParentId == null || nextParentId < VfsPathSupport.ROOT_PARENT_ID) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "父目录或其上级目录已失效");
            }
            if (nextParentId == VfsPathSupport.ROOT_PARENT_ID) {
                return parent.getLogicalPath();
            }
            cursor = lockedById.get(nextParentId);
            steps++;
        }
    }

    private String normalizeSortBy(String sortBy) {
        if (sortBy == null || sortBy.isBlank()) {
            return SORT_BY_NAME;
        }
        String trimmed = sortBy.trim();
        if (SORT_BY_NAME.equalsIgnoreCase(trimmed)) {
            return SORT_BY_NAME;
        }
        if (SORT_BY_SIZE.equalsIgnoreCase(trimmed)) {
            return SORT_BY_SIZE;
        }
        if (SORT_BY_UPDATED_AT.equalsIgnoreCase(trimmed)) {
            return SORT_BY_UPDATED_AT;
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的排序字段，仅支持 name、size 或 updatedAt");
    }

    private boolean isDescendingOrder(String sortOrder) {
        if (sortOrder == null || sortOrder.isBlank()) {
            return false;
        }
        String trimmed = sortOrder.trim();
        if (SORT_ORDER_ASC.equalsIgnoreCase(trimmed)) {
            return false;
        }
        if (SORT_ORDER_DESC.equalsIgnoreCase(trimmed)) {
            return true;
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的排序方向，仅支持 asc 或 desc");
    }

    private String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        return keyword.trim().toLowerCase(Locale.ROOT);
    }

    private boolean matchesFilter(VfsNodeProjection item, String normalizedKeyword, VirtualNodeType nodeType) {
        if (nodeType != null && item.getNodeType() != nodeType) {
            return false;
        }
        if (normalizedKeyword == null) {
            return true;
        }
        String name = item.getName();
        return name != null && name.toLowerCase(Locale.ROOT).contains(normalizedKeyword);
    }

    private Comparator<VfsNodeProjection> buildNodeComparator(String sortBy, boolean descending) {
        return (left, right) -> {
            int typeCmp = Integer.compare(typePriority(left), typePriority(right));
            if (typeCmp != 0) {
                return typeCmp;
            }
            int primaryCmp = switch (sortBy) {
                case SORT_BY_SIZE -> compareBySize(left, right, descending);
                case SORT_BY_UPDATED_AT -> compareByUpdatedAt(left, right, descending);
                default -> compareByName(left, right, descending);
            };
            if (primaryCmp != 0) {
                return primaryCmp;
            }
            if (!SORT_BY_NAME.equals(sortBy)) {
                int nameCmp = compareByName(left, right, false);
                if (nameCmp != 0) {
                    return nameCmp;
                }
            }
            return compareIds(left.getId(), right.getId());
        };
    }

    private int typePriority(VfsNodeProjection node) {
        return node.getNodeType() == VirtualNodeType.DIR ? DIR_SORT_PRIORITY : FILE_SORT_PRIORITY;
    }

    private int compareByName(VfsNodeProjection left, VfsNodeProjection right, boolean descending) {
        String leftName = left.getName() != null ? left.getName() : "";
        String rightName = right.getName() != null ? right.getName() : "";
        int cmp = String.CASE_INSENSITIVE_ORDER.compare(leftName, rightName);
        if (cmp == 0) {
            cmp = leftName.compareTo(rightName);
        }
        return descending ? -cmp : cmp;
    }

    private int compareBySize(VfsNodeProjection left, VfsNodeProjection right, boolean descending) {
        if (left.getNodeType() == VirtualNodeType.DIR) {
            return compareByName(left, right, false);
        }
        long leftSize = left.getFileSize() != null ? left.getFileSize() : DEFAULT_SORT_SIZE;
        long rightSize = right.getFileSize() != null ? right.getFileSize() : DEFAULT_SORT_SIZE;
        int cmp = Long.compare(leftSize, rightSize);
        return descending ? -cmp : cmp;
    }

    private int compareByUpdatedAt(VfsNodeProjection left, VfsNodeProjection right, boolean descending) {
        Instant leftTime = left.getUpdatedAt();
        Instant rightTime = right.getUpdatedAt();
        if (leftTime == null && rightTime == null) {
            return 0;
        }
        if (leftTime == null) {
            return 1;
        }
        if (rightTime == null) {
            return -1;
        }
        int cmp = leftTime.compareTo(rightTime);
        return descending ? -cmp : cmp;
    }

    private int compareIds(Long leftId, Long rightId) {
        if (leftId == null && rightId == null) {
            return 0;
        }
        if (leftId == null) {
            return 1;
        }
        if (rightId == null) {
            return -1;
        }
        return Long.compare(leftId, rightId);
    }
}
