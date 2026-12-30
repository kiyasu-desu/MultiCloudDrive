package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.dedup.model.DedupMatchType;
import com.multiclouddrive.dedup.model.DedupScanCandidate;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.model.HashLoadOutcome;
import com.multiclouddrive.dedup.service.DedupFunnelExecutor;
import com.multiclouddrive.dedup.support.DedupHashLoader;
import com.multiclouddrive.dedup.support.DedupHashLoader.LoadContext;
import com.multiclouddrive.dedup.support.DedupHashLoader.TargetObject;
import com.multiclouddrive.dedup.support.DedupRecommendationPolicy;
import com.multiclouddrive.dedup.support.DedupRecommendationPolicy.Candidate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 同步可测的跨源三级漏斗精确查重执行引擎实现
 *
 * <p>耗时 L2/L3 远端 I/O 严格在数据库事务外按 {@code file_object_id} 去重执行；
 * 落库前仅在短事务内使用 {@code FOR SHARE OF vn} 实时复核 {@code ACTIVE} 状态、重算推荐主版本与释放空间并原子收口任务状态。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DedupFunnelExecutorImpl implements DedupFunnelExecutor {

    /**
     * 最小成簇副本数
     */
    private static final int MIN_DUPLICATE_GROUP_SIZE = 2;

    /**
     * 零值计数常量
     */
    private static final int ZERO_COUNT = 0;

    /**
     * 零字节常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 单行状态更新预期影响行数
     */
    private static final int SINGLE_AFFECTED_ROW = 1;

    /**
     * 最终冗余簇确定性落库顺序：可释放空间倒序 -> 单文件大小倒序 -> 指纹升序
     */
    private static final Comparator<ResolvedGroup> GROUP_ORDER = Comparator
        .comparingLong(ResolvedGroup::reclaimableBytes).reversed()
        .thenComparing(Comparator.comparingLong(ResolvedGroup::fileSize).reversed())
        .thenComparing(ResolvedGroup::fingerprint);

    /**
     * 查重任务表 Mapper
     */
    private final DedupTaskMapper dedupTaskMapper;

    /**
     * 冗余簇表 Mapper
     */
    private final DedupGroupMapper dedupGroupMapper;

    /**
     * 冗余簇成员表 Mapper
     */
    private final DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 按需双哈希懒加载器
     */
    private final DedupHashLoader dedupHashLoader;

    /**
     * 编程式短事务模板（仅用于写库前复核与结果持久化）
     */
    private final TransactionTemplate transactionTemplate;

    /**
     * {@inheritDoc}
     */
    @Override
    public DedupTask executeTask(Long taskId) {
        return executeTask(taskId, ExecutionOptions.defaults());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public DedupTask executeTask(Long taskId, ExecutionOptions options) {
        return executeTask(taskId, null, options);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public DedupTask executeTask(Long taskId, Long expectedScopeSourceId, ExecutionOptions options) {
        Objects.requireNonNull(taskId, "查重任务 ID 不能为空");
        Objects.requireNonNull(options, "查重执行参数不能为空");

        DedupTask task = dedupTaskMapper.selectById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "查重任务不存在");
        }
        if (task.getStatus() != DedupTaskStatus.RUNNING) {
            throw new BusinessException(ErrorCode.CONFLICT, "仅允许执行处于 RUNNING 状态的查重任务");
        }
        if (expectedScopeSourceId != null && !expectedScopeSourceId.equals(task.getScopeSourceId())) {
            log.warn("查重任务目标存储源在执行前已变更或被删除，终止任务防范围漂移: taskId={}, expectedSourceId={}, actualSourceId={}",
                taskId, expectedScopeSourceId, task.getScopeSourceId());
            dedupTaskMapper.markFailed(
                taskId, ZERO_COUNT, ZERO_COUNT, ZERO_COUNT, "扫描目标存储源已被删除，任务终止", nowMicros()
            );
            return dedupTaskMapper.selectById(taskId);
        }
        Long effectiveScopeSourceId = expectedScopeSourceId != null ? expectedScopeSourceId : task.getScopeSourceId();

        int scannedFiles = ZERO_COUNT;
        int l1Candidates = ZERO_COUNT;
        int l2Candidates = ZERO_COUNT;
        try {
            List<DedupScanCandidate> scanned = dedupTaskMapper.selectScanCandidates(effectiveScopeSourceId);
            if (scanned == null) {
                scanned = List.of();
            }
            scannedFiles = scanned.size();

            // L1：按文件精确字节大小初筛
            List<DedupScanCandidate> l1Survivors = filterByKey(scanned, DedupScanCandidate::getFileSize);
            l1Candidates = l1Survivors.size();
            dedupTaskMapper.updateFunnelMetrics(taskId, scannedFiles, l1Candidates, ZERO_COUNT);
            if (l1Survivors.isEmpty()) {
                return finishWithoutGroups(taskId, scannedFiles, l1Candidates, ZERO_COUNT, null);
            }

            // L2：按 file_object_id 去重懒计算并回写 quick_hash（小文件顺带缓存 sha256）
            LoadContext loadContext = LoadContext.withThreshold(options.sourceFailureCircuitThreshold());
            WarningCollector warnings = new WarningCollector(options.maxWarningEntries());
            Map<Long, String> quickHashByObjectId = new HashMap<>();
            Map<Long, String> sha256ByObjectId = new HashMap<>();

            loadMissingQuickHashes(l1Survivors, loadContext, warnings, quickHashByObjectId, sha256ByObjectId);
            List<DedupScanCandidate> l2Survivors = filterByCompositeKey(
                l1Survivors, candidate -> buildSizeHashKey(candidate.getFileSize(), quickHashByObjectId.get(candidate.getFileObjectId()))
            );
            l2Candidates = l2Survivors.size();
            dedupTaskMapper.updateFunnelMetrics(taskId, scannedFiles, l1Candidates, l2Candidates);
            if (l2Survivors.isEmpty()) {
                return finishWithoutGroups(taskId, scannedFiles, l1Candidates, l2Candidates, warnings.buildSummary());
            }

            // L3：按 file_object_id 去重核验全量 SHA-256
            loadMissingSha256(l2Survivors, loadContext, warnings, quickHashByObjectId, sha256ByObjectId);
            Map<SizeHashKey, List<DedupScanCandidate>> l3Buckets = groupByExactSha256(l2Survivors, sha256ByObjectId);
            String warningSummary = warnings.buildSummary();
            if (l3Buckets.isEmpty()) {
                return finishWithoutGroups(taskId, scannedFiles, l1Candidates, l2Candidates, warningSummary);
            }

            // 短事务内实时复核 ACTIVE 状态、重算推荐主版本与可释放空间并原子落库
            persistVerifiedGroups(
                taskId, effectiveScopeSourceId, scannedFiles, l1Candidates, l2Candidates, l3Buckets, warningSummary
            );
            return dedupTaskMapper.selectById(taskId);
        } catch (RuntimeException ex) {
            markTaskFailedQuietly(taskId, scannedFiles, l1Candidates, l2Candidates, ex);
            throw ex;
        }
    }

    private void loadMissingQuickHashes(
        List<DedupScanCandidate> candidates,
        LoadContext context,
        WarningCollector warnings,
        Map<Long, String> quickHashByObjectId,
        Map<Long, String> sha256ByObjectId
    ) {
        Map<Long, DedupScanCandidate> uniqueObjects = deduplicateByObjectId(candidates);
        for (DedupScanCandidate sample : uniqueObjects.values()) {
            HashLoadOutcome outcome = dedupHashLoader.ensureQuickHash(toTargetObject(sample, null, null), context);
            if (outcome.isSuccess() && hasText(outcome.quickHash())) {
                quickHashByObjectId.put(sample.getFileObjectId(), outcome.quickHash());
                if (hasText(outcome.sha256())) {
                    sha256ByObjectId.put(sample.getFileObjectId(), outcome.sha256());
                }
            } else {
                warnings.record(outcome.warningMessage());
            }
        }
    }

    private void loadMissingSha256(
        List<DedupScanCandidate> candidates,
        LoadContext context,
        WarningCollector warnings,
        Map<Long, String> quickHashByObjectId,
        Map<Long, String> sha256ByObjectId
    ) {
        Map<Long, DedupScanCandidate> uniqueObjects = deduplicateByObjectId(candidates);
        for (DedupScanCandidate sample : uniqueObjects.values()) {
            Long foId = sample.getFileObjectId();
            String resolvedQuick = quickHashByObjectId.getOrDefault(foId, sample.getQuickHash());
            String resolvedSha = sha256ByObjectId.getOrDefault(foId, sample.getSha256());
            HashLoadOutcome outcome = dedupHashLoader.ensureSha256(
                toTargetObject(sample, resolvedQuick, resolvedSha), context
            );
            if (outcome.isSuccess() && hasText(outcome.sha256())) {
                sha256ByObjectId.put(foId, outcome.sha256());
            } else {
                warnings.record(outcome.warningMessage());
            }
        }
    }

    private void persistVerifiedGroups(
        Long taskId,
        Long scopeSourceId,
        int scannedFiles,
        int l1Candidates,
        int l2Candidates,
        Map<SizeHashKey, List<DedupScanCandidate>> l3Buckets,
        String warningSummary
    ) {
        TreeSet<Long> candidateNodeIds = new TreeSet<>();
        for (List<DedupScanCandidate> bucket : l3Buckets.values()) {
            for (DedupScanCandidate candidate : bucket) {
                candidateNodeIds.add(candidate.getVirtualNodeId());
            }
        }
        transactionTemplate.execute(status -> {
            List<DedupScanCandidate> liveRows =
                dedupTaskMapper.selectActiveCandidatesByNodeIdsForShare(candidateNodeIds);
            Map<Long, DedupScanCandidate> liveByNodeId = HashMap.newHashMap(liveRows.size());
            for (DedupScanCandidate row : liveRows) {
                liveByNodeId.put(row.getVirtualNodeId(), row);
            }

            List<ResolvedGroup> verifiedGroups = new ArrayList<>(l3Buckets.size());
            long totalReclaimable = ZERO_BYTES;
            for (Map.Entry<SizeHashKey, List<DedupScanCandidate>> entry : l3Buckets.entrySet()) {
                SizeHashKey key = entry.getKey();
                List<Candidate> liveCandidates = new ArrayList<>(entry.getValue().size());
                for (DedupScanCandidate snapshot : entry.getValue()) {
                    DedupScanCandidate live = liveByNodeId.get(snapshot.getVirtualNodeId());
                    if (isStillValidMember(snapshot, live, scopeSourceId)) {
                        liveCandidates.add(toPolicyCandidate(live));
                    }
                }
                if (liveCandidates.size() < MIN_DUPLICATE_GROUP_SIZE) {
                    continue;
                }
                List<Candidate> ranked = DedupRecommendationPolicy.sortCandidates(liveCandidates);
                long reclaimable = DedupRecommendationPolicy.calculateReclaimableBytesForCandidates(
                    key.fileSize(), ranked
                );
                totalReclaimable = Math.addExact(totalReclaimable, reclaimable);
                verifiedGroups.add(new ResolvedGroup(key.hash(), key.fileSize(), reclaimable, ranked));
            }

            verifiedGroups.sort(GROUP_ORDER);
            // 先原子抢占 RUNNING -> COMPLETED 终态，确保并发重入或外部置 FAILED 时绝不提交重复/孤儿冗余簇
            int updated = dedupTaskMapper.markCompleted(
                taskId, scannedFiles, l1Candidates, l2Candidates,
                verifiedGroups.size(), totalReclaimable, warningSummary, nowMicros()
            );
            if (updated != SINGLE_AFFECTED_ROW) {
                throw new BusinessException(ErrorCode.CONFLICT, "查重任务状态已发生并发变更，放弃写入结果");
            }
            List<DedupGroupItem> itemsToInsert = new ArrayList<>();
            for (ResolvedGroup resolved : verifiedGroups) {
                DedupGroup group = new DedupGroup();
                group.setTaskId(taskId);
                group.setMatchType(DedupMatchType.EXACT_SHA256);
                group.setFingerprint(resolved.fingerprint());
                group.setFileSize(resolved.fileSize());
                group.setFileCount(resolved.rankedMembers().size());
                group.setReclaimableBytes(resolved.reclaimableBytes());
                dedupGroupMapper.insert(group);

                for (int i = 0; i < resolved.rankedMembers().size(); i++) {
                    Candidate member = resolved.rankedMembers().get(i);
                    DedupGroupItem item = new DedupGroupItem();
                    item.setGroupId(group.getId());
                    item.setVirtualNodeId(member.virtualNodeId());
                    item.setRecommended(i == 0);
                    item.setActionStatus(DedupItemActionStatus.PENDING);
                    itemsToInsert.add(item);
                }
            }
            if (!itemsToInsert.isEmpty()) {
                dedupGroupItemMapper.insertBatch(itemsToInsert);
            }
            log.info("跨源三级漏斗查重任务完成: taskId={}, scanned={}, l1={}, l2={}, groups={}, reclaimable={}",
                taskId, scannedFiles, l1Candidates, l2Candidates, verifiedGroups.size(), totalReclaimable);
            return null;
        });
    }

    private DedupTask finishWithoutGroups(
        Long taskId, int scannedFiles, int l1Candidates, int l2Candidates, String warningSummary
    ) {
        int updated = dedupTaskMapper.markCompleted(
            taskId, scannedFiles, l1Candidates, l2Candidates,
            ZERO_COUNT, ZERO_BYTES, warningSummary, nowMicros()
        );
        if (updated != SINGLE_AFFECTED_ROW) {
            throw new BusinessException(ErrorCode.CONFLICT, "查重任务状态已发生并发变更，放弃收口");
        }
        return dedupTaskMapper.selectById(taskId);
    }

    private void markTaskFailedQuietly(
        Long taskId, int scannedFiles, int l1Candidates, int l2Candidates, RuntimeException primaryEx
    ) {
        String message = primaryEx instanceof BusinessException
            ? primaryEx.getMessage()
            : "查重扫描执行失败（" + primaryEx.getClass().getSimpleName() + "）";
        try {
            dedupTaskMapper.markFailed(taskId, scannedFiles, l1Candidates, l2Candidates, message, nowMicros());
        } catch (RuntimeException markEx) {
            log.error("更新查重任务 FAILED 终态失败: taskId={}, errorType={}",
                taskId, markEx.getClass().getSimpleName());
        }
    }

    private Map<Long, DedupScanCandidate> deduplicateByObjectId(Collection<DedupScanCandidate> candidates) {
        Map<Long, DedupScanCandidate> unique = new TreeMap<>();
        for (DedupScanCandidate candidate : candidates) {
            unique.putIfAbsent(candidate.getFileObjectId(), candidate);
        }
        return unique;
    }

    private <K> List<DedupScanCandidate> filterByKey(
        List<DedupScanCandidate> candidates,
        java.util.function.Function<DedupScanCandidate, K> keyExtractor
    ) {
        Map<K, List<DedupScanCandidate>> buckets = new LinkedHashMap<>();
        for (DedupScanCandidate candidate : candidates) {
            K key = keyExtractor.apply(candidate);
            if (key != null) {
                buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(candidate);
            }
        }
        List<DedupScanCandidate> survivors = new ArrayList<>();
        for (List<DedupScanCandidate> bucket : buckets.values()) {
            if (bucket.size() >= MIN_DUPLICATE_GROUP_SIZE) {
                survivors.addAll(bucket);
            }
        }
        return survivors;
    }

    private List<DedupScanCandidate> filterByCompositeKey(
        List<DedupScanCandidate> candidates,
        java.util.function.Function<DedupScanCandidate, SizeHashKey> keyExtractor
    ) {
        return filterByKey(candidates, keyExtractor);
    }

    private Map<SizeHashKey, List<DedupScanCandidate>> groupByExactSha256(
        List<DedupScanCandidate> candidates,
        Map<Long, String> sha256ByObjectId
    ) {
        Map<SizeHashKey, List<DedupScanCandidate>> buckets = new LinkedHashMap<>();
        for (DedupScanCandidate candidate : candidates) {
            SizeHashKey key = buildSizeHashKey(
                candidate.getFileSize(), sha256ByObjectId.get(candidate.getFileObjectId())
            );
            if (key != null) {
                buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(candidate);
            }
        }
        buckets.entrySet().removeIf(entry -> entry.getValue().size() < MIN_DUPLICATE_GROUP_SIZE);
        return buckets;
    }

    private SizeHashKey buildSizeHashKey(Long fileSize, String hash) {
        if (fileSize == null || !hasText(hash)) {
            return null;
        }
        return new SizeHashKey(fileSize, hash);
    }

    private boolean isStillValidMember(
        DedupScanCandidate snapshot,
        DedupScanCandidate live,
        Long scopeSourceId
    ) {
        if (live == null) {
            return false;
        }
        if (!Objects.equals(snapshot.getFileObjectId(), live.getFileObjectId())
            || !Objects.equals(snapshot.getFileSize(), live.getFileSize())) {
            return false;
        }
        return scopeSourceId == null || Objects.equals(scopeSourceId, live.getStorageSourceId());
    }

    private TargetObject toTargetObject(DedupScanCandidate sample, String quickHash, String sha256) {
        return new TargetObject(
            sample.getFileObjectId(),
            sample.getStorageSourceId(),
            sample.getObjectKey(),
            sample.getFileSize(),
            quickHash != null ? quickHash : sample.getQuickHash(),
            sha256 != null ? sha256 : sample.getSha256()
        );
    }

    private Candidate toPolicyCandidate(DedupScanCandidate live) {
        return new Candidate(
            live.getVirtualNodeId(),
            live.getFileObjectId(),
            live.getLogicalPath(),
            live.getCreatedAt(),
            live.getStorageHealthStatus(),
            live.getStoragePriorityWeight()
        );
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private Instant nowMicros() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * 文件大小与摘要联合分组键
     *
     * @param fileSize 文件精确字节大小
     * @param hash     快哈希或全量 SHA-256
     */
    private record SizeHashKey(long fileSize, String hash) {
    }

    /**
     * 经实时 {@code ACTIVE} 复核后的待落库冗余簇
     *
     * @param fingerprint      全量 SHA-256 指纹
     * @param fileSize         单文件字节大小
     * @param reclaimableBytes 按去重物理对象核算的可释放空间
     * @param rankedMembers    已按主版本推荐全序排好的成员列表
     */
    private record ResolvedGroup(
        String fingerprint,
        long fileSize,
        long reclaimableBytes,
        List<Candidate> rankedMembers
    ) {
    }

    /**
     * 脱敏跳过告警聚合器（按去重摘要计数并截断上限）
     */
    private static final class WarningCollector {

        /**
         * 最大展示条目数
         */
        private final int maxEntries;

        /**
         * 按出现顺序聚合的脱敏告警计数
         */
        private final Map<String, Integer> countsByMessage = new LinkedHashMap<>();

        /**
         * 累计被跳过的物理对象数
         */
        private int skippedObjectCount;

        private WarningCollector(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        private void record(String warningMessage) {
            skippedObjectCount++;
            String normalized = (warningMessage == null || warningMessage.isBlank())
                ? "部分物理对象读取失败，已跳过"
                : warningMessage;
            countsByMessage.merge(normalized, 1, Integer::sum);
        }

        private String buildSummary() {
            if (skippedObjectCount == 0) {
                return null;
            }
            StringBuilder builder = new StringBuilder();
            builder.append("扫描期间共跳过 ").append(skippedObjectCount).append(" 个异常物理对象：");
            int emitted = 0;
            for (Map.Entry<String, Integer> entry : countsByMessage.entrySet()) {
                if (emitted >= maxEntries) {
                    int remaining = countsByMessage.size() - emitted;
                    builder.append("；其余 ").append(remaining).append(" 类告警已省略");
                    break;
                }
                if (emitted > 0) {
                    builder.append("；");
                }
                builder.append(entry.getKey());
                if (entry.getValue() > 1) {
                    builder.append("（").append(entry.getValue()).append(" 次）");
                }
                emitted++;
            }
            return builder.toString();
        }
    }
}
