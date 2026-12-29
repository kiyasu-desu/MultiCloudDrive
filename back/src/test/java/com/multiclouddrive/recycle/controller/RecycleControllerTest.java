package com.multiclouddrive.recycle.controller;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.GlobalExceptionHandler;
import com.multiclouddrive.recycle.dto.RecycleItemResponse;
import com.multiclouddrive.recycle.dto.RecycleListResponse;
import com.multiclouddrive.recycle.dto.RecyclePurgeRequest;
import com.multiclouddrive.recycle.dto.RecyclePurgeResponse;
import com.multiclouddrive.recycle.dto.RecycleRestoreRequest;
import com.multiclouddrive.recycle.dto.RecycleRestoreResponse;
import com.multiclouddrive.recycle.dto.RecycleRestoreResponse.RestoredItem;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteRequest;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecyclePurgeService;
import com.multiclouddrive.recycle.service.RecycleQueryService;
import com.multiclouddrive.recycle.service.RecycleRestoreService;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link RecycleController} Web MVC 切片测试
 */
@WebMvcTest(controllers = RecycleController.class)
@Import(GlobalExceptionHandler.class)
class RecycleControllerTest {

    /**
     * 模拟 MVC 请求执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * 模拟的批量软删除服务
     */
    @MockitoBean
    private RecycleSoftDeleteService recycleSoftDeleteService;

    /**
     * 模拟的回收站列表查询服务
     */
    @MockitoBean
    private RecycleQueryService recycleQueryService;

    /**
     * 模拟的回收站还原服务
     */
    @MockitoBean
    private RecycleRestoreService recycleRestoreService;

    /**
     * 模拟的彻底物理销毁与清空服务
     */
    @MockitoBean
    private RecyclePurgeService recyclePurgeService;

