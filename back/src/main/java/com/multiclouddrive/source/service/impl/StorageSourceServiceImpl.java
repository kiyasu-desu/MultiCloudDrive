package com.multiclouddrive.source.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.SqlStateUtils;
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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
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
     * 零记录计数常量
     */
    private static final long ZERO_COUNT = 0L;
    /**
     * 合法主键 ID 最小值
     */
    private static final long MIN_VALID_ID = 1L;
    /**
     * 未影响任何数据库行的返回值
     */
    private static final int ZERO_AFFECTED_ROWS = 0;
    /**
     * 合法 TCP 端口最小值
     */
    private static final int MIN_PORT = 1;
    /**
     * 合法 TCP 端口最大值
     */
    private static final int MAX_PORT = 65535;
    /**
     * URI 未显式指定端口时的返回值
     */
    private static final int UNSPECIFIED_PORT = -1;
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
        long initialTotalBytes = sourceType != StorageType.LOCAL
            ? defaultZeroBytes(config.getQuotaBytes())
            : ZERO_BYTES;
        Instant now = Instant.now();
        StorageSource entity = new StorageSource();
        entity.setName(name);
        entity.setSourceType(sourceType);
        entity.setBasePath(config.getBasePath());
        entity.setEncryptedConfig(storageConfigCodec.encryptConfig(config));
        entity.setTotalBytes(initialTotalBytes);
        entity.setUsedBytes(ZERO_BYTES);
        entity.setPriorityWeight(request.priorityWeight() != null ? request.priorityWeight() : DEFAULT_PRIORITY_WEIGHT);
        entity.setHealthStatus(HealthStatus.UNVERIFIED);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        try {
            storageSourceMapper.insert(entity);
        } catch (DataIntegrityViolationException ex) {
            handleNameConflictOrRethrow(ex, "新增", name);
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
        StorageSource existing = requireSourceForUpdate(id);
        assertSourceTypeUnchanged(request.sourceType(), existing.getSourceType());
        String name = normalizeAndValidateName(request.name());
        validateWeightAndQuota(request.priorityWeight(), request.quotaBytes());
        assertNameUnique(name, id);

        StorageConfig previous = decryptConfig(existing);
        StorageConfig updated = buildAndValidateConfig(id, existing.getSourceType(), request, previous);
        SourceUpdateState state = buildUpdateState(existing, name, request.priorityWeight(), previous, updated);
        LambdaUpdateWrapper<StorageSource> wrapper = buildUpdateWrapper(id, state);
        try {
            int affected = storageSourceMapper.update(null, wrapper);
            if (affected == ZERO_AFFECTED_ROWS) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
            }
        } catch (DataIntegrityViolationException ex) {
            handleNameConflictOrRethrow(ex, "更新", name);
        }
        if (state.connectionChanged() && existing.getSourceType() == StorageType.S3) {
            evictS3ClientAfterCommit(id);
        }
        applyUpdateState(existing, state);
        log.info("更新存储源成功: id={}, type={}, connectionChanged={}",
            id, existing.getSourceType(), state.connectionChanged());
        return toMaskedResponse(existing, updated);
    }

    private void assertSourceTypeUnchanged(String rawSourceType, StorageType existingType) {
        boolean hasSourceType = rawSourceType != null && !rawSourceType.isBlank();
        if (hasSourceType && StorageType.fromCode(rawSourceType) != existingType) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持直接修改存储源类型，请新建存储源");
        }
    }

    private SourceUpdateState buildUpdateState(
        StorageSource existing,
        String name,
        Integer priorityWeight,
        StorageConfig previous,
        StorageConfig updated
    ) {
        boolean locationChanged = hasLocationChanged(existing.getSourceType(), existing.getBasePath(), previous, updated);
        if (locationChanged && storageSourceMapper.countFileObjects(existing.getId()) > ZERO_COUNT) {
            throw new BusinessException(
                ErrorCode.CONFLICT,
                "该存储源下仍存在已纳管文件，不支持修改基准路径、存储桶或 WebDAV 挂载路径"
            );
        }
        boolean connectionChanged = hasConnectionChanged(existing.getBasePath(), previous, updated);
        boolean resetHealthStatus = connectionChanged && existing.getHealthStatus() != HealthStatus.DISABLED;
        String encryptedConfig = storageConfigCodec.encryptConfig(updated);
        Long totalBytes = resolveUpdatedTotalBytes(existing, previous, updated, connectionChanged);
        boolean updateTotalBytes = connectionChanged || !Objects.equals(totalBytes, existing.getTotalBytes());
        int weight = priorityWeight != null ? priorityWeight : existing.getPriorityWeight();
        HealthStatus status = resetHealthStatus ? HealthStatus.UNVERIFIED : existing.getHealthStatus();
        Integer latency = connectionChanged ? null : existing.getLastLatencyMs();
        Instant probedAt = connectionChanged ? null : existing.getLastProbedAt();
        return new SourceUpdateState(
            name, updated.getBasePath(), encryptedConfig, totalBytes, updateTotalBytes,
            weight, status, latency, probedAt, Instant.now(),
            locationChanged, connectionChanged, resetHealthStatus
        );
    }

    private LambdaUpdateWrapper<StorageSource> buildUpdateWrapper(Long id, SourceUpdateState state) {
        LambdaUpdateWrapper<StorageSource> wrapper = new LambdaUpdateWrapper<StorageSource>()
            .eq(StorageSource::getId, id)
            .set(StorageSource::getName, state.name())
            .set(StorageSource::getBasePath, state.basePath())
            .set(StorageSource::getEncryptedConfig, state.encryptedConfig())
            .set(StorageSource::getPriorityWeight, state.weight())
            .set(StorageSource::getUpdatedAt, state.now());
        if (state.updateTotalBytes()) {
            wrapper.set(StorageSource::getTotalBytes, state.totalBytes());
        }
        if (state.locationChanged()) {
            wrapper.set(StorageSource::getUsedBytes, ZERO_BYTES);
        }
        if (state.resetHealthStatus()) {
            wrapper.set(StorageSource::getHealthStatus, HealthStatus.UNVERIFIED);
        }
        if (state.connectionChanged()) {
            wrapper.set(StorageSource::getLastLatencyMs, null)
                .set(StorageSource::getLastProbedAt, null);
        }
        return wrapper;
    }

    private void applyUpdateState(StorageSource existing, SourceUpdateState state) {
        existing.setName(state.name());
        existing.setBasePath(state.basePath());
        existing.setEncryptedConfig(state.encryptedConfig());
        existing.setTotalBytes(state.totalBytes());
        if (state.locationChanged()) {
            existing.setUsedBytes(ZERO_BYTES);
        }
        existing.setPriorityWeight(state.weight());
        existing.setHealthStatus(state.status());
        existing.setLastLatencyMs(state.latency());
        existing.setLastProbedAt(state.probedAt());
        existing.setUpdatedAt(state.now());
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
            int affected = storageSourceMapper.update(null, new LambdaUpdateWrapper<StorageSource>()
                .eq(StorageSource::getId, id)
                .set(StorageSource::getHealthStatus, targetStatus)
                .set(StorageSource::getUpdatedAt, now));
            if (affected == ZERO_AFFECTED_ROWS) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
            }
            existing.setHealthStatus(targetStatus);
            existing.setUpdatedAt(now);
            if (!enabled && existing.getSourceType() == StorageType.S3) {
                evictS3ClientAfterCommit(id);
            }
            log.info("切换存储源启停状态: id={}, status={}", id, targetStatus);
        }
        return toMaskedResponse(existing, decryptConfig(existing));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteSource(Long id) {
        StorageSource existing = requireSource(id);
        if (storageSourceMapper.countFileObjects(id) > ZERO_COUNT) {
            throw new BusinessException(ErrorCode.CONFLICT, "该存储源下仍存在已纳管文件，请先清理后再删除");
        }
        try {
            int affected = storageSourceMapper.deleteById(id);
            if (affected == ZERO_AFFECTED_ROWS) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
            }
        } catch (DataIntegrityViolationException ex) {
            if (SqlStateUtils.isForeignKeyViolation(ex)) {
                log.warn("存储源存在并发关联文件，拒绝删除: id={}", id);
                throw new BusinessException(ErrorCode.CONFLICT, "该存储源下仍存在关联文件，无法删除");
            }
            throw ex;
        }
        if (existing.getSourceType() == StorageType.S3) {
            evictS3ClientAfterCommit(id);
        }
        log.info("删除存储源成功: id={}, type={}", id, existing.getSourceType());
    }

    @Override
    public StorageConfig loadDecryptedConfig(Long id) {
        return decryptConfig(requireSource(id));
    }

    @Override
    public StorageConfig resolveValidatedConfig(StorageSourceSaveRequest request, Long existingSourceId) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        validateWeightAndQuota(null, request.quotaBytes());
        if (existingSourceId != null) {
            StorageSource existing = requireSource(existingSourceId);
            assertSourceTypeUnchanged(request.sourceType(), existing.getSourceType());
            StorageConfig previous = decryptConfig(existing);
            return buildAndValidateConfig(null, existing.getSourceType(), request, previous);
        }
        StorageType sourceType = StorageType.fromCode(request.sourceType());
        return buildAndValidateConfig(null, sourceType, request, null);
    }

    private StorageSource requireSource(Long id) {
        if (id == null || id < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
        StorageSource source = storageSourceMapper.selectById(id);
        if (source == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "存储源不存在");
        }
        return source;
    }

    private StorageSource requireSourceForUpdate(Long id) {
        if (id == null || id < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "存储源 ID 非法");
        }
        StorageSource source = storageSourceMapper.selectByIdForUpdate(id);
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
        if (storageSourceMapper.selectCount(query) > ZERO_COUNT) {
            throw new BusinessException(ErrorCode.CONFLICT, "存储源名称已存在");
        }
    }

    private StorageConfig buildAndValidateConfig(
        Long sourceId, StorageType sourceType, StorageSourceSaveRequest req, StorageConfig previous) {
        Long quotaBytes = req.quotaBytes();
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
        Path rawPath = parseLocalPath(rawBasePath);
        if (rawPath.normalize().toString().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "本地存储源基准目录不能归一化为空路径，请填写具体目录路径");
        }
        String normalizedPath = rawPath.toAbsolutePath().normalize().toString();
        assertBasePathLength(normalizedPath);
        return normalizedPath;
    }

    private Path parseLocalPath(String rawBasePath) {
        if (rawBasePath == null || rawBasePath.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "本地存储源基准目录不能为空");
        }
        for (int i = 0; i < rawBasePath.length(); i++) {
            char ch = rawBasePath.charAt(i);
            if (ch == NUL_CHAR || Character.isISOControl(ch)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "本地存储源基准目录包含非法控制字符");
            }
        }
        String trimmed = rawBasePath.trim();
        try {
            return Path.of(trimmed);
        } catch (InvalidPathException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "本地存储源基准目录路径格式非法");
        }
    }

    private StorageConfig buildS3Config(
        Long sourceId, StorageSourceSaveRequest req, StorageConfig previous, Long quotaBytes) {
        String endpoint = validateHttpEndpoint(req.endpoint(), "S3", false);
        if (req.bucket() == null || req.bucket().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "S3 存储桶名称不能为空");
        }
        String accessKey = resolveCredential(req.accessKey(), previous != null ? previous.getAccessKey() : null, "S3 AccessKey 不能为空");
        boolean accessKeyChanged = previous != null && !Objects.equals(accessKey, previous.getAccessKey());
        boolean secretKeyMissing = req.secretKey() == null || req.secretKey().isBlank();
        if (accessKeyChanged && secretKeyMissing) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "更换 S3 AccessKey 时请同时提供对应的 SecretKey");
        }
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
        String endpoint = validateHttpEndpoint(req.endpoint(), "WebDAV", true);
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
        if (previous.getUsername() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "启用 WebDAV 认证用户名时请同时提供对应密码");
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "更换 WebDAV 用户名时请同时提供对应密码");
    }

    private String validateHttpEndpoint(String rawEndpoint, String label, boolean allowPath) {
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
        boolean invalidPort = validateAuthorityAndPort(label, uri);
        if (invalidPort) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点端口必须在 1 到 65535 之间");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点地址不允许包含查询参数或锚点");
        }
        if (!allowPath) {
            String rawPath = uri.getRawPath();
            boolean hasSubPath = rawPath != null && !rawPath.isEmpty() && !ROOT_PATH.equals(rawPath);
            if (hasSubPath) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "S3 端点地址不能包含子路径，对象前缀请配置在 basePath 中");
            }
        }
        return trimmed;
    }

    private static boolean validateAuthorityAndPort(String label, URI uri) {
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        boolean validScheme = HTTP_SCHEME.equals(scheme) || HTTPS_SCHEME.equals(scheme);
        boolean validHost = uri.getHost() != null && !uri.getHost().isBlank();
        if (!validScheme || !validHost) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点地址必须为合法的 HTTP 或 HTTPS URL");
        }
        if (uri.getRawUserInfo() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, label + " 端点地址不允许内嵌认证信息，请通过专用凭据字段配置");
        }
        int port = uri.getPort();
        return port != UNSPECIFIED_PORT && (port < MIN_PORT || port > MAX_PORT);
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

    private boolean hasLocationChanged(
        StorageType sourceType, String prevBasePath, StorageConfig prev, StorageConfig updated) {
        if (!Objects.equals(prevBasePath, updated.getBasePath())) {
            return true;
        }
        if (sourceType == StorageType.S3 && !Objects.equals(prev.getBucket(), updated.getBucket())) {
            return true;
        }
        return sourceType == StorageType.WEBDAV
            && !Objects.equals(
            extractNormalizedEndpointPath(prev.getEndpoint()),
            extractNormalizedEndpointPath(updated.getEndpoint()));
    }

    private String extractNormalizedEndpointPath(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return "";
        }
        String rawPath = URI.create(endpoint.trim()).getPath();
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String[] parts = rawPath.split(ROOT_PATH);
        List<String> segments = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (!part.isEmpty()) {
                segments.add(part);
            }
        }
        return segments.isEmpty() ? "" : String.join(ROOT_PATH, segments);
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

    private Long resolveUpdatedTotalBytes(
        StorageSource existing, StorageConfig prev, StorageConfig updated, boolean connectionChanged) {
        long nextQuotaTotal = defaultZeroBytes(updated.getQuotaBytes());
        if (connectionChanged) {
            return existing.getSourceType() == StorageType.LOCAL ? ZERO_BYTES : nextQuotaTotal;
        }
        if (existing.getSourceType() == StorageType.LOCAL
            || Objects.equals(prev.getQuotaBytes(), updated.getQuotaBytes())) {
            return existing.getTotalBytes();
        }
        if (existing.getSourceType() == StorageType.S3) {
            return nextQuotaTotal;
        }
        long prevFallbackTotal = defaultZeroBytes(prev.getQuotaBytes());
        if (existing.getLastProbedAt() == null || Objects.equals(existing.getTotalBytes(), prevFallbackTotal)) {
            return nextQuotaTotal;
        }
        return existing.getTotalBytes();
    }

    private long defaultZeroBytes(Long value) {
        return value != null ? value : ZERO_BYTES;
    }

    private void handleNameConflictOrRethrow(DataIntegrityViolationException ex, String operation, String name) {
        if (SqlStateUtils.isUniqueViolation(ex)) {
            log.warn("{}存储源名称唯一约束冲突: name={}", operation, name);
            throw new BusinessException(ErrorCode.CONFLICT, "存储源名称已存在");
        }
        throw ex;
    }

    private void evictS3ClientAfterCommit(Long sourceId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    s3StorageAdapter.evictClient(sourceId);
                }
            });
            return;
        }
        s3StorageAdapter.evictClient(sourceId);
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

    /**
     * 存储源更新计算结果快照，用于解耦校验、SQL 构建与内存实体回填
     *
     * @param name              规范化后的存储源名称
     * @param basePath          规范化后的基准路径
     * @param encryptedConfig   加密后的配置密文
     * @param totalBytes        更新后的总容量（字节）
     * @param updateTotalBytes  是否需要向数据库写入 {@code total_bytes}
     * @param weight            更新后的路由优先级权重
     * @param status            更新后的节点健康状态
     * @param latency           更新后的最近探活耗时（毫秒）
     * @param probedAt          更新后的最近探活时间
     * @param now               本次更新时间戳
     * @param locationChanged   是否变更物理定位（目录、桶或 WebDAV 挂载路径）
     * @param connectionChanged 是否变更任一连接参数
     * @param resetHealthStatus 是否需要重置非禁用节点健康状态为 {@code UNVERIFIED}
     */
    private record SourceUpdateState(
        String name,
        String basePath,
        String encryptedConfig,
        Long totalBytes,
        boolean updateTotalBytes,
        int weight,
        HealthStatus status,
        Integer latency,
        Instant probedAt,
        Instant now,
        boolean locationChanged,
        boolean connectionChanged,
        boolean resetHealthStatus
    ) {
    }
}
