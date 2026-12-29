package com.multiclouddrive.recycle.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteRequest;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 虚拟回收站 REST 控制器
 */
@RestController
@RequestMapping("/api/v1/recycle")
@RequiredArgsConstructor
public class RecycleController {

    /**
     * 虚拟回收站批量软删除服务
     */
    private final RecycleSoftDeleteService recycleSoftDeleteService;

    /**
     * 将一个或多个 {@code ACTIVE} 虚拟节点批量软删除至虚拟回收站并同事务记录操作快照
     *
     * @param request 批量软删除请求体
     * @return 软删除批次统计结果
     */
    @PostMapping("/soft-delete")
    public ApiResponse<RecycleSoftDeleteResponse> softDelete(@Valid @RequestBody RecycleSoftDeleteRequest request) {
        return ApiResponse.ok(recycleSoftDeleteService.softDelete(request));
    }
}
