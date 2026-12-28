package com.multiclouddrive.vfs.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.SqlStateUtils;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.StorageAdapterFactory;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.model.RouteDecision;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.dto.VfsUploadResponse;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.StorageRouterService;
import com.multiclouddrive.vfs.service.VfsUploadService;
import com.multiclouddrive.vfs.support.FileHashSupport.FileHashResult;
import com.multiclouddrive.vfs.support.HashingUploadInputStream;
import com.multiclouddrive.vfs.support.VfsMimeTypeResolver;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * VFS 智能路由流式上传、短事务入库与失败物理补偿删除服务实现
 *
 * <p>物理流式写入与双哈希计算全程在数据库事务之外执行；元数据入库通过编程式短事务完成，
 * 锁顺序固定为 {@code storage_source FOR UPDATE} -&gt; {@code virtual_node ancestors FOR SHARE}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VfsUploadServiceImpl implements VfsUploadService {

    /**
     * 物理文件对象初始引用计数
     */
    private static final int DEFAULT_REF_COUNT = 1;

    /**
     * 零字节容量常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 逻辑目录祖先链最大追溯深度上限
     */
    private static final int MAX_ANCESTOR_DEPTH = 1024;

    /**
     * 单行数据库更新预期影响行数
     */
    private static final int EXPECTED_SINGLE_ROW = 1;

    /**
     * 上传物理对象键固定根前缀
     */
    private static final String OBJECT_KEY_PREFIX = "uploads/";

    /**
     * 路径分隔符正斜杠
     */
    private static final String SLASH = "/";

    /**
     * 扩展名分隔符点号
     */
    private static final String EXTENSION_SEPARATOR = ".";

    /**
     * UUID 连字符
     */
    private static final String HYPHEN = "-";

    /**
     * 空字符串常量
     */
    private static final String EMPTY_STRING = "";

    /**
     * 物理对象键日期分片格式（UTC 时区，线程安全不可变实例）
     */
    private static final DateTimeFormatter OBJECT_KEY_DATE_FORMATTER =
        DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneOffset.UTC);

    /**
     * 智能写入路由服务
     */
    private final StorageRouterService storageRouterService;

    /**
     * 存储源数据访问 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    /**
     * 物理文件对象 Mapper
     */
    private final FileObjectMapper fileObjectMapper;

    /**
     * 虚拟目录树节点 Mapper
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
     * 编程式短事务模板
     */
    private final TransactionTemplate transactionTemplate;

    /**
     * {@inheritDoc}
     */
    @Override
    public VfsUploadResponse uploadFile(Long parentId, MultipartFile file, Long storageSourceId) {
        if (file == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "上传文件分片不能为空");
        }
        long effectiveParentId = parentId != null ? parentId : VfsPathSupport.ROOT_PARENT_ID;
        VfsPathSupport.validateParentId(effectiveParentId);
        String fileName = VfsPathSupport.normalizeAndValidateName(file.getOriginalFilename());
        long declaredSize = file.getSize();
        if (declaredSize < ZERO_BYTES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "上传文件大小不能为负数");
        }

        String preflightParentPath = preflightParentDirectory(effectiveParentId);
        VfsPathSupport.joinLogicalPath(preflightParentPath, fileName);
        if (virtualNodeMapper.selectActiveByParentIdAndName(effectiveParentId, fileName) != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前目录下已存在同名节点: " + fileName);
        }

        RouteDecision decision = storageRouterService.selectTargetSource(declaredSize, storageSourceId);
        StorageSource targetSource = decision.storageSource();
        UploadSourceSnapshot snapshot = new UploadSourceSnapshot(
            targetSource.getId(),
            targetSource.getSourceType(),
            targetSource.getBasePath(),
            targetSource.getEncryptedConfig()
        );
        StorageConfig uploadConfig = storageConfigCodec.decryptConfig(
            snapshot.sourceId(),
            snapshot.sourceType(),
            snapshot.basePath(),
            snapshot.encryptedConfig()
        );
        StorageAdapter adapter = storageAdapterFactory.getAdapter(snapshot.sourceType());
        Instant uploadStartTime = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String objectKey = generateObjectKey(uploadStartTime, fileName);
        String mimeType = VfsMimeTypeResolver.resolve(fileName, file.getContentType());

        FileHashResult hashResult = streamUploadWithHashing(file, adapter, uploadConfig, objectKey, declaredSize);

        try {
            if (hashResult.bytesRead() != declaredSize) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "实际读取的文件字节数与声明大小不一致，请重试");
            }
            VfsUploadResponse response = transactionTemplate.execute(status -> persistUploadMetadata(
                effectiveParentId,
                fileName,
                mimeType,
                objectKey,
                hashResult,
                snapshot,
                decision
            ));
            if (response == null) {
                throw new IllegalStateException("上传元数据事务未返回结果");
            }
            return response;
        } catch (RuntimeException | Error primaryEx) {
            compensateDelete(adapter, uploadConfig, objectKey, snapshot.sourceId(), primaryEx);
            throw primaryEx;
        }
    }

    private FileHashResult streamUploadWithHashing(
        MultipartFile file,
        StorageAdapter adapter,
        StorageConfig uploadConfig,
        String objectKey,
        long declaredSize
    ) {
        try (InputStream rawStream = file.getInputStream();
             HashingUploadInputStream hashingStream = new HashingUploadInputStream(rawStream)) {
            adapter.upload(uploadConfig, objectKey, hashingStream, declaredSize);
            return hashingStream.finish();
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "读取上传文件流失败，请重试");
        }
    }

    private VfsUploadResponse persistUploadMetadata(
        long effectiveParentId,
        String fileName,
        String mimeType,
        String objectKey,
        FileHashResult hashResult,
        UploadSourceSnapshot snapshot,
        RouteDecision decision
    ) {
        long actualSize = hashResult.bytesRead();
        // 严格保持锁顺序：storage_source FOR UPDATE -> virtual_node ancestors FOR SHARE
        StorageSource lockedSource = storageSourceMapper.selectByIdForUpdate(snapshot.sourceId());
        verifyLockedSource(lockedSource, snapshot, actualSize);

        String lockedParentPath = resolveAndLockParentPath(effectiveParentId);
        String logicalPath = VfsPathSupport.joinLogicalPath(lockedParentPath, fileName);
        if (virtualNodeMapper.selectActiveByParentIdAndName(effectiveParentId, fileName) != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前目录下已存在同名节点: " + fileName);
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        FileObject fileObject = new FileObject();
        fileObject.setStorageSourceId(lockedSource.getId());
        fileObject.setObjectKey(objectKey);
        fileObject.setFileSize(actualSize);
        fileObject.setQuickHash(hashResult.quickHash());
        fileObject.setSha256(hashResult.sha256());
        fileObject.setMimeType(mimeType);
        fileObject.setRefCount(DEFAULT_REF_COUNT);
        fileObject.setCreatedAt(now);
        fileObject.setUpdatedAt(now);
        fileObjectMapper.insert(fileObject);

        VirtualNode node = new VirtualNode();
        node.setParentId(effectiveParentId);
        node.setNodeType(VirtualNodeType.FILE);
        node.setName(fileName);
        node.setLogicalPath(logicalPath);
        node.setFileObjectId(fileObject.getId());
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        try {
            virtualNodeMapper.insert(node);
        } catch (DataIntegrityViolationException ex) {
            if (SqlStateUtils.isUniqueViolation(ex)) {
                throw new BusinessException(ErrorCode.CONFLICT, "当前目录下已存在同名节点: " + fileName);
            }
            throw ex;
        }

        if (actualSize > ZERO_BYTES) {
            int updatedRows = storageSourceMapper.incrementUsedBytes(lockedSource.getId(), actualSize, now);
            if (updatedRows != EXPECTED_SINGLE_ROW) {
                throw new IllegalStateException("累加存储源已用容量失败: sourceId=" + lockedSource.getId());
            }
        }

        VfsNodeResponse nodeResponse = new VfsNodeResponse(
            node.getId(),
            node.getParentId(),
            node.getNodeType(),
            node.getName(),
            node.getLogicalPath(),
            actualSize,
            mimeType,
            lockedSource.getId(),
            lockedSource.getName(),
            lockedSource.getSourceType(),
            lockedSource.getHealthStatus(),
            node.getCreatedAt(),
            node.getUpdatedAt()
        );
        log.info("文件流式上传并入库成功: nodeId={}, sourceId={}, sourceType={}, size={}, autoRouted={}, routeScore={}",
            node.getId(), lockedSource.getId(), lockedSource.getSourceType(),
            actualSize, decision.autoSelected(), decision.routeScore());
        return new VfsUploadResponse(nodeResponse, decision.routeScore(), decision.autoSelected());
    }

    private void verifyLockedSource(StorageSource current, UploadSourceSnapshot snapshot, long actualSize) {
        if (current == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "上传期间目标存储源已被删除");
        }
        boolean snapshotChanged = current.getSourceType() != snapshot.sourceType()
            || !Objects.equals(current.getBasePath(), snapshot.basePath())
            || !Objects.equals(current.getEncryptedConfig(), snapshot.encryptedConfig());
        if (snapshotChanged) {
            throw new BusinessException(ErrorCode.CONFLICT, "上传期间目标存储源配置已变更，请重新上传");
        }
        HealthStatus status = current.getHealthStatus();
        if (status == HealthStatus.OFFLINE) {
            throw new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "上传期间目标存储源已离线，请重试");
        }
        if (status != HealthStatus.ONLINE && status != HealthStatus.DEGRADED) {
            throw new BusinessException(ErrorCode.CONFLICT, "上传期间目标存储源状态已不可写，请重新选择");
        }
        long totalBytes = sanitizeNonNegativeLong(current.getTotalBytes());
        if (totalBytes > ZERO_BYTES) {
            long usedBytes = sanitizeNonNegativeLong(current.getUsedBytes());
            long remainingBytes = Math.max(ZERO_BYTES, totalBytes - usedBytes);
            if (remainingBytes < actualSize) {
                throw new BusinessException(ErrorCode.CONFLICT, "目标存储源剩余可用容量已不足，请重试");
            }
        }
    }

    private String preflightParentDirectory(long parentId) {
        if (parentId == VfsPathSupport.ROOT_PARENT_ID) {
            return VfsPathSupport.ROOT_PATH;
        }
        List<VirtualNode> ancestors = virtualNodeMapper.selectActiveAncestors(parentId);
        if (ancestors == null || ancestors.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目标父目录不存在或已失效");
        }
        VirtualNode currentDir = ancestors.getLast();
        if (currentDir == null
            || !Objects.equals(currentDir.getId(), parentId)
            || currentDir.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目标父目录不存在或已失效");
        }
        if (currentDir.getNodeType() != VirtualNodeType.DIR) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标父节点不是目录，无法上传文件");
        }
        if (!isValidDirectoryAncestorChain(ancestors, parentId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目标父目录或其上级目录已失效");
        }
        return currentDir.getLogicalPath();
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
            throw new BusinessException(ErrorCode.NOT_FOUND, "上传期间目标父目录已被删除或失效");
        }
        Map<Long, VirtualNode> lockedById = HashMap.newHashMap(lockedNodes.size());
        for (VirtualNode node : lockedNodes) {
            if (node != null && node.getId() != null) {
                lockedById.put(node.getId(), node);
            }
        }
        VirtualNode parent = lockedById.get(parentId);
        if (parent == null || parent.getStatus() != VirtualNodeStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "上传期间目标父目录已被删除或失效");
        }
        if (parent.getNodeType() != VirtualNodeType.DIR) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标父节点不是目录，无法上传文件");
        }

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
                throw new BusinessException(ErrorCode.NOT_FOUND, "上传期间目标父目录或其上级目录已失效");
            }
            Long nextParentId = cursor.getParentId();
            if (nextParentId == null || nextParentId < VfsPathSupport.ROOT_PARENT_ID) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "上传期间目标父目录或其上级目录已失效");
            }
            if (nextParentId == VfsPathSupport.ROOT_PARENT_ID) {
                return parent.getLogicalPath();
            }
            cursor = lockedById.get(nextParentId);
            steps++;
        }
    }

    private void compensateDelete(
        StorageAdapter adapter,
        StorageConfig uploadConfig,
        String objectKey,
        Long sourceId,
        Throwable primaryEx
    ) {
        try {
            adapter.delete(uploadConfig, objectKey);
            log.warn("上传元数据入库失败，已执行物理对象补偿删除: sourceId={}, primaryError={}",
                sourceId, primaryEx.getClass().getSimpleName());
        } catch (RuntimeException | Error compensationEx) {
            primaryEx.addSuppressed(compensationEx);
            log.error("上传失败后物理对象补偿删除失败（可能存在孤儿文件）: sourceId={}, primaryError={}, compensationError={}",
                sourceId, primaryEx.getClass().getSimpleName(), compensationEx.getClass().getSimpleName());
        }
    }

    private String generateObjectKey(Instant timestamp, String fileName) {
        String dateSegment = OBJECT_KEY_DATE_FORMATTER.format(timestamp);
        String randomId = UUID.randomUUID().toString().replace(HYPHEN, EMPTY_STRING);
        String safeExt = VfsMimeTypeResolver.extractSafeAsciiExtension(fileName);
        String suffix = safeExt.isEmpty() ? EMPTY_STRING : EXTENSION_SEPARATOR + safeExt;
        return OBJECT_KEY_PREFIX + dateSegment + SLASH + randomId + suffix;
    }

    private long sanitizeNonNegativeLong(Long value) {
        if (value == null || value < ZERO_BYTES) {
            return ZERO_BYTES;
        }
        return value;
    }

    /**
     * 上传启动时刻的目标存储源配置快照，用于短事务一致性核对与失败补偿删除
     *
     * @param sourceId        存储源主键 ID
     * @param sourceType      存储源类型
     * @param basePath        存储源基准挂载路径
     * @param encryptedConfig 存储源密文配置（仅用于快照比对，严禁打印日志）
     */
    private record UploadSourceSnapshot(
        Long sourceId,
        StorageType sourceType,
        String basePath,
        String encryptedConfig
    ) {
    }
}