    /**
     * 验证批量软删除接口正常路由、响应字段序列化且不含敏感字段
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRouteSoftDeleteEndpointAndSerializeResponse() throws Exception {
        when(recycleSoftDeleteService.softDelete(any(RecycleSoftDeleteRequest.class)))
            .thenReturn(new RecycleSoftDeleteResponse("batch-del-1", 2, 3));

        mockMvc.perform(post("/api/v1/recycle/soft-delete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[10,20]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.batchId").value("batch-del-1"))
            .andExpect(jsonPath("$.data.affectedCount").value(2))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(3))
            .andExpect(jsonPath("$.data.encryptedConfig").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        verify(recycleSoftDeleteService).softDelete(eq(new RecycleSoftDeleteRequest(List.of(10L, 20L))));
    }

    /**
     * 验证 {@code @Valid} 拦截非法请求体时返回 400 且不调用业务服务
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidSoftDeleteBodiesWithoutInvokingService() throws Exception {
        String oversizedIds = LongStream.rangeClosed(1L, RecycleSoftDeleteRequest.MAX_BATCH_DELETE_SIZE + 1L)
            .mapToObj(String::valueOf)
            .collect(Collectors.joining(","));

        for (String payload : List.of(
            "{}",
            "{\"nodeIds\":[]}",
            "{\"nodeIds\":[0]}",
            "{\"nodeIds\":[null]}",
            "{\"nodeIds\":[" + oversizedIds + "]}"
        )) {
            mockMvc.perform(post("/api/v1/recycle/soft-delete")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        }
        verifyNoInteractions(recycleSoftDeleteService);
    }

    /**
     * 验证业务异常 404 与 409 状态码映射
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldMapBusinessExceptionsOnSoftDelete() throws Exception {
        when(recycleSoftDeleteService.softDelete(eq(new RecycleSoftDeleteRequest(List.of(99L)))))
            .thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "待删除节点不存在或已失效"));
        when(recycleSoftDeleteService.softDelete(eq(new RecycleSoftDeleteRequest(List.of(88L)))))
            .thenThrow(new BusinessException(ErrorCode.CONFLICT, "目录正在被并发修改，请稍后重试"));

        mockMvc.perform(post("/api/v1/recycle/soft-delete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[99]}"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));

        mockMvc.perform(post("/api/v1/recycle/soft-delete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[88]}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));
    }

    /**
     * 验证回收站列表接口无参及全参查询绑定、响应字段序列化与脱敏
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRouteRecycleListEndpointWithDefaultAndFullParams() throws Exception {
        Instant now = Instant.parse("2026-12-29T07:00:00Z");
        RecycleItemResponse item = new RecycleItemResponse(
            12L, VirtualNodeType.DIR, "docs", "/work/docs", 3L, Boolean.TRUE,
            now, null, null, null, null, null, null, 2, 1, 512L, now, now
        );
        RecycleListResponse resp = new RecycleListResponse(1, 1, 0, 512L, 1, List.of(item));
        when(recycleQueryService.listRecycled(null, null, null, null)).thenReturn(resp);
        when(recycleQueryService.listRecycled("doc", VirtualNodeType.DIR, "size", "asc")).thenReturn(resp);

        mockMvc.perform(get("/api/v1/recycle"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.totalCount").value(1))
            .andExpect(jsonPath("$.data.totalBytes").value(512))
            .andExpect(jsonPath("$.data.items[0].name").value("docs"))
            .andExpect(jsonPath("$.data.items[0].originalParentAvailable").value(true))
            .andExpect(jsonPath("$.data.items[0].encryptedConfig").doesNotExist())
            .andExpect(jsonPath("$.data.items[0].objectKey").doesNotExist());

        mockMvc.perform(get("/api/v1/recycle")
                .param("keyword", "doc")
                .param("nodeType", "DIR")
                .param("sortBy", "size")
                .param("sortOrder", "asc"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.filteredCount").value(1));

        verify(recycleQueryService).listRecycled(null, null, null, null);
        verify(recycleQueryService).listRecycled("doc", VirtualNodeType.DIR, "size", "asc");
    }

    /**
     * 验证非法类型与非法排序参数返回 400
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidRecycleListQueryParams() throws Exception {
        mockMvc.perform(get("/api/v1/recycle").param("nodeType", "INVALID"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        when(recycleQueryService.listRecycled(null, null, "bad", null))
            .thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "不支持的排序字段"));
        mockMvc.perform(get("/api/v1/recycle").param("sortBy", "bad"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    /**
     * 验证还原接口缺省与显式 {@code targetParentId} 路由绑定及响应脱敏
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRouteRestoreEndpointWithDefaultAndExplicitTargetParent() throws Exception {
        RecycleRestoreResponse resp = new RecycleRestoreResponse(
            "batch-rst-1", 1, 2, 1,
            List.of(new RestoredItem(10L, VirtualNodeType.DIR, "docs", 0L, "/docs", Boolean.TRUE))
        );
        when(recycleRestoreService.restore(any(RecycleRestoreRequest.class))).thenReturn(resp);

        mockMvc.perform(post("/api/v1/recycle/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[10]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.batchId").value("batch-rst-1"))
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(1))
            .andExpect(jsonPath("$.data.items[0].fallbackToRoot").value(true))
            .andExpect(jsonPath("$.data.encryptedConfig").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        mockMvc.perform(post("/api/v1/recycle/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[10],\"targetParentId\":5}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.restoredCount").value(1));

        verify(recycleRestoreService).restore(eq(new RecycleRestoreRequest(List.of(10L), null)));
        verify(recycleRestoreService).restore(eq(new RecycleRestoreRequest(List.of(10L), 5L)));
    }

    /**
     * 验证还原接口拦截非法请求体并正确映射 404/409 业务异常
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidRestorePayloadsAndMapBusinessExceptions() throws Exception {
        String oversizedIds = LongStream.rangeClosed(1L, RecycleRestoreRequest.MAX_BATCH_RESTORE_SIZE + 1L)
            .mapToObj(String::valueOf)
            .collect(Collectors.joining(","));
        for (String payload : List.of(
            "{\"nodeIds\":[]}",
            "{\"nodeIds\":[0]}",
            "{\"nodeIds\":[1],\"targetParentId\":-1}",
            "{\"nodeIds\":[" + oversizedIds + "]}"
        )) {
            mockMvc.perform(post("/api/v1/recycle/restore")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        }
        verifyNoInteractions(recycleRestoreService);

        when(recycleRestoreService.restore(eq(new RecycleRestoreRequest(List.of(99L), null))))
            .thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "待还原节点不存在"));
        when(recycleRestoreService.restore(eq(new RecycleRestoreRequest(List.of(88L), null))))
            .thenThrow(new BusinessException(ErrorCode.CONFLICT, "目标目录下已存在同名节点"));

        mockMvc.perform(post("/api/v1/recycle/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[99]}"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(post("/api/v1/recycle/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[88]}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));
    }

    /**
     * 验证彻底销毁与清空回收站接口正常路由且响应脱敏
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRoutePurgeAndEmptyEndpointsWithoutSensitiveFields() throws Exception {
        when(recyclePurgeService.purge(any(RecyclePurgeRequest.class)))
            .thenReturn(new RecyclePurgeResponse(4, 2, 1024L, 1));
        when(recyclePurgeService.emptyRecycleBin()).thenReturn(RecyclePurgeResponse.empty());

        mockMvc.perform(post("/api/v1/recycle/purge")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[10,20]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.purgedNodeCount").value(4))
            .andExpect(jsonPath("$.data.deletedPhysicalFileCount").value(2))
            .andExpect(jsonPath("$.data.reclaimedBytes").value(1024))
            .andExpect(jsonPath("$.data.deferredPhysicalDeleteCount").value(1))
            .andExpect(jsonPath("$.data.encryptedConfig").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        mockMvc.perform(post("/api/v1/recycle/empty"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.purgedNodeCount").value(0));

        verify(recyclePurgeService).purge(eq(new RecyclePurgeRequest(List.of(10L, 20L))));
        verify(recyclePurgeService).emptyRecycleBin();
    }

    /**
     * 验证彻底销毁接口拦截空数组/超限/非法 ID 并映射 404/409/503 异常
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidPurgePayloadsAndMapBusinessExceptions() throws Exception {
        String oversizedIds = LongStream.rangeClosed(1L, RecyclePurgeRequest.MAX_BATCH_PURGE_SIZE + 1L)
            .mapToObj(String::valueOf)
            .collect(Collectors.joining(","));
        for (String payload : List.of("{}", "{\"nodeIds\":[]}", "{\"nodeIds\":[0]}", "{\"nodeIds\":[" + oversizedIds + "]}")) {
            mockMvc.perform(post("/api/v1/recycle/purge")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        }
        verifyNoInteractions(recyclePurgeService);

        when(recyclePurgeService.purge(eq(new RecyclePurgeRequest(List.of(91L)))))
            .thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "不存在"));
        when(recyclePurgeService.purge(eq(new RecyclePurgeRequest(List.of(92L)))))
            .thenThrow(new BusinessException(ErrorCode.CONFLICT, "存储源已停用"));
        when(recyclePurgeService.purge(eq(new RecyclePurgeRequest(List.of(93L)))))
            .thenThrow(new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "存储源离线"));

        mockMvc.perform(post("/api/v1/recycle/purge").contentType(MediaType.APPLICATION_JSON).content("{\"nodeIds\":[91]}"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(post("/api/v1/recycle/purge").contentType(MediaType.APPLICATION_JSON).content("{\"nodeIds\":[92]}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409));
        mockMvc.perform(post("/api/v1/recycle/purge").contentType(MediaType.APPLICATION_JSON).content("{\"nodeIds\":[93]}"))
            .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(503));
    }
}
