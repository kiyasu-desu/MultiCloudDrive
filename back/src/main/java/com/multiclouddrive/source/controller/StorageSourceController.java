package com.multiclouddrive.source.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.source.dto.StorageProbeResponse;
import com.multiclouddrive.source.dto.StorageScanRequest;
import com.multiclouddrive.source.dto.StorageScanResponse;
import com.multiclouddrive.source.dto.StorageSourceResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.service.StorageHealthService;
import com.multiclouddrive.source.service.StorageScanService;
import com.multiclouddrive.source.service.StorageSourceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 异构存储源配置管理 REST 控制器
 */
@RestController
@RequestMapping("/api/v1/sources")
@RequiredArgsConstructor
public class StorageSourceController {

    /**
     * 存储源业务管理服务
     */
    private final StorageSourceService storageSourceService;

    /**
     * 存储源健康探活服务
     */
    private final StorageHealthService storageHealthService;

    /**
     * 存量物理文件扫描纳管服务
     */
    private final StorageScanService storageScanService;

    /**
     * 查询全部异构存储源脱敏列表
     *
     * @return 脱敏后的存储源列表
     */
    @GetMapping
    public ApiResponse<List<StorageSourceResponse>> listSources() {
        return ApiResponse.ok(storageSourceService.listSources());
    }

    /**
     * 查询指定存储源脱敏详情
     *
     * @param id 存储源 ID
     * @return 脱敏后的存储源详情
     */
    @GetMapping("/{id}")
    public ApiResponse<StorageSourceResponse> getSource(@PathVariable Long id) {
        return ApiResponse.ok(storageSourceService.getSource(id));
    }

    /**
     * 新增异构存储源
     *
     * @param request 存储源新增参数
     * @return 创建成功后的脱敏存储源详情
     */
    @PostMapping
    public ApiResponse<StorageSourceResponse> createSource(@Valid @RequestBody StorageSourceSaveRequest request) {
        return ApiResponse.ok(storageSourceService.createSource(request));
    }

    /**
     * 更新指定存储源配置
     *
     * @param id      存储源 ID
     * @param request 存储源更新参数
     * @return 更新后的脱敏存储源详情
     */
    @PutMapping("/{id}")
    public ApiResponse<StorageSourceResponse> updateSource(
        @PathVariable Long id,
        @Valid @RequestBody StorageSourceSaveRequest request
    ) {
        return ApiResponse.ok(storageSourceService.updateSource(id, request));
    }

    /**
     * 切换存储源启用/停用状态
     *
     * @param id      存储源 ID
     * @param request 启停状态请求体
     * @return 更新后的脱敏存储源详情
     */
    @PatchMapping("/{id}/status")
    public ApiResponse<StorageSourceResponse> updateStatus(
        @PathVariable Long id,
        @Valid @RequestBody StatusUpdateRequest request
    ) {
        return ApiResponse.ok(storageSourceService.updateEnabledStatus(id, request.enabled()));
    }

    /**
     * 安全删除指定存储源
     *
     * @param id 存储源 ID
     * @return 空成功响应
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteSource(@PathVariable Long id) {
        storageSourceService.deleteSource(id);
        return ApiResponse.ok();
    }

    /**
     * 保存前预检存储源连通性与容量
     *
     * @param request 待预检的连接参数请求体
     * @return 预检结果
     */
    @PostMapping("/test-connection")
    public ApiResponse<StorageProbeResponse> testConnection(
        @Valid @RequestBody ConnectionTestRequest request
    ) {
        return ApiResponse.ok(storageHealthService.testConnection(request.toSaveRequest(), request.sourceId()));
    }

    /**
     * 对已保存存储源执行一次健康探活并更新状态与采样日志
     *
     * @param id 存储源 ID
     * @return 探活结果与最新聚合健康状态
     */
    @PostMapping("/{id}/test")
    public ApiResponse<StorageProbeResponse> probeSource(@PathVariable Long id) {
        return ApiResponse.ok(storageHealthService.probeSource(id));
    }

