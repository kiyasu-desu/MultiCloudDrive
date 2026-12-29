package com.multiclouddrive.recycle.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.recycle.dto.RecyclePurgeRequest;
import com.multiclouddrive.recycle.dto.RecyclePurgeResponse;
import com.multiclouddrive.recycle.service.RecyclePurgeService;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 虚拟回收站三阶段彻底物理销毁服务实现
 * <br>
 * 严禁在数据库事务内执行外部物理删盘 I/O；统一采用编程式短事务划分：
 * 阶段 1（按 {@code storage_source -> file_object -> virtual_node} 锁序解绑置 {@code PURGED} 并扣减引用计数）、
 * 阶段 2（事务外删盘，遇 {@code 503} 静默触发 {@code ONLINE -> DEGRADED}）、
 * 阶段 3（短事务删除归零且无引用的 {@code file_object} 并原子回退 {@code used_bytes}）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecyclePurgeServiceImpl implements RecyclePurgeService {

    /**
     * 子树 BFS 遍历最大深度上限
     */
    private static final int MAX_SUBTREE_DEPTH = 1024;

    /**
     * 清空前批量预检单次查询最大 ID 数量
     */
    private static final int PRECHECK_BATCH_SIZE = 500;

    /**
     * 单行数据库更新预期影响行数
     */
    private static final int SINGLE_AFFECTED_ROW = 1;

    /**
     * 虚拟节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    /**
     * 物理文件对象表 Mapper
     */
    private final FileObjectMapper fileObjectMapper;

    /**
     * 存储源表 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    /**
     * 存储源配置加解密编解码器
     */
    private final StorageConfigCodec storageConfigCodec;

    /**
     * 存储适配器工厂
     */
    private final StorageAdapterFactory storageAdapterFactory;

    /**
     * 编程式短事务模板（严格隔离事务外物理删盘 I/O）
     */
    private final TransactionTemplate transactionTemplate;

    @Override
    public RecyclePurgeResponse purge(RecyclePurgeRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "彻底销毁参数不能为空");
        }
        List<Long> uniqueIds = validateAndDeduplicateNodeIds(request.nodeIds());
        return executeThreePhasePurge(uniqueIds, true);
    }

    @Override
    public RecyclePurgeResponse emptyRecycleBin() {
        List<Long> topLevelIds = virtualNodeMapper.selectTopLevelRecycledIds();
        if (topLevelIds == null || topLevelIds.isEmpty()) {
            return RecyclePurgeResponse.empty();
        }
        precheckEmptyStorageSources(topLevelIds);
        int totalPurged = 0;
        int totalDeleted = 0;
        long totalReclaimed = 0L;
        int totalDeferred = 0;
        for (int i = 0; i < topLevelIds.size(); i += RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE) {
            int end = Math.min(topLevelIds.size(), i + RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE);
            List<Long> chunk = topLevelIds.subList(i, end);
            RecyclePurgeResponse part = executeThreePhasePurge(chunk, false);
            totalPurged += part.purgedNodeCount();
            totalDeleted += part.deletedPhysicalFileCount();
            totalReclaimed += part.reclaimedBytes();
            totalDeferred += part.deferredPhysicalDeleteCount();
        }
        return new RecyclePurgeResponse(totalPurged, totalDeleted, totalReclaimed, totalDeferred);
    }

    private RecyclePurgeResponse executeThreePhasePurge(List<Long> uniqueIds, boolean strictTopLevelCheck) {
        List<Long> candidateFileObjectIds = safeList(virtualNodeMapper.selectRecycledSubtreeFileObjectIds(uniqueIds));
        List<Long> candidateSourceIds = candidateFileObjectIds.isEmpty()
            ? List.of()
            : safeList(fileObjectMapper.selectStorageSourceIdsByFileObjectIds(candidateFileObjectIds));

        PhaseOneResult phaseOne = transactionTemplate.execute(status -> executePhaseOne(
            uniqueIds, candidateFileObjectIds, candidateSourceIds, strictTopLevelCheck
        ));
        if (phaseOne == null || phaseOne.purgedNodeCount() == 0) {
            return RecyclePurgeResponse.empty();
        }
        if (phaseOne.deleteCandidates().isEmpty()) {
            return new RecyclePurgeResponse(phaseOne.purgedNodeCount(), 0, 0L, 0);
        }

        PhaseTwoResult phaseTwo = executePhaseTwoPhysicalDeletes(phaseOne.deleteCandidates());
        PhaseThreeResult phaseThree = phaseTwo.deletedCandidates().isEmpty()
            ? new PhaseThreeResult(0, 0L)
            : executePhaseThreeFinalize(phaseTwo.deletedCandidates());

        log.info("三阶段彻底销毁完成: purgedNodes={}, deletedFiles={}, reclaimedBytes={}, deferred={}",
            phaseOne.purgedNodeCount(), phaseThree.deletedFiles(),
            phaseThree.reclaimedBytes(), phaseTwo.deferredCount());
        return new RecyclePurgeResponse(
            phaseOne.purgedNodeCount(),
            phaseThree.deletedFiles(),
            phaseThree.reclaimedBytes(),
            phaseTwo.deferredCount()
        );
    }

    private PhaseOneResult executePhaseOne(
        List<Long> uniqueIds,
        List<Long> candidateFileObjectIds,
        List<Long> candidateSourceIds,
        boolean strictTopLevelCheck
    ) {
        // 全局固定锁序：storage_source -> file_object -> virtual_node（同表按 id ASC）
        Map<Long, StorageSource> sourceById = candidateSourceIds.isEmpty()
            ? Map.of()
            : indexSourcesById(storageSourceMapper.selectByIdsForUpdate(candidateSourceIds));
        Map<Long, FileObject> fileObjectById = candidateFileObjectIds.isEmpty()
            ? Map.of()
            : indexFileObjectsById(fileObjectMapper.selectByIdsForUpdate(candidateFileObjectIds));
        Map<Long, VirtualNode> nodeById = indexNodesById(
            virtualNodeMapper.selectRecycledSubtreesForUpdate(uniqueIds, VfsPathSupport.ROOT_PARENT_ID)
        );

        List<VirtualNode> topLevelNodes = collectValidTopLevelNodes(uniqueIds, nodeById, strictTopLevelCheck);
        if (topLevelNodes.isEmpty()) {
            return new PhaseOneResult(0, List.of());
        }
        verifyLockedRecycledDescendantsComplete(topLevelNodes, nodeById);
        List<VirtualNode> nodesToPurge = collectRecycledSubtreeNodes(topLevelNodes, nodeById);
        Map<Long, Integer> decrementByFoId = aggregateRefDecrements(nodesToPurge);

        verifyLockedObjectsAndZeroRefSources(decrementByFoId, fileObjectById, sourceById);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (VirtualNode node : nodesToPurge) {
            if (virtualNodeMapper.markPurged(node.getId(), now) != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, "节点状态已被并发修改，请刷新后重试");
            }
        }

        List<PhysicalDeleteCandidate> deleteCandidates = new ArrayList<>();
        for (Map.Entry<Long, Integer> entry : decrementByFoId.entrySet()) {
            Long foId = entry.getKey();
            int delta = entry.getValue();
            if (fileObjectMapper.decrementRefCount(foId, delta, now) != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, "物理文件对象状态已被并发修改，请稍后重试");
            }
            FileObject fo = fileObjectById.get(foId);
            int remaining = Math.max(0, safeInt(fo.getRefCount()) - delta);
            if (remaining != 0) {
                continue;
            }
            long activeRefs = fileObjectMapper.countNonPurgedVirtualNodes(foId);
            if (activeRefs > 0L) {
                log.warn("物理文件引用计数归零但仍存在未销毁虚拟节点，已跳过物理删盘: fileObjectId={}, refs={}",
                    foId, activeRefs);
                continue;
            }
            StorageSource source = sourceById.get(fo.getStorageSourceId());
            deleteCandidates.add(new PhysicalDeleteCandidate(
                foId, source.getId(), source.getSourceType(), source.getBasePath(),
                source.getEncryptedConfig(), fo.getObjectKey(), sanitizeNonNegativeLong(fo.getFileSize())
            ));
        }
        return new PhaseOneResult(nodesToPurge.size(), deleteCandidates);
    }

    private PhaseTwoResult executePhaseTwoPhysicalDeletes(List<PhysicalDeleteCandidate> candidates) {
        Map<Long, StorageConfig> configCache = HashMap.newHashMap(candidates.size());
        List<PhysicalDeleteCandidate> deleted = new ArrayList<>(candidates.size());
        int deferred = 0;

        for (PhysicalDeleteCandidate candidate : candidates) {
            try {
                StorageConfig config = configCache.computeIfAbsent(
                    candidate.storageSourceId(),
                    id -> storageConfigCodec.decryptConfig(
                        candidate.storageSourceId(), candidate.sourceType(),
                        candidate.basePath(), candidate.encryptedConfig()
                    )
                );
                StorageAdapter adapter = storageAdapterFactory.getAdapter(candidate.sourceType());
                adapter.delete(config, candidate.objectKey());
                deleted.add(candidate);
            } catch (StorageException ex) {
                deferred++;
                if (ex.getErrorCode() == ErrorCode.STORAGE_UNAVAILABLE) {
                    degradeOnlineSourceQuietly(candidate.storageSourceId());
                }
                log.warn("物理删盘失败，已保留引用归零记录等待后续清理: fileObjectId={}, sourceId={}, errorCode={}",
                    candidate.fileObjectId(), candidate.storageSourceId(), ex.getErrorCode().getCode());
            } catch (RuntimeException ex) {
                deferred++;
                log.warn("物理删盘遇到异常，已保留引用归零记录等待后续清理: fileObjectId={}, sourceId={}, errorType={}",
                    candidate.fileObjectId(), candidate.storageSourceId(), ex.getClass().getSimpleName());
            }
        }
        return new PhaseTwoResult(deleted, deferred);
    }

    private PhaseThreeResult executePhaseThreeFinalize(List<PhysicalDeleteCandidate> deletedCandidates) {
        Set<Long> sourceIds = new TreeSet<>();
        Set<Long> fileObjectIds = new TreeSet<>();
        for (PhysicalDeleteCandidate candidate : deletedCandidates) {
            sourceIds.add(candidate.storageSourceId());
            fileObjectIds.add(candidate.fileObjectId());
        }

        PhaseThreeResult result = transactionTemplate.execute(status -> {
            storageSourceMapper.selectByIdsForUpdate(new ArrayList<>(sourceIds));
            fileObjectMapper.selectByIdsForUpdate(new ArrayList<>(fileObjectIds));

            int deletedFiles = 0;
            long reclaimedBytes = 0L;
            Map<Long, Long> bytesBySource = new TreeMap<>();
            for (PhysicalDeleteCandidate candidate : deletedCandidates) {
                if (fileObjectMapper.deleteIfZeroRefCount(candidate.fileObjectId()) == SINGLE_AFFECTED_ROW) {
                    deletedFiles++;
                    long size = candidate.fileSize();
                    reclaimedBytes += size;
                    if (size > 0L) {
                        bytesBySource.merge(candidate.storageSourceId(), size, Long::sum);
                    }
                }
            }
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            for (Map.Entry<Long, Long> entry : bytesBySource.entrySet()) {
                storageSourceMapper.decrementUsedBytes(entry.getKey(), entry.getValue(), now);
            }
            return new PhaseThreeResult(deletedFiles, reclaimedBytes);
        });
        return result != null ? result : new PhaseThreeResult(0, 0L);
    }

    private void degradeOnlineSourceQuietly(Long sourceId) {
        try {
            transactionTemplate.executeWithoutResult(status ->
                storageSourceMapper.update(
                    null,
                    new LambdaUpdateWrapper<StorageSource>()
                        .eq(StorageSource::getId, sourceId)
                        .eq(StorageSource::getHealthStatus, HealthStatus.ONLINE)
                        .set(StorageSource::getHealthStatus, HealthStatus.DEGRADED)
                        .set(StorageSource::getUpdatedAt, Instant.now().truncatedTo(ChronoUnit.MICROS))
                )
            );
        } catch (RuntimeException degradeEx) {
            log.error("删盘异常后自动降级存储源失败: sourceId={}, errorType={}",
                sourceId, degradeEx.getClass().getSimpleName());
        }
    }

    private List<Long> validateAndDeduplicateNodeIds(List<Long> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "待彻底销毁节点列表不能为空");
        }
        if (rawIds.size() > RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次批量彻底销毁节点数不能超过 200");
        }
        Set<Long> dedup = LinkedHashSet.newLinkedHashSet(rawIds.size());
        for (Long id : rawIds) {
            VfsPathSupport.validateNodeId(id);
            dedup.add(id);
        }
        return new ArrayList<>(dedup);
    }

    private List<VirtualNode> collectValidTopLevelNodes(
        List<Long> uniqueIds,
        Map<Long, VirtualNode> nodeById,
        boolean strictTopLevelCheck
    ) {
        List<VirtualNode> result = new ArrayList<>(uniqueIds.size());
        for (Long id : uniqueIds) {
            VirtualNode node = nodeById.get(id);
            if (node == null || node.getStatus() != VirtualNodeStatus.RECYCLED) {
                if (strictTopLevelCheck) {
                    throw new BusinessException(ErrorCode.NOT_FOUND, "待销毁节点不存在或不在回收站中");
                }
                continue;
            }
            if (!Objects.equals(node.getParentId(), VfsPathSupport.ROOT_PARENT_ID)) {
                if (strictTopLevelCheck) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "仅支持彻底销毁回收站顶层条目: " + node.getName());
                }
                continue;
            }
            result.add(node);
        }
        return result;
    }

    private List<VirtualNode> collectRecycledSubtreeNodes(
        List<VirtualNode> topLevelNodes,
        Map<Long, VirtualNode> nodeById
    ) {
        Map<Long, List<VirtualNode>> childrenByParent = HashMap.newHashMap(nodeById.size());
        for (VirtualNode node : nodeById.values()) {
            if (node != null && node.getStatus() == VirtualNodeStatus.RECYCLED && node.getParentId() != null) {
                childrenByParent.computeIfAbsent(node.getParentId(), k -> new ArrayList<>()).add(node);
            }
        }
        Comparator<VirtualNode> byId = Comparator.comparing(VirtualNode::getId);
        for (List<VirtualNode> list : childrenByParent.values()) {
            list.sort(byId);
        }

        List<VirtualNode> result = new ArrayList<>(topLevelNodes.size());
        Set<Long> visited = HashSet.newHashSet(nodeById.size());
        Deque<DepthCursor> queue = new ArrayDeque<>(topLevelNodes.size());
        for (VirtualNode top : topLevelNodes) {
            if (visited.add(top.getId())) {
                result.add(top);
                if (top.getNodeType() == VirtualNodeType.DIR) {
                    queue.add(new DepthCursor(top.getId(), 0));
                }
            }
        }
        while (!queue.isEmpty()) {
            DepthCursor cursor = queue.poll();
            List<VirtualNode> children = childrenByParent.get(cursor.nodeId());
            if (children == null || children.isEmpty()) {
                continue;
            }
            for (VirtualNode child : children) {
                if (!visited.add(child.getId())) {
                    throw new BusinessException(ErrorCode.CONFLICT, "回收站目录结构异常，检测到循环引用");
                }
                if (cursor.depth() >= MAX_SUBTREE_DEPTH) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "目录层级超出最大允许深度");
                }
                result.add(child);
                if (child.getNodeType() == VirtualNodeType.DIR) {
                    queue.add(new DepthCursor(child.getId(), cursor.depth() + 1));
                }
            }
        }
        return result;
    }

    private void precheckEmptyStorageSources(List<Long> topLevelIds) {
        Map<Long, Integer> totalDeltaByFoId = new TreeMap<>();
        for (int i = 0; i < topLevelIds.size(); i += RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE) {
            int end = Math.min(topLevelIds.size(), i + RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE);
            List<Long> chunk = topLevelIds.subList(i, end);
            List<Long> foIds = virtualNodeMapper.selectRecycledSubtreeFileObjectIdsAll(chunk);
            if (foIds == null || foIds.isEmpty()) {
                continue;
            }
            for (Long foId : foIds) {
                if (foId != null) {
                    totalDeltaByFoId.merge(foId, 1, Integer::sum);
                }
            }
        }
        if (totalDeltaByFoId.isEmpty()) {
            return;
        }

        List<Long> allFoIds = new ArrayList<>(totalDeltaByFoId.keySet());
        Set<Long> zeroRefSourceIds = new TreeSet<>();
        for (int i = 0; i < allFoIds.size(); i += PRECHECK_BATCH_SIZE) {
            int end = Math.min(allFoIds.size(), i + PRECHECK_BATCH_SIZE);
            List<FileObject> objects = fileObjectMapper.selectByIds(allFoIds.subList(i, end));
            if (objects == null || objects.isEmpty()) {
                continue;
            }
            for (FileObject fo : objects) {
                if (fo == null || fo.getId() == null || fo.getStorageSourceId() == null) {
                    continue;
                }
                int delta = totalDeltaByFoId.getOrDefault(fo.getId(), 0);
                if (Math.max(0, safeInt(fo.getRefCount()) - delta) == 0) {
                    zeroRefSourceIds.add(fo.getStorageSourceId());
                }
            }
        }
        if (zeroRefSourceIds.isEmpty()) {
            return;
        }

        List<Long> sourceIds = new ArrayList<>(zeroRefSourceIds);
        for (int i = 0; i < sourceIds.size(); i += PRECHECK_BATCH_SIZE) {
            int end = Math.min(sourceIds.size(), i + PRECHECK_BATCH_SIZE);
            List<StorageSource> sources = storageSourceMapper.selectByIds(sourceIds.subList(i, end));
            if (sources == null || sources.isEmpty()) {
                continue;
            }
            for (StorageSource source : sources) {
                if (source == null) {
                    continue;
                }
                if (source.getHealthStatus() == HealthStatus.DISABLED) {
                    throw new BusinessException(ErrorCode.CONFLICT, "待删物理文件所属存储源已停用，请先启用后再销毁");
                }
                if (source.getHealthStatus() == HealthStatus.OFFLINE) {
                    throw new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "待删物理文件所属存储源当前离线不可达");
                }
            }
        }
    }

    private void verifyLockedRecycledDescendantsComplete(
        List<VirtualNode> topLevelNodes,
        Map<Long, VirtualNode> nodeById
    ) {
        List<Long> topDirIds = new ArrayList<>(topLevelNodes.size());
        for (VirtualNode node : topLevelNodes) {
            if (node.getNodeType() == VirtualNodeType.DIR) {
                topDirIds.add(node.getId());
            }
        }
        if (topDirIds.isEmpty()) {
            return;
        }
        List<Long> descendantIds = virtualNodeMapper.selectRecycledDescendantIds(topDirIds);
        if (descendantIds == null || descendantIds.isEmpty()) {
            return;
        }
        for (Long id : descendantIds) {
            VirtualNode locked = nodeById.get(id);
            if (locked == null || locked.getStatus() != VirtualNodeStatus.RECYCLED) {
                throw new BusinessException(ErrorCode.CONFLICT, "回收站目录内容已发生并发变更，请刷新后重试");
            }
        }
    }

    private Map<Long, Integer> aggregateRefDecrements(List<VirtualNode> nodesToPurge) {
        Map<Long, Integer> decrements = new TreeMap<>();
        for (VirtualNode node : nodesToPurge) {
            if (node.getNodeType() == VirtualNodeType.FILE && node.getFileObjectId() != null) {
                decrements.merge(node.getFileObjectId(), 1, Integer::sum);
            }
        }
        return decrements;
    }

    private void verifyLockedObjectsAndZeroRefSources(
        Map<Long, Integer> decrementByFoId,
        Map<Long, FileObject> fileObjectById,
        Map<Long, StorageSource> sourceById
    ) {
        for (Map.Entry<Long, Integer> entry : decrementByFoId.entrySet()) {
            FileObject fo = fileObjectById.get(entry.getKey());
            if (fo == null) {
                throw new BusinessException(ErrorCode.CONFLICT, "销毁对象状态已发生并发变更，请刷新后重试");
            }
            int remaining = Math.max(0, safeInt(fo.getRefCount()) - entry.getValue());
            if (remaining != 0) {
                continue;
            }
            StorageSource source = sourceById.get(fo.getStorageSourceId());
            if (source == null) {
                throw new BusinessException(ErrorCode.CONFLICT, "物理存储源状态已发生并发变更，请刷新后重试");
            }
            if (source.getHealthStatus() == HealthStatus.DISABLED) {
                throw new BusinessException(ErrorCode.CONFLICT, "待删物理文件所属存储源已停用，请先启用后再销毁");
            }
            if (source.getHealthStatus() == HealthStatus.OFFLINE) {
                throw new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "待删物理文件所属存储源当前离线不可达");
            }
        }
    }

    private Map<Long, StorageSource> indexSourcesById(List<StorageSource> list) {
        if (list == null || list.isEmpty()) {
            return Map.of();
        }
        Map<Long, StorageSource> map = HashMap.newHashMap(list.size());
        for (StorageSource s : list) {
            if (s != null && s.getId() != null) {
                map.put(s.getId(), s);
            }
        }
        return map;
    }

    private Map<Long, FileObject> indexFileObjectsById(List<FileObject> list) {
        if (list == null || list.isEmpty()) {
            return Map.of();
        }
        Map<Long, FileObject> map = HashMap.newHashMap(list.size());
        for (FileObject fo : list) {
            if (fo != null && fo.getId() != null) {
                map.put(fo.getId(), fo);
            }
        }
        return map;
    }

    private Map<Long, VirtualNode> indexNodesById(List<VirtualNode> list) {
        if (list == null || list.isEmpty()) {
            return Map.of();
        }
        Map<Long, VirtualNode> map = HashMap.newHashMap(list.size());
        for (VirtualNode node : list) {
            if (node != null && node.getId() != null) {
                map.put(node.getId(), node);
            }
        }
        return map;
    }

    private <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    private long sanitizeNonNegativeLong(Long value) {
        return (value == null || value < 0L) ? 0L : value;
    }

    /**
     * 阶段 1 输出结果
     *
     * @param purgedNodeCount  已置为 {@code PURGED} 终态的节点数
     * @param deleteCandidates 引用计数已归零且待事务外删盘的物理对象快照列表
     */
    private record PhaseOneResult(int purgedNodeCount, List<PhysicalDeleteCandidate> deleteCandidates) {
    }

    /**
     * 阶段 2 事务外物理删盘结果
     *
     * @param deletedCandidates 物理删盘成功的对象列表
     * @param deferredCount     删盘失败暂留记录的对象数
     */
    private record PhaseTwoResult(List<PhysicalDeleteCandidate> deletedCandidates, int deferredCount) {
    }

    /**
     * 阶段 3 元数据清理与容量回退结果
     *
     * @param deletedFiles   成功删除 {@code file_object} 行数
     * @param reclaimedBytes 成功回退的字节数
     */
    private record PhaseThreeResult(int deletedFiles, long reclaimedBytes) {
    }

    /**
     * 待事务外物理删盘的对象快照（严禁输出至日志或响应）
     *
     * @param fileObjectId    物理文件对象主键 ID
     * @param storageSourceId 所属存储源主键 ID
     * @param sourceType      存储源类型
     * @param basePath        存储源基准路径
     * @param encryptedConfig 存储源密文配置
     * @param objectKey       物理对象键
     * @param fileSize        文件字节大小
     */
    private record PhysicalDeleteCandidate(
        Long fileObjectId,
        Long storageSourceId,
        StorageType sourceType,
        String basePath,
        String encryptedConfig,
        String objectKey,
        long fileSize
    ) {
    }

    /**
     * 子树 BFS 遍历深度游标
     *
     * @param nodeId 当前目录节点 ID
     * @param depth  相对顶层销毁节点的深度
     */
    private record DepthCursor(Long nodeId, int depth) {
    }
}
