package com.multiclouddrive.source.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.source.dto.StorageSourceResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.service.StorageSourceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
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
     * 存储源启停状态更新请求体
     *
     * @param enabled {@code true} 表示启用，{@code false} 表示人工停用
     */
    public record StatusUpdateRequest(
            @NotNull(message = "启用状态不能为空")
            Boolean enabled
    ) {
    }
}
