package com.multiclouddrive.dedup.support.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.dedup.model.HashLoadOutcome;
import com.multiclouddrive.dedup.model.HashLoadOutcome.Status;
import com.multiclouddrive.dedup.support.DedupHashLoader;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.support.FileHashSupport;
import com.multiclouddrive.vfs.support.FileHashSupport.FileHashResult;
import com.multiclouddrive.vfs.support.HashingUploadInputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;

/**
 * 面向异构存储源的按需 L2/L3 双哈希懒加载器实现
 *
 * <p>策略要点：
 * <ul>
 *     <li>{@code <= 8 KB} 小文件在 L2 阶段单流双算并同时回填 {@code quick_hash} 与 {@code sha256}；</li>
 *     <li>{@code > 8 KB} 大文件在 L2 阶段仅读取首尾各 4 KB 分片，L3 阶段流式全量校验长度与 {@code quick_hash}；</li>
 *     <li>跳过 {@code OFFLINE}/{@code DISABLED} 源零 I/O；仅 {@code 503}/I/O 异常触发 {@code ONLINE -> DEGRADED}
 *     并计入任务级连续失败熔断；{@code 404} 与内容漂移绝不误降级存储源，且告警严格脱敏不含 {@code objectKey}。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DedupHashLoaderImpl implements DedupHashLoader {

    /**
     * 字节读取结束标识
     */
    private static final int EOF = -1;

    /**
     * 零字节常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 小文件防扩容探测额外字节数
     */
    private static final int EXTRA_PROBE_BYTE = 1;

    /**
     * 头部 4 KB 分片结束偏移量（含）
     */
    private static final long HEAD_SEGMENT_END = FileHashSupport.QUICK_HASH_SEGMENT_BYTES - 1L;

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
     * 存储适配层基础配置（提供流式缓冲区大小）
     */
    private final StorageProperties storageProperties;

    /**
     * 编程式短事务模板（仅用于 {@code 503} 时静默降级 {@code ONLINE -> DEGRADED}）
     */
    private final TransactionTemplate transactionTemplate;

    /**
     * {@inheritDoc}
     */
    @Override
    public HashLoadOutcome ensureQuickHash(TargetObject target, LoadContext context) {
        validateInputs(target, context);
        if (hasText(target.existingQuickHash())) {
            return HashLoadOutcome.cached(
                target.existingQuickHash(), target.existingSha256(), target.storageSourceId()
            );
        }
        PreparedSource prepared = prepareReadableSource(target, context);
        if (prepared.skipOutcome() != null) {
            return prepared.skipOutcome();
        }
        if (target.fileSize() <= FileHashSupport.QUICK_HASH_FULL_THRESHOLD_BYTES) {
            return loadSmallFileDualHash(target, prepared, context);
        }
        return loadLargeFileQuickHash(target, prepared, context);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public HashLoadOutcome ensureSha256(TargetObject target, LoadContext context) {
        validateInputs(target, context);
        if (hasText(target.existingSha256())) {
            return HashLoadOutcome.cached(
                target.existingQuickHash(), target.existingSha256(), target.storageSourceId()
            );
        }
        PreparedSource prepared = prepareReadableSource(target, context);
        if (prepared.skipOutcome() != null) {
            return prepared.skipOutcome();
        }
        return loadFullSha256(target, prepared, context);
    }

    private HashLoadOutcome loadSmallFileDualHash(TargetObject target, PreparedSource prepared, LoadContext context) {
        long fileSize = target.fileSize();
        int expectedLength = (int) fileSize;
        byte[] buffer = new byte[expectedLength + EXTRA_PROBE_BYTE];
        try (InputStream in = prepared.adapter().openStream(prepared.config(), target.objectKey())) {
            int bytesRead = readUpTo(in, buffer, buffer.length);
            context.recordRemoteReadSuccess(target.storageSourceId());
            if (bytesRead != expectedLength) {
                log.warn("L2 小文件实际长度与库内记录不一致，已跳过: fileObjectId={}, sourceId={}, expected={}, actual={}",
                    target.fileObjectId(), target.storageSourceId(), expectedLength, bytesRead);
                return HashLoadOutcome.skipped(
                    Status.SKIPPED_CONTENT_DRIFT, target.storageSourceId(),
                    "存储源 #" + target.storageSourceId() + " 上文件长度与记录不一致，已跳过"
                );
            }
            String quickHash = FileHashSupport.computeQuickHashForSmallFile(buffer, expectedLength, fileSize);
            MessageDigest shaDigest = FileHashSupport.newSha256Digest();
            if (expectedLength > 0) {
                shaDigest.update(buffer, 0, expectedLength);
            }
            String sha256 = FileHashSupport.toLowerHex(shaDigest.digest());
            if (hasText(target.existingSha256()) && !target.existingSha256().equals(sha256)) {
                return contentDriftOutcome(target, "小文件单流双算校验 sha256 发生漂移");
            }
            fileObjectMapper.updateDualHashIfAbsent(target.fileObjectId(), quickHash, sha256, nowMicros());
            return HashLoadOutcome.loaded(quickHash, sha256, target.storageSourceId());
        } catch (StorageException ex) {
            return handleStorageException(target, context, ex, false);
        } catch (IOException ex) {
            return handleUnavailableIo(target, context, ex);
        }
    }

    private HashLoadOutcome loadLargeFileQuickHash(TargetObject target, PreparedSource prepared, LoadContext context) {
        long fileSize = target.fileSize();
        long tailStart = fileSize - FileHashSupport.QUICK_HASH_SEGMENT_BYTES;
        // 尾部区间多探测 1 字节，利用适配器 EOF 安全截断契约检出远端大文件扩容
        long tailEnd = fileSize < Long.MAX_VALUE ? fileSize : fileSize - 1L;
        byte[] head = new byte[FileHashSupport.QUICK_HASH_SEGMENT_BYTES];
        byte[] tailProbe = new byte[FileHashSupport.QUICK_HASH_SEGMENT_BYTES + EXTRA_PROBE_BYTE];
        try {
            try (InputStream headStream = prepared.adapter().openRangeStream(
                prepared.config(), target.objectKey(), ZERO_BYTES, HEAD_SEGMENT_END
            )) {
                int headRead = readUpTo(headStream, head, head.length);
                context.recordRemoteReadSuccess(target.storageSourceId());
                if (headRead != head.length) {
                    return contentDriftOutcome(target, "头部 4 KB 分片不足");
                }
            }
            int tailRead;
            try (InputStream tailStream = prepared.adapter().openRangeStream(
                prepared.config(), target.objectKey(), tailStart, tailEnd
            )) {
                tailRead = readUpTo(tailStream, tailProbe, tailProbe.length);
                context.recordRemoteReadSuccess(target.storageSourceId());
            }
            if (tailRead < FileHashSupport.QUICK_HASH_SEGMENT_BYTES) {
                return contentDriftOutcome(target, "尾部 4 KB 分片不足");
            }
            if (tailRead > FileHashSupport.QUICK_HASH_SEGMENT_BYTES) {
                return contentDriftOutcome(target, "远端大文件发生扩容，尾部字节超出预期大小");
            }
            byte[] tail = Arrays.copyOf(tailProbe, FileHashSupport.QUICK_HASH_SEGMENT_BYTES);
            String quickHash = FileHashSupport.computeQuickHashFromSegments(head, tail, fileSize);
            fileObjectMapper.updateQuickHashIfAbsent(target.fileObjectId(), quickHash, nowMicros());
            return HashLoadOutcome.loaded(quickHash, null, target.storageSourceId());
        } catch (StorageException ex) {
            return handleStorageException(target, context, ex, true);
        } catch (IOException ex) {
            return handleUnavailableIo(target, context, ex);
        }
    }

    private HashLoadOutcome loadFullSha256(TargetObject target, PreparedSource prepared, LoadContext context) {
        long fileSize = target.fileSize();
        byte[] buffer = new byte[resolveStreamBufferSize()];
        try (InputStream rawStream = prepared.adapter().openStream(prepared.config(), target.objectKey());
             HashingUploadInputStream hashingStream = new HashingUploadInputStream(rawStream)) {
            int readCount;
            while ((readCount = hashingStream.read(buffer)) != EOF) {
                if (readCount > 0 && hashingStream.getBytesRead() > fileSize) {
                    context.recordRemoteReadSuccess(target.storageSourceId());
                    return contentDriftOutcome(target, "实际读取长度超出记录");
                }
            }
            context.recordRemoteReadSuccess(target.storageSourceId());
            FileHashResult result = hashingStream.finish();
            if (result.bytesRead() != fileSize) {
                return contentDriftOutcome(target, "实际字节长度与记录不一致");
            }
            if (hasText(target.existingQuickHash()) && !target.existingQuickHash().equals(result.quickHash())) {
                return contentDriftOutcome(target, "全量流校验 quick_hash 发生漂移");
            }
            Instant now = nowMicros();
            if (hasText(target.existingQuickHash())) {
                fileObjectMapper.updateSha256IfAbsent(target.fileObjectId(), result.sha256(), now);
            } else {
                fileObjectMapper.updateDualHashIfAbsent(
                    target.fileObjectId(), result.quickHash(), result.sha256(), now
                );
            }
            return HashLoadOutcome.loaded(result.quickHash(), result.sha256(), target.storageSourceId());
        } catch (StorageException ex) {
            return handleStorageException(target, context, ex, false);
        } catch (IOException ex) {
            return handleUnavailableIo(target, context, ex);
        }
    }

    private PreparedSource prepareReadableSource(TargetObject target, LoadContext context) {
        Long sourceId = target.storageSourceId();
        if (sourceId == null) {
            return PreparedSource.skip(HashLoadOutcome.skipped(
                Status.SKIPPED_SOURCE_UNAVAILABLE, null, "物理文件缺失所属存储源标识，已跳过"
            ));
        }
        if (context.isCircuitOpen(sourceId)) {
            return PreparedSource.skip(HashLoadOutcome.skipped(
                Status.SKIPPED_CIRCUIT_OPEN, sourceId,
                "存储源 #" + sourceId + " 连续不可达已熔断，跳过剩余文件读取"
            ));
        }
        StorageSource source = loadOrCacheSource(sourceId, context);
        if (source == null) {
            return PreparedSource.skip(HashLoadOutcome.skipped(
                Status.SKIPPED_SOURCE_UNAVAILABLE, sourceId,
                "存储源 #" + sourceId + " 不存在，已跳过"
            ));
        }
        HealthStatus healthStatus = source.getHealthStatus();
        if (healthStatus == HealthStatus.OFFLINE || healthStatus == HealthStatus.DISABLED) {
            return PreparedSource.skip(HashLoadOutcome.skipped(
                Status.SKIPPED_SOURCE_UNAVAILABLE, sourceId,
                "存储源 #" + sourceId + " 当前处于 " + healthStatus + " 状态，已跳过"
            ));
        }
        try {
            StorageConfig config = loadOrCacheConfig(source, context);
            StorageAdapter adapter = storageAdapterFactory.getAdapter(source.getSourceType());
            return PreparedSource.ready(config, adapter);
        } catch (RuntimeException ex) {
            log.warn("查重准备存储源配置失败: fileObjectId={}, sourceId={}, errorType={}",
                target.fileObjectId(), sourceId, ex.getClass().getSimpleName());
            return PreparedSource.skip(HashLoadOutcome.skipped(
                Status.SKIPPED_REMOTE_ERROR, sourceId,
                "存储源 #" + sourceId + " 运行时配置不可用，已跳过"
            ));
        }
    }

    private StorageSource loadOrCacheSource(Long sourceId, LoadContext context) {
        if (context.hasCachedSource(sourceId)) {
            return context.getCachedSource(sourceId);
        }
        StorageSource source = storageSourceMapper.selectById(sourceId);
        context.cacheSource(sourceId, source);
        return source;
    }

    private StorageConfig loadOrCacheConfig(StorageSource source, LoadContext context) {
        Long sourceId = source.getId();
        StorageConfig cached = context.getCachedConfig(sourceId);
        if (cached != null) {
            return cached;
        }
        StorageConfig decrypted = storageConfigCodec.decryptConfig(
            sourceId, source.getSourceType(), source.getBasePath(), source.getEncryptedConfig()
        );
        context.cacheConfig(sourceId, decrypted);
        return decrypted;
    }

    private HashLoadOutcome handleStorageException(
        TargetObject target,
        LoadContext context,
        StorageException ex,
        boolean rangeRead
    ) {
        Long sourceId = target.storageSourceId();
        ErrorCode code = ex.getErrorCode();
        if (code == ErrorCode.NOT_FOUND) {
            log.warn("查重远端文件缺失(404)，不降级存储源: fileObjectId={}, sourceId={}",
                target.fileObjectId(), sourceId);
            return HashLoadOutcome.skipped(
                Status.SKIPPED_NOT_FOUND, sourceId,
                "存储源 #" + sourceId + " 上物理文件不存在(404)，已跳过"
            );
        }
        if (rangeRead && (code == ErrorCode.BAD_REQUEST || code == ErrorCode.RANGE_NOT_SATISFIABLE)) {
            return contentDriftOutcome(target, "分片读取区间越界或文件已被截断");
        }
        if (code == ErrorCode.STORAGE_UNAVAILABLE) {
            degradeOnlineSourceQuietly(sourceId, context);
            boolean tripped = context.recordUnavailableFailure(sourceId);
            log.warn("查重读取遇到存储源不可达(503): fileObjectId={}, sourceId={}, circuitTripped={}",
                target.fileObjectId(), sourceId, tripped);
            String warning = tripped
                ? "存储源 #" + sourceId + " 连续不可达已触发熔断，后续文件将跳过"
                : "存储源 #" + sourceId + " 暂时不可达(503)，已跳过";
            return HashLoadOutcome.skipped(Status.SKIPPED_REMOTE_ERROR, sourceId, warning);
        }
        log.warn("查重读取存储源异常: fileObjectId={}, sourceId={}, errorCode={}",
            target.fileObjectId(), sourceId, code.getCode());
        return HashLoadOutcome.skipped(
            Status.SKIPPED_REMOTE_ERROR, sourceId,
            "存储源 #" + sourceId + " 读取异常(" + code.getCode() + ")，已跳过"
        );
    }

    private HashLoadOutcome handleUnavailableIo(TargetObject target, LoadContext context, IOException ex) {
        Long sourceId = target.storageSourceId();
        degradeOnlineSourceQuietly(sourceId, context);
        boolean tripped = context.recordUnavailableFailure(sourceId);
        log.warn("查重读取流发生 I/O 异常: fileObjectId={}, sourceId={}, circuitTripped={}, errorType={}",
            target.fileObjectId(), sourceId, tripped, ex.getClass().getSimpleName());
        String warning = tripped
            ? "存储源 #" + sourceId + " 连续读取失败已触发熔断，后续文件将跳过"
            : "存储源 #" + sourceId + " 读取流中断，已跳过";
        return HashLoadOutcome.skipped(Status.SKIPPED_REMOTE_ERROR, sourceId, warning);
    }

    private void degradeOnlineSourceQuietly(Long sourceId, LoadContext context) {
        if (sourceId == null) {
            return;
        }
        context.markCachedSourceDegradedIfOnline(sourceId);
        try {
            transactionTemplate.executeWithoutResult(status ->
                storageSourceMapper.update(
                    null,
                    new LambdaUpdateWrapper<StorageSource>()
                        .eq(StorageSource::getId, sourceId)
                        .eq(StorageSource::getHealthStatus, HealthStatus.ONLINE)
                        .set(StorageSource::getHealthStatus, HealthStatus.DEGRADED)
                        .set(StorageSource::getUpdatedAt, nowMicros())
                )
            );
        } catch (RuntimeException degradeEx) {
            log.error("查重异常后自动降级存储源失败: sourceId={}, errorType={}",
                sourceId, degradeEx.getClass().getSimpleName());
        }
    }

    private HashLoadOutcome contentDriftOutcome(TargetObject target, String reason) {
        log.warn("查重检测到物理文件内容漂移，已跳过且不回写哈希: fileObjectId={}, sourceId={}, reason={}",
            target.fileObjectId(), target.storageSourceId(), reason);
        return HashLoadOutcome.skipped(
            Status.SKIPPED_CONTENT_DRIFT, target.storageSourceId(),
            "存储源 #" + target.storageSourceId() + " 上文件校验未通过(" + reason + ")，已跳过"
        );
    }

    private int readUpTo(InputStream in, byte[] target, int maxBytes) throws IOException {
        int offset = 0;
        while (offset < maxBytes) {
            int read = in.read(target, offset, maxBytes - offset);
            if (read == EOF) {
                break;
            }
            offset += read;
        }
        return offset;
    }

    private int resolveStreamBufferSize() {
        int configured = storageProperties.getBufferSizeBytes();
        return configured > 0 ? configured : FileHashSupport.DEFAULT_STREAM_BUFFER_SIZE;
    }

    private void validateInputs(TargetObject target, LoadContext context) {
        if (target == null) {
            throw new IllegalArgumentException("目标物理对象不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("查重任务加载上下文不能为空");
        }
        if (target.fileSize() < ZERO_BYTES) {
            throw new IllegalArgumentException("文件字节大小不能为负数");
        }
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private Instant nowMicros() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * 预检完成后的存储源运行时上下文
     *
     * @param config      已解密运行时配置
     * @param adapter     对应类型的存储适配器
     * @param skipOutcome 若不可读则返回跳过结果，否则为 {@code null}
     */
    private record PreparedSource(StorageConfig config, StorageAdapter adapter, HashLoadOutcome skipOutcome) {

        private static PreparedSource ready(StorageConfig config, StorageAdapter adapter) {
            return new PreparedSource(config, adapter, null);
        }

        private static PreparedSource skip(HashLoadOutcome outcome) {
            return new PreparedSource(null, null, outcome);
        }
    }
}