    /**
     * 触发指定存储源存量物理文件幂等扫描纳管（请求体可选）
     *
     * @param id      存储源 ID
     * @param request 可选扫描参数（为空时默认扫描根目录并采用自动重命名策略）
     * @return 扫描结果汇总报告
     */
    @PostMapping("/{id}/scan")
    public ApiResponse<StorageScanResponse> scanSource(
        @PathVariable Long id,
        @Valid @RequestBody(required = false) StorageScanRequest request
    ) {
        return ApiResponse.ok(storageScanService.scanSource(id, request));
    }

    /**
     * 存储源启停状态更新请求体
     *
     * @param enabled {@code true} 表示启用，{@code false} 表示人工停用
     */
    public record StatusUpdateRequest(
        @NotNull(message = "启用状态不能为空")
        Boolean enabled
    ) {
    }

    /**
     * 存储源保存前连通性预检请求体
     *
     * @param sourceId        编辑态已有存储源 ID，新建预检时可为 {@code null}
     * @param sourceType      存储源类型编码
     * @param basePath        基准挂载目录或对象前缀
     * @param quotaBytes      可选逻辑配额上限（字节）
     * @param endpoint        远端服务端点 URL
     * @param region          对象存储区域标识
     * @param bucket          对象存储桶名称
     * @param accessKey       对象存储访问键
     * @param secretKey       对象存储访问密钥
     * @param pathStyleAccess 是否启用 Path-Style 访问模式
     * @param username        WebDAV 认证用户名
     * @param password        WebDAV 认证密码
     */
    public record ConnectionTestRequest(
        @Min(value = MIN_SOURCE_ID, message = "存储源 ID 必须大于或等于 1")
        Long sourceId,
        String sourceType,
        @Size(max = MAX_BASE_PATH_LENGTH, message = "基准路径长度不能超过 512 个字符")
        String basePath,
        @Min(value = MIN_QUOTA_BYTES, message = "逻辑配额不能小于 0")
        Long quotaBytes,
        String endpoint,
        String region,
        String bucket,
        String accessKey,
        String secretKey,
        Boolean pathStyleAccess,
        String username,
        String password
    ) {

        /**
         * 合法存储源 ID 最小值
         */
        private static final long MIN_SOURCE_ID = 1L;

        /**
         * 基准路径最大字符长度
         */
        private static final int MAX_BASE_PATH_LENGTH = 512;

        /**
         * 逻辑配额最小值（字节）
         */
        private static final long MIN_QUOTA_BYTES = 0L;

        /**
         * 敏感字段脱敏占位符
         */
        private static final String MASKED_VALUE = "******";

        /**
         * 转换为通用存储源配置请求对象以复用参数校验逻辑
         *
         * @return 名称与优先级权重置空的 {@link StorageSourceSaveRequest}
         */
        public StorageSourceSaveRequest toSaveRequest() {
            return new StorageSourceSaveRequest(
                null,
                sourceType,
                basePath,
                null,
                quotaBytes,
                endpoint,
                region,
                bucket,
                accessKey,
                secretKey,
                pathStyleAccess,
                username,
                password
            );
        }

        /**
         * 返回脱敏后的预检请求摘要文本，禁止输出明文凭据
         *
         * @return 脱敏后的摘要字符串
         */
        @Override
        public String toString() {
            String safeEndpoint = endpoint == null ? null : (endpoint.contains("@") ? MASKED_VALUE : endpoint);
            return "ConnectionTestRequest{sourceId=" + sourceId
                + ", sourceType='" + sourceType
                + "', basePath='" + basePath
                + "', quotaBytes=" + quotaBytes
                + ", endpoint='" + safeEndpoint
                + "', region='" + region
                + "', bucket='" + bucket
                + "', accessKey='" + (accessKey != null ? MASKED_VALUE : null)
                + "', secretKey='" + (secretKey != null ? MASKED_VALUE : null)
                + "', pathStyleAccess=" + pathStyleAccess
                + ", username='" + username
                + "', password='" + (password != null ? MASKED_VALUE : null)
                + "'}";
        }
    }
}
