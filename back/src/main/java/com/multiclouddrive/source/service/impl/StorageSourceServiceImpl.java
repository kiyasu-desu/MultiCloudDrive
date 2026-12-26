package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.source.dto.StorageSourceResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.source.service.StorageSourceService;
import com.multiclouddrive.storage.StorageConfigCodec;
import com.multiclouddrive.storage.adapter.S3StorageAdapter;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.storage.support.StoragePathUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 异构存储源配置管理服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageSourceServiceImpl implements StorageSourceService {

    /**
     * 默认智能写入路由优先级权重
     */
    private static final int DEFAULT_PRIORITY_WEIGHT = 50;
    /**
     * 最小优先级权重
     */
    private static final int MIN_PRIORITY_WEIGHT = 1;
    /**
     * 最大优先级权重
     */
    private static final int MAX_PRIORITY_WEIGHT = 100;
    /**
     * 存储源名称最大字符长度
     */
    private static final int MAX_NAME_LENGTH = 64;
    /**
     * 基准路径最大字符长度
     */
    private static final int MAX_BASE_PATH_LENGTH = 512;
    /**
     * 零字节容量常量
     */
    private static final long ZERO_BYTES = 0L;
    /**
     * NUL 空字符
     */
    private static final char NUL_CHAR = '\0';
    /**
     * 逻辑根目录路径标识
     */
    private static final String ROOT_PATH = "/";
    /**
     * HTTP 协议标识
     */
    private static final String HTTP_SCHEME = "http";
    /**
     * HTTPS 协议标识
     */
    private static final String HTTPS_SCHEME = "https";

    /**
     * 存储源表 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;
    /**
     * 配置 JSON 编解码与 AES-256-GCM 加密器
     */
    private final StorageConfigCodec storageConfigCodec;
    /**
     * S3 存储适配器
     */
    private final S3StorageAdapter s3StorageAdapter;

    @Override
    public List<StorageSourceResponse> listSources() {
        return storageSourceMapper.selectList(
            new LambdaQueryWrapper<StorageSource>()
                .orderByDesc(StorageSource::getPriorityWeight)
                .orderByAsc(StorageSource::getId)
        ).stream().map(s -> toMaskedResponse(s, decryptConfig(s))).toList();
    }

    @Override
    public StorageSourceResponse getSource(Long id) {
        StorageSource source = requireSource(id);
        return toMaskedResponse(source, decryptConfig(source));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StorageSourceResponse createSource(StorageSourceSaveRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        String name = normalizeAndValidateName(request.name());
        StorageType sourceType = StorageType.fromCode(request.sourceType());
        validateWeightAndQuota(request.priorityWeight(), request.quotaBytes());
        assertNameUnique(name, null);

        StorageConfig config = buildAndValidateConfig(null, sourceType, request, null);
        Instant now = Instant.now();
        StorageSource entity = new StorageSource();
        entity.setName(name);
        entity.setSourceType(sourceType);
        entity.setBasePath(config.getBasePath());
        entity.setEncryptedConfig(storageConfigCodec.encryptConfig(config));
        entity.setTotalBytes(config.getQuotaBytes() != null ? config.getQuotaBytes() : ZERO_BYTES);
        entity.setUsedBytes(ZERO_BYTES);
        entity.setPriorityWeight(request.priorityWeight() != null ? request.priorityWeight() : DEFAULT_PRIORITY_WEIGHT);
        entity.setHealthStatus(HealthStatus.UNVERIFIED);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        try {
            storageSourceMapper.insert(entity);
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.CONFLICT, "存储源名称已存在或数据冲突");
        }
        log.info("新增存储源成功: id={}, type={}", entity.getId(), entity.getSourceType());
        return toMaskedResponse(entity, config);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StorageSourceResponse updateSource(Long id, StorageSourceSaveRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        StorageSource existing = requireSource(id);
        if (request.sourceType() != null && !request.sourceType().isBlank()
            && StorageType.fromCode(request.sourceType()) != existing.getSourceType()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持直接修改存储源类型，请新建存储源");
        }
        String name = normalizeAndValidateName(request.name());
        validateWeightAndQuota(request.priorityWeight(), request.quotaBytes());
        assertNameUnique(name, id);

        StorageConfig previous = decryptConfig(existing);
        StorageConfig updated = buildAndValidateConfig(id, existing.getSourceType(), request, previous);
        boolean connectionChanged = hasConnectionChanged(existing.getBasePath(), previous, updated);
        boolean resetHealth = connectionChanged && existing.getHealthStatus() != HealthStatus.DISABLED;
        String encryptedConfig = storageConfigCodec.encryptConfig(updated);
        Long totalBytes = resolveUpdatedTotalBytes(existing, previous, updated);
        int weight = request.priorityWeight() != null ? request.priorityWeight() : existing.getPriorityWeight();
        HealthStatus status = resetHealth ? HealthStatus.UNVERIFIED : existing.getHealthStatus();
        Integer latency = resetHealth ? null : existing.getLastLatencyMs();
        Instant probedAt = resetHealth ? null : existing.getLastProbedAt();
        Instant now = Instant.now();

        try {
            storageSourceMapper.update(null, new LambdaUpdateWrapper<StorageSource>()
                .eq(StorageSource::getId, id)
                .set(StorageSource::getName, name)
                .set(StorageSource::getBasePath, updated.getBasePath())
                .set(StorageSource::getEncryptedConfig, encryptedConfig)
                .set(StorageSource::getTotalBytes, totalBytes)
                .set(StorageSource::getPriorityWeight, weight)
                .set(StorageSource::getHealthStatus, status)
                .set(StorageSource::getLastLatencyMs, latency)
                .set(StorageSource::getLastProbedAt, probedAt)
                .set(StorageSource::getUpdatedAt, now));
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.CONFLICT, "存储源名称已存在或数据冲突");
        }
        if (connectionChanged && existing.getSourceType() == StorageType.S3) {
            s3StorageAdapter.evictClient(id);
        }
        existing.setName(name);
        existing.setBasePath(updated.getBasePath());
        existing.setEncryptedConfig(encryptedConfig);
        existing.setTotalBytes(totalBytes);
        existing.setPriorityWeight(weight);
        existing.setHealthStatus(status);
        existing.setLastLatencyMs(latency);
        existing.setLastProbedAt(probedAt);
        existing.setUpdatedAt(now);
        log.info("更新存储源成功: id={}, type={}, connectionChanged={}", id, existing.getSourceType(), connectionChanged);
        return toMaskedResponse(existing, updated);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StorageSourceResponse updateEnabledStatus(Long id, boolean enabled) {
        StorageSource existing = requireSource(id);
        HealthStatus targetStatus = !enabled
            ? HealthStatus.DISABLED
            : (existing.getHealthStatus() == HealthStatus.DISABLED ? HealthStatus.UNVERIFIED : existing.getHealthStatus());
        if (targetStatus != existing.getHealthStatus()) {
            Instant now = Instant.now();
            storageSourceMapper.update(null, new LambdaUpdateWrapper<StorageSource>()
                .eq(StorageSource::getId, id)
                .set(StorageSource::getHealthStatus, targetStatus)
                .set(StorageSource::getUpdatedAt, now));
            existing.setHealthStatus(targetStatus);
            existing.setUpdatedAt(now);
            if (!enabled && existing.getSourceType() == StorageType.S3) {
                s3StorageAdapter.evictClient(id);
            }
            log.info("切换存储源启停状态: id={}, status={}", id, targetStatus);
        }
        return toMaskedResponse(existing, decryptConfig(existing));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteSource(Long id) {
        StorageSource existing = requireSource(id);
        if (storageSourceMapper.countFileObjects(id) > ZERO_BYTES) {
            throw new BusinessException(ErrorCode.CONFLICT, "该存储源下仍存在已纳管文件，请先清理后再删除");
        }
        try {
            storageSourceMapper.deleteById(id);
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.CONFLICT, "该存储源下仍存在关联文件，无法删除");
        }
        if (existing.getSourceType() == StorageType.S3) {
            s3StorageAdapter.evictClient(id);
        }
        log.info("删除存储源成功: id={}, type={}", id, existing.getSourceType());
    }

    @Override
    public StorageConfig loadDecryptedConfig(Long id) {
        return decryptConfig(requireSource(id));
    }

    private StorageSource requireSource(Long id) {
        if (id == null || id <= ZERO_BYTES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
        StorageSource source = storageSourceMapper.selectById(id);
        if (source == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
        }
        return source;
    }

    private StorageConfig decryptConfig(StorageSource source) {
        return storageConfigCodec.decryptConfig(
            source.getId(), source.getSourceType(), source.getBasePath(), source.getEncryptedConfig());
    }

    private String normalizeAndValidateName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源名称不能为空");
        }
        String trimmed = rawName.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源名称长度不能超过 64 个字符");
        }
        return trimmed;
    }

    private void validateWeightAndQuota(Integer priorityWeight, Long quotaBytes) {
        if (priorityWeight != null) {
            boolean outOfRange = priorityWeight < MIN_PRIORITY_WEIGHT || priorityWeight > MAX_PRIORITY_WEIGHT;
            if (outOfRange) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "优先级权重必须在 1 到 100 之间");
            }
        }
        if (quotaBytes != null && quotaBytes < ZERO_BYTES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "逻辑配额不能小于 0");
        }
    }

    private void assertNameUnique(String name, Long excludeId) {
        LambdaQueryWrapper<StorageSource> query = new LambdaQueryWrapper<StorageSource>()
            .eq(StorageSource::getName, name);
        if (excludeId != null) {
            query.ne(StorageSource::getId, excludeId);
        }
        if (storageSourceMapper.selectCount(query) > ZERO_BYTES) {
            throw new BusinessException(ErrorCode.CONFLICT, "存储源名称已存在");
        }
    }

    private StorageConfig buildAndValidateConfig(
        Long sourceId, StorageType sourceType, StorageSourceSaveRequest req, StorageConfig previous) {
        Long quotaBytes = req.quotaBytes() != null ? req.quotaBytes() : (previous != null ? previous.getQuotaBytes() : null);
        return switch (sourceType) {
            case LOCAL -> buildLocalConfig(sourceId, req.basePath(), quotaBytes);
            case S3 -> buildS3Config(sourceId, req, previous, quotaBytes);
            case WEBDAV -> buildWebDavConfig(sourceId, req, previous, quotaBytes);
        };
    }

    private StorageConfig buildLocalConfig(Long sourceId, String rawBasePath, Long quotaBytes) {
        String normalizedPath = normalizeAndValidateLocalPath(rawBasePath);
        return StorageConfig.builder()
            .sourceId(sourceId).sourceType(StorageType.LOCAL)
            .basePath(normalizedPath).quotaBytes(quotaBytes).build();
    }

    private String normalizeAndValidateLocalPath(String rawBasePath) {
        if (rawBasePath == null || rawBasePath.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "本地存储源基准目录不能为空");
        }
        String trimmed = rawBasePath.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch == NUL_CHAR || Character.isISOControl(ch)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "本地存储源基准目录包含非法控制字符");
            }
        }
        String normalizedPath;
        try {
            normalizedPath = Path.of(trimmed).normalize().toString();
        } catch (InvalidPathException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "本地存储源基准目录路径格式非法");
        }
        assertBasePathLength(normalizedPath);
        return normalizedPath;
    }

    private StorageConfig buildS3Config(
        Long sourceId, StorageSourceSaveRequest req, StorageConfig previous, Long quotaBytes) {
        String endpoint = validateHttpEndpoint(req.endpoint(), "S3");
        if (req.bucket() == null || req.bucket().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "S3 存储桶名称不能为空");
        }
        String accessKey = resolveCredential(req.accessKey(), previous != null ? previous.getAccessKey() : null, "S3 AccessKey 不能为空");
        String secretKey = resolveCredential(req.secretKey(), previous != null ? previous.getSecretKey() : null, "S3 SecretKey 不能为空");
        Boolean pathStyle = req.pathStyleAccess() != null
            ? req.pathStyleAccess()
            : (previous != null && previous.getPathStyleAccess() != null ? previous.getPathStyleAccess() : Boolean.TRUE);
        return StorageConfig.builder()
            .sourceId(sourceId).sourceType(StorageType.S3)
            .basePath(normalizeRemoteBasePath(req.basePath())).quotaBytes(quotaBytes)
            .endpoint(endpoint).region(trimToNull(req.region())).bucket(req.bucket().trim())
            .accessKey(accessKey).secretKey(secretKey).pathStyleAccess(pathStyle).build();
    }

    private StorageConfig buildWebDavConfig(
        Long sourceId, StorageSourceSaveRequest req, StorageConfig previous, Long quotaBytes) {
        String endpoint = validateHttpEndpoint(req.endpoint(), "WebDAV");
        String username = trimToNull(req.username());
        String password = resolveWebDavPassword(username, req.password(), previous);
        return StorageConfig.builder()
            .sourceId(sourceId).sourceType(StorageType.WEBDAV)
            .basePath(normalizeRemoteBasePath(req.basePath())).quotaBytes(quotaBytes)
            .endpoint(endpoint).username(username).password(password).build();
    }

    private String resolveWebDavPassword(String username, String incomingPassword, StorageConfig previous) {
        if (username == null) {
            return null;
        }
        if (incomingPassword != null && !incomingPassword.isEmpty()) {
            return incomingPassword;
        }
        if (previous == null) {
            return "";
        }
        if (Objects.equals(username, previous.getUsername())) {
            return previous.getPassword();
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "更换 WebDAV 用户名时请同时提供对应密码");
    }

    private String validateHttpEndpoint(String rawEndpoint, String label) {
        if (rawEndpoint == null || rawEndpoint.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点地址不能为空");
        }
        String trimmed = rawEndpoint.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点地址格式非法");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        boolean validScheme = HTTP_SCHEME.equals(scheme) || HTTPS_SCHEME.equals(scheme);
        boolean validHost = uri.getHost() != null && !uri.getHost().isBlank();
        if (!validScheme || !validHost) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点地址必须为合法的 HTTP 或 HTTPS URL");
        }
        if (uri.getRawUserInfo() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点地址不允许内嵌认证信息，请通过专用凭据字段配置");
        }
        return trimmed;
    }

    private String normalizeRemoteBasePath(String rawBasePath) {
        String normalized = StoragePathUtils.normalizePrefix(rawBasePath);
        String result = normalized.isEmpty() ? ROOT_PATH : ROOT_PATH + normalized;
        assertBasePathLength(result);
        return result;
    }

    private void assertBasePathLength(String path) {
        if (path.length() > MAX_BASE_PATH_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "基准路径长度不能超过 512 个字符");
        }
    }

    private String resolveCredential(String incoming, String existing, String errorMessage) {
        if (incoming != null && !incoming.isBlank()) {
            return incoming;
        }
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, errorMessage);
    }

    private String trimToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private boolean hasConnectionChanged(String prevBasePath, StorageConfig prev, StorageConfig updated) {
        return !Objects.equals(prevBasePath, updated.getBasePath())
            || !Objects.equals(prev.getEndpoint(), updated.getEndpoint())
            || !Objects.equals(prev.getRegion(), updated.getRegion())
            || !Objects.equals(prev.getBucket(), updated.getBucket())
            || !Objects.equals(prev.getAccessKey(), updated.getAccessKey())
            || !Objects.equals(prev.getSecretKey(), updated.getSecretKey())
            || !Objects.equals(prev.getPathStyleAccess(), updated.getPathStyleAccess())
            || !Objects.equals(prev.getUsername(), updated.getUsername())
            || !Objects.equals(prev.getPassword(), updated.getPassword());
    }

    private Long resolveUpdatedTotalBytes(StorageSource existing, StorageConfig prev, StorageConfig updated) {
        if (existing.getSourceType() == StorageType.LOCAL || Objects.equals(prev.getQuotaBytes(), updated.getQuotaBytes())) {
            return existing.getTotalBytes();
        }
        return updated.getQuotaBytes() != null ? updated.getQuotaBytes() : ZERO_BYTES;
    }

    private StorageSourceResponse toMaskedResponse(StorageSource source, StorageConfig decrypted) {
        StorageConfig masked = storageConfigCodec.maskSensitiveFields(decrypted);
        return new StorageSourceResponse(
            source.getId(), source.getName(), source.getSourceType(), source.getBasePath(),
            source.getTotalBytes(), source.getUsedBytes(), decrypted.getQuotaBytes(),
            source.getPriorityWeight(), source.getHealthStatus(), source.getLastLatencyMs(),
            source.getLastProbedAt(), source.getCreatedAt(), source.getUpdatedAt(),
            masked.getEndpoint(), masked.getRegion(), masked.getBucket(), masked.getAccessKey(),
            masked.getPathStyleAccess(), masked.getUsername(),
            decrypted.getSecretKey() != null && !decrypted.getSecretKey().isEmpty(),
            decrypted.getPassword() != null && !decrypted.getPassword().isEmpty()
        );
    }
}
