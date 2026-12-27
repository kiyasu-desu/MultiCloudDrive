package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.SqlStateUtils;
import com.multiclouddrive.source.dto.StorageScanRequest;
import com.multiclouddrive.source.dto.StorageScanRequest.ConflictStrategy;
import com.multiclouddrive.source.dto.StorageScanResponse;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.source.service.StorageScanService;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.storage.support.StoragePathUtils;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 异构存储源存量物理文件幂等扫描纳管服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageScanServiceImpl implements StorageScanService {

    /**
     * 合法主键 ID 最小值
     */
    private static final long MIN_VALID_ID = 1L;

    /**
     * 逻辑根目录父节点 ID
     */
    private static final long ROOT_PARENT_ID = 0L;

    /**
     * 零字节容量常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 初始引用计数
     */
    private static final int DEFAULT_REF_COUNT = 1;

    /**
     * 物理对象键最大字符长度（与 VARCHAR(1024) 对齐）
     */
    private static final int MAX_OBJECT_KEY_LENGTH = 1024;

    /**
     * 虚拟节点名称最大字符长度（与 VARCHAR(255) 对齐）
     */
    private static final int MAX_NODE_NAME_LENGTH = 255;

    /**
     * 逻辑虚拟路径最大字符长度（与 VARCHAR(2048) 对齐）
     */
    private static final int MAX_LOGICAL_PATH_LENGTH = 2048;

    /**
     * MIME 类型最大字符长度（与 VARCHAR(128) 对齐）
     */
    private static final int MAX_MIME_TYPE_LENGTH = 128;

    /**
     * 单次扫描报告最多保留的告警条数
     */
    private static final int MAX_WARNINGS = 50;

    /**
     * 超长路径段告警预览截断长度
     */
    private static final int MAX_WARNING_SEGMENT_PREVIEW_LENGTH = 32;

    /**
     * 自动重命名最大递增尝试次数
     */
    private static final int MAX_RENAME_ATTEMPTS = 10_000;

    /**
     * 单条入库遇到并发 {@code 23505} 唯一键冲突时的最小重试次数
     */
    private static final int MIN_UNIQUE_RETRY = 3;

    /**
     * 单条入库遇到并发 {@code 23505} 唯一键冲突时的最大重试上限
     */
    private static final int MAX_UNIQUE_RETRY = 10;

    /**
     * 已有对象键分批查询的批次大小
     */
    private static final int EXISTING_KEY_BATCH_SIZE = 500;

    /**
     * 重映射目录缓存初始容量
     */
    private static final int INITIAL_REMAPPED_DIR_CAPACITY = 16;

    /**
     * 纳秒转毫秒换算因子
     */
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    /**
     * MIME 类型参数分隔符
     */
    private static final char MIME_PARAM_DELIMITER = ';';

    /**
     * Windows 路径分隔符
     */
    private static final char WINDOWS_SEPARATOR = '\\';

    /**
     * 标准正斜杠分隔符
     */
    private static final String ROOT_PATH = "/";

    /**
     * 默认通用二进制 MIME 类型
     */
    private static final String DEFAULT_MIME_TYPE = "application/octet-stream";

    /**
     * 常见文件扩展名到标准 MIME 类型的补充映射表
     */
    private static final Map<String, String> EXTENSION_MIME_MAP = Map.ofEntries(
        Map.entry("txt", "text/plain"),
        Map.entry("md", "text/markdown"),
        Map.entry("csv", "text/csv"),
        Map.entry("json", "application/json"),
        Map.entry("xml", "application/xml"),
        Map.entry("html", "text/html"),
        Map.entry("css", "text/css"),
        Map.entry("js", "text/javascript"),
        Map.entry("ts", "text/typescript"),
        Map.entry("java", "text/x-java-source"),
        Map.entry("py", "text/x-python"),
        Map.entry("sql", "application/sql"),
        Map.entry("yml", "application/yaml"),
        Map.entry("yaml", "application/yaml"),
        Map.entry("pdf", "application/pdf"),
        Map.entry("doc", "application/msword"),
        Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        Map.entry("xls", "application/vnd.ms-excel"),
        Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        Map.entry("ppt", "application/vnd.ms-powerpoint"),
        Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        Map.entry("png", "image/png"),
        Map.entry("jpg", "image/jpeg"),
        Map.entry("jpeg", "image/jpeg"),
        Map.entry("gif", "image/gif"),
        Map.entry("webp", "image/webp"),
        Map.entry("svg", "image/svg+xml"),
        Map.entry("mp3", "audio/mpeg"),
        Map.entry("wav", "audio/wav"),
        Map.entry("mp4", "video/mp4"),
        Map.entry("webm", "video/webm"),
        Map.entry("zip", "application/zip"),
        Map.entry("gz", "application/gzip")
    );

    /**
     * 进程内正在执行存量扫描的存储源 ID 集合，防止同源并发重入
     */
    private final Set<Long> inFlightScans = ConcurrentHashMap.newKeySet();

    /**
     * 存储源表 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    /**
     * 物理文件对象表 Mapper
     */
    private final FileObjectMapper fileObjectMapper;

    /**
     * 虚拟目录树节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    /**
     * 存储源配置加解密编解码器
     */
    private final StorageConfigCodec storageConfigCodec;

    /**
     * 异构存储适配器工厂
     */
    private final StorageAdapterFactory storageAdapterFactory;

    /**
     * 编程式短事务模板（网络 I/O 置于事务外，每条文件独立短事务入库）
     */
    private final TransactionTemplate transactionTemplate;

    @Override
    public StorageScanResponse scanSource(Long sourceId, StorageScanRequest request) {
        long startNanos = System.nanoTime();
        validateSourceId(sourceId);
        StorageScanRequest effectiveRequest = request != null ? request : new StorageScanRequest(null, null, null);
        validateScanPrefixLength(effectiveRequest.prefix());
        boolean directoryPrefixOnly = isDirectoryPrefixOnly(effectiveRequest.prefix());
        String prefix = normalizeScanPrefix(effectiveRequest.prefix());
        long targetParentId = effectiveRequest.effectiveTargetParentId();
        validateTargetParentId(targetParentId);
        ConflictStrategy strategy = effectiveRequest.effectiveConflictStrategy();

        if (!inFlightScans.add(sourceId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "该存储源正在执行存量扫描，请稍后重试");
        }
        try {
            return executeScan(sourceId, prefix, directoryPrefixOnly, targetParentId, strategy, startNanos);
        } finally {
            inFlightScans.remove(sourceId);
        }
    }

    private StorageScanResponse executeScan(
        Long sourceId,
        String prefix,
        boolean directoryPrefixOnly,
        long targetParentId,
        ConflictStrategy strategy,
        long startNanos
    ) {
        StorageSource source = requireActiveSource(sourceId);
        validateTargetParentExists(targetParentId);
        ScanSnapshot snapshot = new ScanSnapshot(
            sourceId,
            source.getSourceType(),
            source.getEncryptedConfig(),
            source.getBasePath()
        );
        StorageConfig config = storageConfigCodec.decryptConfig(
            sourceId,
            snapshot.sourceType(),
            snapshot.basePath(),
            snapshot.encryptedConfig()
        );
        StorageAdapter adapter = storageAdapterFactory.getAdapter(snapshot.sourceType());
        List<RemoteEntry> entries = listRemoteEntries(adapter, config, prefix, directoryPrefixOnly);

        ScanContext context = new ScanContext(snapshot, targetParentId, strategy);
        boolean aborted = true;
        try {
            processEntriesInBatches(entries, context);
            aborted = false;
        } finally {
            if (context.importedFiles > 0) {
                refreshUsedBytesOnExit(snapshot, aborted);
            }
        }

        long durationMs = elapsedMillis(startNanos);
        log.info("存储源存量扫描完成: sourceId={}, scanned={}, imported={}, dirs={}, existing={}, conflict={}, failed={}, durationMs={}",
            sourceId, entries.size(), context.importedFiles, context.createdDirectories,
            context.skippedExisting, context.skippedConflict, context.failedCount, durationMs);
        return new StorageScanResponse(
            sourceId,
            entries.size(),
            context.importedFiles,
            context.createdDirectories,
            context.skippedExisting,
            context.skippedConflict,
            context.failedCount,
            context.importedBytes,
            durationMs,
            context.warnings
        );
    }

    private List<RemoteEntry> listRemoteEntries(
        StorageAdapter adapter,
        StorageConfig config,
        String prefix,
        boolean directoryPrefixOnly
    ) {
        List<RemoteEntry> listed = adapter.listObjects(config, prefix);
        if (listed == null || listed.isEmpty()) {
            return List.of();
        }
        if (prefix.isEmpty()) {
            return listed;
        }
        List<RemoteEntry> filtered = new ArrayList<>(listed.size());
        for (RemoteEntry entry : listed) {
            if (matchesScanPrefix(entry, prefix, directoryPrefixOnly)) {
                filtered.add(entry);
            }
        }
        return filtered;
    }

    private boolean matchesScanPrefix(RemoteEntry entry, String prefix, boolean directoryPrefixOnly) {
        if (entry == null) {
            return true;
        }
        String normalizedKey;
        try {
            normalizedKey = StoragePathUtils.normalizeRelativeKey(entry.objectKey());
        } catch (StorageException ex) {
            // 保留异常条目交由后续流程显式计入失败告警，避免静默吞没
            return true;
        }
        String dirBoundary = prefix + ROOT_PATH;
        if (directoryPrefixOnly) {
            return normalizedKey.startsWith(dirBoundary);
        }
        return normalizedKey.equals(prefix) || normalizedKey.startsWith(dirBoundary);
    }

    private void processEntriesInBatches(List<RemoteEntry> entries, ScanContext context) {
        int total = entries.size();
        for (int start = 0; start < total; start += EXISTING_KEY_BATCH_SIZE) {
            int end = Math.min(start + EXISTING_KEY_BATCH_SIZE, total);
            List<PreparedEntry> batch = new ArrayList<>(end - start);
            Set<String> candidateKeys = new HashSet<>(end - start);
            for (int i = start; i < end; i++) {
                PreparedEntry prepared = prepareEntry(entries.get(i));
                batch.add(prepared);
                if (prepared.normalizedKey() != null) {
                    candidateKeys.add(prepared.normalizedKey());
                }
            }
            Set<String> batchExistingKeys = queryExistingKeys(context.snapshot.sourceId(), candidateKeys);
            for (PreparedEntry item : batch) {
                if (item.normalizedKey() == null) {
                    context.recordFailure(item.failureMessage());
                    continue;
                }
                if (batchExistingKeys.contains(item.normalizedKey())) {
                    context.skippedExisting++;
                    continue;
                }
                RemoteEntry entry = item.entry();
                long fileSize = entry.fileSize() == null ? ZERO_BYTES : Math.max(ZERO_BYTES, entry.fileSize());
                String[] segments = item.normalizedKey().split(ROOT_PATH);
                String fileName = segments[segments.length - 1];
                String mimeType = resolveMimeType(fileName, entry.mimeType());
                importWithUniqueRetry(item.normalizedKey(), segments, fileSize, mimeType, batchExistingKeys, context);
            }
        }
    }

    private Set<String> queryExistingKeys(Long sourceId, Set<String> candidateKeys) {
        if (candidateKeys.isEmpty()) {
            return new HashSet<>();
        }
        List<String> existing = fileObjectMapper.selectExistingObjectKeys(sourceId, candidateKeys);
        if (existing == null || existing.isEmpty()) {
            return new HashSet<>();
        }
        return new HashSet<>(existing);
    }

    private void importWithUniqueRetry(
        String objectKey,
        String[] segments,
        long fileSize,
        String mimeType,
        Set<String> batchExistingKeys,
        ScanContext context
    ) {
        int retries = Math.clamp(segments.length, MIN_UNIQUE_RETRY, MAX_UNIQUE_RETRY);
        int maxAttempts = retries + 1;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                EntryOutcome outcome = transactionTemplate.execute(
                    status -> importEntryInTransaction(status, objectKey, segments, fileSize, mimeType, context)
                );
                applyOutcome(outcome, objectKey, fileSize, batchExistingKeys, context);
                return;
            } catch (DataIntegrityViolationException ex) {
                boolean retry = handleIntegrityViolation(
                    ex, objectKey, attempt, maxAttempts, batchExistingKeys, context
                );
                if (!retry) {
                    return;
                }
            }
        }
    }

    private EntryOutcome importEntryInTransaction(
        TransactionStatus txStatus,
        String objectKey,
        String[] segments,
        long fileSize,
        String mimeType,
        ScanContext context
    ) {
        verifySourceSnapshotForUpdate(context.snapshot);
        String currentParentPath = verifyAndLockTargetParentPath(context.targetParentId);

        long currentParentId = context.targetParentId;
        int createdDirs = 0;
        Map<String, Long> localRemappedDirs = new HashMap<>(INITIAL_REMAPPED_DIR_CAPACITY);

        for (int i = 0; i < segments.length - 1; i++) {
            DirResolution dir = resolveOrCreateDirectory(currentParentId, currentParentPath, segments[i], localRemappedDirs, context);
            if (dir.outcomeStatus() != OutcomeStatus.IMPORTED) {
                txStatus.setRollbackOnly();
                return new EntryOutcome(dir.outcomeStatus(), 0, dir.warning(), null);
            }
            if (dir.created()) {
                createdDirs++;
            }
            currentParentId = dir.node().getId();
            currentParentPath = dir.node().getLogicalPath();
        }

        String rawFileName = segments[segments.length - 1];
        NameResolution fileRes = resolveFileNameAndPath(currentParentId, currentParentPath, rawFileName, context.strategy);
        if (fileRes.outcomeStatus() != OutcomeStatus.IMPORTED) {
            txStatus.setRollbackOnly();
            return new EntryOutcome(fileRes.outcomeStatus(), 0, fileRes.warning(), null);
        }

        Instant now = nowMicros();
        FileObject fileObject = buildFileObject(context.snapshot.sourceId(), objectKey, fileSize, mimeType, now);
        fileObjectMapper.insert(fileObject);

        VirtualNode fileNode = buildVirtualNode(
            currentParentId, VirtualNodeType.FILE, fileRes.name(), fileRes.logicalPath(), fileObject.getId(), now
        );
        virtualNodeMapper.insert(fileNode);
        return new EntryOutcome(OutcomeStatus.IMPORTED, createdDirs, null, localRemappedDirs);
    }

    private DirResolution resolveOrCreateDirectory(
        long parentId,
        String parentPath,
        String segment,
        Map<String, Long> localRemappedDirs,
        ScanContext context
    ) {
        VirtualNode existing = virtualNodeMapper.selectActiveByParentIdAndName(parentId, segment);
        if (existing != null && existing.getNodeType() == VirtualNodeType.DIR) {
            return DirResolution.reused(existing);
        }
        String cacheKey = parentId + ROOT_PATH + segment;
        if (existing != null) {
            if (context.strategy == ConflictStrategy.SKIP) {
                return DirResolution.abort(OutcomeStatus.SKIPPED_CONFLICT, "目录段与既有文件重名已跳过: " + segment);
            }
            VirtualNode cachedDir = findActiveCachedDir(context.remappedDirs.get(cacheKey), parentId);
            if (cachedDir != null) {
                return DirResolution.reused(cachedDir);
            }
        }

        String dirName = existing == null
            ? segment
            : allocateUniqueName(parentId, segment, false);
        if (dirName == null) {
            return DirResolution.abort(OutcomeStatus.FAILED, "目录重命名失败，无法生成合法唯一名称: " + segment);
        }
        String logicalPath = joinLogicalPath(parentPath, dirName);
        if (logicalPath.length() > MAX_LOGICAL_PATH_LENGTH) {
            return DirResolution.abort(OutcomeStatus.FAILED, "逻辑目录路径超出 2048 字符上限: " + dirName);
        }
        Instant now = nowMicros();
        VirtualNode created = buildVirtualNode(parentId, VirtualNodeType.DIR, dirName, logicalPath, null, now);
        virtualNodeMapper.insert(created);
        if (existing != null) {
            localRemappedDirs.put(cacheKey, created.getId());
        }
        return DirResolution.created(created);
    }

    private VirtualNode findActiveCachedDir(Long cachedId, long expectedParentId) {
        if (cachedId == null) {
            return null;
        }
        VirtualNode node = virtualNodeMapper.selectById(cachedId);
        boolean activeDirUnderParent = node != null
            && node.getStatus() == VirtualNodeStatus.ACTIVE
            && node.getNodeType() == VirtualNodeType.DIR
            && Objects.equals(node.getParentId(), expectedParentId);
        return activeDirUnderParent ? node : null;
    }

    private NameResolution resolveFileNameAndPath(
        long parentId,
        String parentPath,
        String rawFileName,
        ConflictStrategy strategy
    ) {
        VirtualNode existing = virtualNodeMapper.selectActiveByParentIdAndName(parentId, rawFileName);
        String finalName = rawFileName;
        if (existing != null) {
            if (strategy == ConflictStrategy.SKIP) {
                return NameResolution.abort(OutcomeStatus.SKIPPED_CONFLICT, "同名文件冲突已跳过: " + rawFileName);
            }
            finalName = allocateUniqueName(parentId, rawFileName, true);
            if (finalName == null) {
                return NameResolution.abort(OutcomeStatus.FAILED, "文件重命名失败，无法生成合法唯一名称: " + rawFileName);
            }
        }
        String logicalPath = joinLogicalPath(parentPath, finalName);
        if (logicalPath.length() > MAX_LOGICAL_PATH_LENGTH) {
            return NameResolution.abort(OutcomeStatus.FAILED, "逻辑文件路径超出 2048 字符上限: " + finalName);
        }
        return NameResolution.ok(finalName, logicalPath);
    }

    private String allocateUniqueName(long parentId, String originalName, boolean preserveExtension) {
        Set<String> existingNames = new HashSet<>(virtualNodeMapper.selectActiveNamesByParentId(parentId));
        NameParts parts = splitNameParts(originalName, preserveExtension);
        for (int index = 1; index <= MAX_RENAME_ATTEMPTS; index++) {
            String candidate = buildRenameCandidate(originalName, parts, index);
            if (candidate == null) {
                return null;
            }
            if (!existingNames.contains(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private String buildRenameCandidate(String originalName, NameParts parts, int index) {
        String suffix = " (" + index + ")" + parts.extension();
        int maxStemLength = MAX_NODE_NAME_LENGTH - suffix.length();
        if (maxStemLength > 0) {
            String stem = parts.stem().length() > maxStemLength
                ? parts.stem().substring(0, maxStemLength)
                : parts.stem();
            return stem + suffix;
        }
        if (parts.extension().isEmpty()) {
            return null;
        }
        // 点号极靠前的超长“伪扩展名”合法文件名回退为按整体名称截断拼接序号
        String plainSuffix = " (" + index + ")";
        int maxWholeLength = MAX_NODE_NAME_LENGTH - plainSuffix.length();
        if (maxWholeLength <= 0) {
            return null;
        }
        String base = originalName.length() > maxWholeLength
            ? originalName.substring(0, maxWholeLength)
            : originalName;
        return base + plainSuffix;
    }

    private NameParts splitNameParts(String name, boolean preserveExtension) {
        if (!preserveExtension) {
            return new NameParts(name, "");
        }
        int lastDot = name.lastIndexOf('.');
        boolean hasExtension = lastDot > 0 && lastDot < name.length() - 1;
        if (!hasExtension) {
            return new NameParts(name, "");
        }
        return new NameParts(name.substring(0, lastDot), name.substring(lastDot));
    }

    private boolean handleIntegrityViolation(
        DataIntegrityViolationException ex,
        String objectKey,
        int attempt,
        int maxAttempts,
        Set<String> batchExistingKeys,
        ScanContext context
    ) {
        if (!SqlStateUtils.isUniqueViolation(ex)) {
            context.recordFailure("单条入库触发约束异常，已跳过: " + objectKey);
            log.warn("存量扫描单条约束异常: sourceId={}, sqlState={}, errorType={}",
                context.snapshot.sourceId(), SqlStateUtils.extractSqlState(ex), ex.getClass().getSimpleName());
            return false;
        }
        if (existsFileObject(context.snapshot.sourceId(), objectKey)) {
            batchExistingKeys.add(objectKey);
            context.skippedExisting++;
            return false;
        }
        if (attempt < maxAttempts) {
            return true;
        }
        if (context.strategy == ConflictStrategy.SKIP) {
            context.skippedConflict++;
            context.addWarning("并发同名冲突已跳过: " + objectKey);
        } else {
            context.recordFailure("并发命名冲突重试耗尽，入库失败: " + objectKey);
        }
        return false;
    }

    private boolean existsFileObject(Long sourceId, String objectKey) {
        Long count = fileObjectMapper.selectCount(
            new LambdaQueryWrapper<FileObject>()
                .eq(FileObject::getStorageSourceId, sourceId)
                .eq(FileObject::getObjectKey, objectKey)
        );
        return count != null && count > 0L;
    }

    private void applyOutcome(
        EntryOutcome outcome,
        String objectKey,
        long fileSize,
        Set<String> batchExistingKeys,
        ScanContext context
    ) {
        if (outcome == null) {
            context.recordFailure("单条入库事务未返回结果: " + objectKey);
            return;
        }
        switch (outcome.status()) {
            case IMPORTED -> {
                context.importedFiles++;
                context.createdDirectories += outcome.createdDirs();
                context.importedBytes += fileSize;
                batchExistingKeys.add(objectKey);
                if (outcome.remappedDirs() != null && !outcome.remappedDirs().isEmpty()) {
                    context.remappedDirs.putAll(outcome.remappedDirs());
                }
            }
            case SKIPPED_CONFLICT -> {
                context.skippedConflict++;
                context.addWarning(outcome.warning());
            }
            case FAILED -> context.recordFailure(outcome.warning());
            default -> context.recordFailure("单条入库状态未知，已跳过: " + objectKey);
        }
    }

    private void refreshUsedBytesOnExit(ScanSnapshot snapshot, boolean aborted) {
        if (!aborted) {
            refreshUsedBytesIfNeeded(snapshot);
            return;
        }
        try {
            refreshUsedBytesIfNeeded(snapshot);
        } catch (RuntimeException ex) {
            log.warn("扫描中止后刷新存储源已用容量失败: sourceId={}, errorType={}",
                snapshot.sourceId(), ex.getClass().getSimpleName());
        }
    }

    private void refreshUsedBytesIfNeeded(ScanSnapshot snapshot) {
        if (snapshot.sourceType() == StorageType.LOCAL) {
            return;
        }
        transactionTemplate.executeWithoutResult(status -> {
            StorageSource locked = storageSourceMapper.selectByIdForUpdate(snapshot.sourceId());
            if (locked == null || locked.getHealthStatus() == HealthStatus.DISABLED) {
                return;
            }
            boolean snapshotUnchanged = Objects.equals(locked.getEncryptedConfig(), snapshot.encryptedConfig())
                && Objects.equals(locked.getBasePath(), snapshot.basePath());
            if (!snapshotUnchanged) {
                return;
            }
            long managedBytes = Math.max(ZERO_BYTES, fileObjectMapper.sumFileSizeByStorageSourceId(snapshot.sourceId()));
            boolean shouldUpdate = snapshot.sourceType() == StorageType.S3
                || locked.getLastProbedAt() == null
                || locked.getUsedBytes() == null
                || locked.getUsedBytes() < managedBytes;
            if (!shouldUpdate || Objects.equals(locked.getUsedBytes(), managedBytes)) {
                return;
            }
            storageSourceMapper.update(null, new LambdaUpdateWrapper<StorageSource>()
                .eq(StorageSource::getId, snapshot.sourceId())
                .set(StorageSource::getUsedBytes, managedBytes)
                .set(StorageSource::getUpdatedAt, nowMicros()));
        });
    }

    private PreparedEntry prepareEntry(RemoteEntry entry) {
        if (entry == null) {
            return PreparedEntry.invalid("远端返回空文件条目，已跳过");
        }
        String normalized;
        try {
            normalized = StoragePathUtils.normalizeRelativeKey(entry.objectKey());
        } catch (StorageException ex) {
            return PreparedEntry.invalid("跳过非法对象键条目: " + ex.getMessage());
        }
        if (normalized.length() > MAX_OBJECT_KEY_LENGTH) {
            return PreparedEntry.invalid("对象键长度超出 1024 字符上限，已跳过");
        }
        for (String segment : normalized.split(ROOT_PATH)) {
            if (segment.length() > MAX_NODE_NAME_LENGTH) {
                return PreparedEntry.invalid(
                    "路径段名称超出 255 字符上限，已跳过: " + segment.substring(0, MAX_WARNING_SEGMENT_PREVIEW_LENGTH)
                );
            }
        }
        return PreparedEntry.valid(entry, normalized);
    }

    private String resolveMimeType(String fileName, String rawMimeType) {
        String mediaType = normalizeMediaType(rawMimeType);
        if (!mediaType.isEmpty() && !DEFAULT_MIME_TYPE.equals(mediaType)) {
            return mediaType.length() > MAX_MIME_TYPE_LENGTH
                ? mediaType.substring(0, MAX_MIME_TYPE_LENGTH)
                : mediaType;
        }
        int lastDot = fileName.lastIndexOf('.');
        boolean hasExtension = lastDot > 0 && lastDot < fileName.length() - 1;
        if (!hasExtension) {
            return DEFAULT_MIME_TYPE;
        }
        String ext = fileName.substring(lastDot + 1).toLowerCase(Locale.ROOT);
        return EXTENSION_MIME_MAP.getOrDefault(ext, DEFAULT_MIME_TYPE);
    }

    private String normalizeMediaType(String rawMimeType) {
        if (rawMimeType == null) {
            return "";
        }
        int semiIndex = rawMimeType.indexOf(MIME_PARAM_DELIMITER);
        String base = semiIndex >= 0 ? rawMimeType.substring(0, semiIndex) : rawMimeType;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    private boolean isDirectoryPrefixOnly(String rawPrefix) {
        if (rawPrefix == null || rawPrefix.isBlank()) {
            return false;
        }
        String trimmed = rawPrefix.trim();
        char lastChar = trimmed.charAt(trimmed.length() - 1);
        return lastChar == '/' || lastChar == WINDOWS_SEPARATOR;
    }

    private String normalizeScanPrefix(String rawPrefix) {
        if (rawPrefix == null || rawPrefix.isBlank()) {
            return "";
        }
        return StoragePathUtils.normalizePrefix(rawPrefix);
    }

    private void validateScanPrefixLength(String rawPrefix) {
        if (rawPrefix != null && rawPrefix.length() > StorageScanRequest.MAX_PREFIX_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "扫描前缀长度不能超过 512 个字符");
        }
    }

    private StorageSource requireActiveSource(Long sourceId) {
        StorageSource source = storageSourceMapper.selectById(sourceId);
        if (source == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
        }
        if (source.getHealthStatus() == HealthStatus.DISABLED) {
            throw new BusinessException(ErrorCode.CONFLICT, "存储源已停用，请先启用后再执行存量扫描");
        }
        return source;
    }

    private void verifySourceSnapshotForUpdate(ScanSnapshot snapshot) {
        StorageSource current = storageSourceMapper.selectByIdForUpdate(snapshot.sourceId());
        if (current == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "扫描期间存储源已被删除");
        }
        if (current.getHealthStatus() == HealthStatus.DISABLED) {
            throw new BusinessException(ErrorCode.CONFLICT, "扫描期间存储源已停用，扫描已中止");
        }
        boolean configChanged = !Objects.equals(current.getEncryptedConfig(), snapshot.encryptedConfig())
            || !Objects.equals(current.getBasePath(), snapshot.basePath());
        if (configChanged) {
            throw new BusinessException(ErrorCode.CONFLICT, "扫描期间存储源配置已变更，请重新扫描");
        }
    }

    private void validateTargetParentExists(long targetParentId) {
        if (targetParentId == ROOT_PARENT_ID) {
            return;
        }
        VirtualNode target = virtualNodeMapper.selectById(targetParentId);
        boolean activeTarget = target != null && target.getStatus() == VirtualNodeStatus.ACTIVE;
        if (!activeTarget) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目标父目录不存在或已失效");
        }
        if (target.getNodeType() != VirtualNodeType.DIR) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标父节点必须是目录");
        }
    }

    private String verifyAndLockTargetParentPath(long targetParentId) {
        if (targetParentId == ROOT_PARENT_ID) {
            return ROOT_PATH;
        }
        VirtualNode target = virtualNodeMapper.selectByIdForShare(targetParentId);
        boolean validDir = target != null
            && target.getStatus() == VirtualNodeStatus.ACTIVE
            && target.getNodeType() == VirtualNodeType.DIR
            && target.getLogicalPath() != null
            && !target.getLogicalPath().isBlank();
        if (!validDir) {
            throw new BusinessException(ErrorCode.CONFLICT, "扫描期间目标父目录已失效，扫描已中止");
        }
        return target.getLogicalPath();
    }

    private String joinLogicalPath(String parentPath, String name) {
        return parentPath.endsWith(ROOT_PATH) ? parentPath + name : parentPath + ROOT_PATH + name;
    }

    private FileObject buildFileObject(Long sourceId, String objectKey, long fileSize, String mimeType, Instant now) {
        FileObject entity = new FileObject();
        entity.setStorageSourceId(sourceId);
        entity.setObjectKey(objectKey);
        entity.setFileSize(fileSize);
        entity.setMimeType(mimeType);
        entity.setRefCount(DEFAULT_REF_COUNT);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        return entity;
    }

    private VirtualNode buildVirtualNode(
        long parentId,
        VirtualNodeType nodeType,
        String name,
        String logicalPath,
        Long fileObjectId,
        Instant now
    ) {
        VirtualNode node = new VirtualNode();
        node.setParentId(parentId);
        node.setNodeType(nodeType);
        node.setName(name);
        node.setLogicalPath(logicalPath);
        node.setFileObjectId(fileObjectId);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        return node;
    }

    private void validateSourceId(Long sourceId) {
        if (sourceId == null || sourceId < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
    }

    private void validateTargetParentId(long targetParentId) {
        if (targetParentId < ROOT_PARENT_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标父目录 ID 不能小于 0");
        }
    }

    private Instant nowMicros() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private long elapsedMillis(long startNanos) {
        return Math.max(ZERO_BYTES, (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND);
    }

    /**
     * 单条存量文件扫描入库处理结果状态
     */
    private enum OutcomeStatus {

        /**
         * 成功纳管入库
         */
        IMPORTED,

        /**
         * 因同名冲突策略跳过
         */
        SKIPPED_CONFLICT,

        /**
         * 单条校验或写入失败
         */
        FAILED
    }

    /**
     * 扫描开始时捕获的存储源不可变快照（覆写 {@code toString} 屏蔽密文）
     *
     * @param sourceId        存储源 ID
     * @param sourceType      存储类型
     * @param encryptedConfig 加密配置密文
     * @param basePath        存储源基准路径
     */
    record ScanSnapshot(Long sourceId, StorageType sourceType, String encryptedConfig, String basePath) {

        @Override
        public String toString() {
            return "ScanSnapshot[sourceId=" + sourceId
                + ", sourceType=" + sourceType
                + ", encryptedConfig=***"
                + ", basePath=" + basePath + "]";
        }
    }

    /**
     * 节点名称拆分后的主干与扩展名
     *
     * @param stem      名称主干
     * @param extension 含前导点的扩展名（无扩展名时为空串）
     */
    private record NameParts(String stem, String extension) {
    }

    /**
     * 批次内预校验后的远端条目包装
     *
     * @param entry          原始远端条目
     * @param normalizedKey  规范化相对对象键（非法条目为 {@code null}）
     * @param failureMessage 预校验失败原因（合法条目为 {@code null}）
     */
    private record PreparedEntry(RemoteEntry entry, String normalizedKey, String failureMessage) {

        private static PreparedEntry valid(RemoteEntry entry, String normalizedKey) {
            return new PreparedEntry(entry, normalizedKey, null);
        }

        private static PreparedEntry invalid(String failureMessage) {
            return new PreparedEntry(null, null, failureMessage);
        }
    }

    /**
     * 单条文件事务执行结果
     *
     * @param status       处理状态
     * @param createdDirs  新建目录数
     * @param warning      告警摘要
     * @param remappedDirs 事务内新增的冲突重命名目录映射
     */
    private record EntryOutcome(
        OutcomeStatus status,
        int createdDirs,
        String warning,
        Map<String, Long> remappedDirs
    ) {
    }

    /**
     * 单级逻辑目录解析结果
     *
     * @param outcomeStatus 处理状态
     * @param node          复用的或新建的目录节点
     * @param created       是否为本轮新建目录
     * @param warning       失败或跳过告警
     */
    private record DirResolution(OutcomeStatus outcomeStatus, VirtualNode node, boolean created, String warning) {

        private static DirResolution reused(VirtualNode node) {
            return new DirResolution(OutcomeStatus.IMPORTED, node, false, null);
        }

        private static DirResolution created(VirtualNode node) {
            return new DirResolution(OutcomeStatus.IMPORTED, node, true, null);
        }

        private static DirResolution abort(OutcomeStatus status, String warning) {
            return new DirResolution(status, null, false, warning);
        }
    }

    /**
     * 文件节点名称与逻辑路径解析结果
     *
     * @param outcomeStatus 处理状态
     * @param name          最终文件名
     * @param logicalPath   最终逻辑路径
     * @param warning       失败或跳过告警
     */
    private record NameResolution(OutcomeStatus outcomeStatus, String name, String logicalPath, String warning) {

        private static NameResolution ok(String name, String logicalPath) {
            return new NameResolution(OutcomeStatus.IMPORTED, name, logicalPath, null);
        }

        private static NameResolution abort(OutcomeStatus status, String warning) {
            return new NameResolution(status, null, null, warning);
        }
    }

    /**
     * 单轮扫描执行期间的累计统计与目录重映射上下文
     */
    private static final class ScanContext {

        /**
         * 存储源启动快照
         */
        private final ScanSnapshot snapshot;

        /**
         * 目标挂载父目录 ID
         */
        private final long targetParentId;

        /**
         * 生效的同名冲突处理策略
         */
        private final ConflictStrategy strategy;

        /**
         * 单轮已提交的冲突重命名目录映射缓存（键为 {@code parentId/segment}）
         */
        private final Map<String, Long> remappedDirs = new HashMap<>(INITIAL_REMAPPED_DIR_CAPACITY);

        /**
         * 有界告警摘要列表
         */
        private final List<String> warnings = new ArrayList<>();

        /**
         * 成功纳管的文件数量
         */
        private int importedFiles;

        /**
         * 新建的虚拟目录数量
         */
        private int createdDirectories;

        /**
         * 因已存在而幂等跳过的数量
         */
        private int skippedExisting;

        /**
         * 因同名冲突策略跳过的数量
         */
        private int skippedConflict;

        /**
         * 校验或写入失败的数量
         */
        private int failedCount;

        /**
         * 本轮成功纳管的文件总字节数
         */
        private long importedBytes;

        private ScanContext(
            ScanSnapshot snapshot,
            long targetParentId,
            ConflictStrategy strategy
        ) {
            this.snapshot = snapshot;
            this.targetParentId = targetParentId;
            this.strategy = strategy;
        }

        private void recordFailure(String message) {
            failedCount++;
            addWarning(message);
        }

        private void addWarning(String message) {
            if (message != null && warnings.size() < MAX_WARNINGS) {
                warnings.add(message);
            }
        }
    }
}
