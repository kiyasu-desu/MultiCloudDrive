package com.multiclouddrive.recycle.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.recycle.dto.RecycleListResponse;
import com.multiclouddrive.recycle.dto.RecyclePurgeRequest;
import com.multiclouddrive.recycle.dto.RecyclePurgeResponse;
import com.multiclouddrive.recycle.dto.RecycleRestoreRequest;
import com.multiclouddrive.recycle.dto.RecycleRestoreResponse;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteRequest;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecyclePurgeService;
import com.multiclouddrive.recycle.service.RecycleQueryService;
import com.multiclouddrive.recycle.service.RecycleRestoreService;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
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
     * 虚拟回收站列表查询服务
     */
    private final RecycleQueryService recycleQueryService;

    /**
     * 虚拟回收站批量还原服务
     */
    private final RecycleRestoreService recycleRestoreService;

    /**
     * 虚拟回收站彻底物理销毁与清空服务
     */
    private final RecyclePurgeService recyclePurgeService;

    /**
     * 浏览虚拟回收站顶层条目列表与全局汇总统计
     *
     * @param keyword   可选名称或删除前路径关键词（忽略大小写包含匹配）
     * @param nodeType  可选节点类型过滤（{@code DIR} / {@code FILE}）
     * @param sortBy    可选排序字段（{@code deletedAt} / {@code name} / {@code size}）
     * @param sortOrder 可选排序方向（{@code desc} / {@code asc}）
     * @return 全局统计与筛选排序后的回收站条目列表
     */
    @GetMapping
    public ApiResponse<RecycleListResponse> listRecycled(
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) VirtualNodeType nodeType,
        @RequestParam(required = false) String sortBy,
        @RequestParam(required = false) String sortOrder
    ) {
        return ApiResponse.ok(recycleQueryService.listRecycled(keyword, nodeType, sortBy, sortOrder));
    }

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

    /**
     * 批量还原一个或多个顶层回收节点，原父目录失效时自动回退根目录 {@code /} 并记录 {@code RESTORE} 快照
     *
     * @param request 批量还原请求体
     * @return 还原批次统计与顶层落地明细
     */
    @PostMapping("/restore")
    public ApiResponse<RecycleRestoreResponse> restore(@Valid @RequestBody RecycleRestoreRequest request) {
        return ApiResponse.ok(recycleRestoreService.restore(request));
    }

    /**
     * 对指定顶层回收节点执行三阶段彻底物理销毁（强制 {@code nodeIds} 非空，1～200 项）
     *
     * @param request 彻底销毁请求体
     * @return 销毁节点数、删盘文件数、回退字节数与延期删盘告警数
     */
    @PostMapping("/purge")
    public ApiResponse<RecyclePurgeResponse> purge(@Valid @RequestBody RecyclePurgeRequest request) {
        return ApiResponse.ok(recyclePurgeService.purge(request));
    }

    /**
     * 一键清空虚拟回收站全部顶层条目（回收站为空时幂等返回全零统计）
     *
     * @return 销毁统计结果
     */
    @PostMapping("/empty")
    public ApiResponse<RecyclePurgeResponse> emptyRecycleBin() {
        return ApiResponse.ok(recyclePurgeService.emptyRecycleBin());
    }
}
