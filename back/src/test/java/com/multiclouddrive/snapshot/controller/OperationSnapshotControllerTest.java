package com.multiclouddrive.snapshot.controller;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.GlobalExceptionHandler;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse.CurrentNodeState;
import com.multiclouddrive.snapshot.dto.SnapshotBatchDetailResponse.SnapshotItemDetail;
import com.multiclouddrive.snapshot.dto.SnapshotBatchPageResponse;
import com.multiclouddrive.snapshot.dto.SnapshotBatchPageResponse.SnapshotBatchSummary;
import com.multiclouddrive.snapshot.dto.SnapshotRollbackResponse;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.snapshot.service.OperationSnapshotQueryService;
import com.multiclouddrive.snapshot.service.OperationSnapshotRollbackService;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link OperationSnapshotController} Web MVC 切片测试
 */
@WebMvcTest(controllers = OperationSnapshotController.class)
@Import(GlobalExceptionHandler.class)
class OperationSnapshotControllerTest {

    /**
     * 模拟 MVC 执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * 模拟的操作快照查询服务
     */
    @MockitoBean
    private OperationSnapshotQueryService snapshotQueryService;

    /**
     * 模拟的操作快照回滚服务
     */
    @MockitoBean
    private OperationSnapshotRollbackService snapshotRollbackService;

    /**
     * 验证批次分页列表缺省/全参路由绑定、非法参数 400 与响应脱敏
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldRouteListEndpointAndRejectInvalidParams() throws Exception {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        SnapshotBatchPageResponse page = new SnapshotBatchPageResponse(1, 20, 1L, List.of(
            new SnapshotBatchSummary("b-1", OperationType.RENAME, SnapshotStatus.COMMITTED,
                1, "a → b", Boolean.TRUE, null, now, null)
        ));
        when(snapshotQueryService.listBatches(null, null, null, null, null)).thenReturn(page);
        when(snapshotQueryService.listBatches(OperationType.RENAME, SnapshotStatus.COMMITTED, "a%", 2, 10)).thenReturn(page);
        when(snapshotQueryService.listBatches(null, null, null, 0, null))
            .thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "页码必须大于等于 1"));

        mockMvc.perform(get("/api/v1/snapshots"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].batchId").value("b-1"))
            .andExpect(jsonPath("$.data.items[0].rollbackable").value(true))
            .andExpect(jsonPath("$.data.items[0].encryptedConfig").doesNotExist())
            .andExpect(jsonPath("$.data.items[0].objectKey").doesNotExist());

        mockMvc.perform(get("/api/v1/snapshots")
                .param("opType", "RENAME").param("status", "COMMITTED")
                .param("keyword", "a%").param("page", "2").param("pageSize", "10"))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/snapshots").param("opType", "BAD")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/snapshots").param("status", "BAD")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/snapshots").param("page", "0")).andExpect(status().isBadRequest());

        verify(snapshotQueryService).listBatches(OperationType.RENAME, SnapshotStatus.COMMITTED, "a%", 2, 10);
    }

    /**
     * 验证批次详情对照路由、404 映射与脱敏
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldRouteDetailEndpointAndMapNotFound() throws Exception {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        NodeStateSnapshot before = new NodeStateSnapshot(VirtualNodeType.DIR, 0L, "old", "/old", VirtualNodeStatus.ACTIVE, null, null);
        NodeStateSnapshot after = new NodeStateSnapshot(VirtualNodeType.DIR, 0L, "new", "/new", VirtualNodeStatus.ACTIVE, null, null);
        CurrentNodeState current = new CurrentNodeState(Boolean.TRUE, VirtualNodeType.DIR, 0L, "new", "/new", VirtualNodeStatus.ACTIVE, null, null);
        when(snapshotQueryService.getBatchDetail("b-1")).thenReturn(new SnapshotBatchDetailResponse(
            "b-1", OperationType.RENAME, SnapshotStatus.COMMITTED, 1, "old → new",
            Boolean.TRUE, null, now, null, List.of(new SnapshotItemDetail(1L, 10L, before, after, current))
        ));
        when(snapshotQueryService.getBatchDetail("missing"))
            .thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "操作快照批次不存在"));

        mockMvc.perform(get("/api/v1/snapshots/b-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].beforeState.name").value("old"))
            .andExpect(jsonPath("$.data.items[0].afterState.name").value("new"))
            .andExpect(jsonPath("$.data.items[0].currentState.exists").value(true))
            .andExpect(jsonPath("$.data.encryptedConfig").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        mockMvc.perform(get("/api/v1/snapshots/missing"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));
    }

    /**
     * 验证一键回滚路由、响应字段脱敏及 400/404/409 异常映射
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldRouteRollbackEndpointAndMapBusinessExceptions() throws Exception {
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        when(snapshotRollbackService.rollbackBatch("b-ok"))
            .thenReturn(new SnapshotRollbackResponse("b-ok", OperationType.MOVE, 1, 2, 1, now));
        when(snapshotRollbackService.rollbackBatch("b-unsupported"))
            .thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "暂不支持"));
        when(snapshotRollbackService.rollbackBatch("b-missing"))
            .thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "不存在"));
        when(snapshotRollbackService.rollbackBatch("b-conflict"))
            .thenThrow(new BusinessException(ErrorCode.CONFLICT, "冲突"));

        mockMvc.perform(post("/api/v1/snapshots/b-ok/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.batchId").value("b-ok"))
            .andExpect(jsonPath("$.data.opType").value("MOVE"))
            .andExpect(jsonPath("$.data.restoredCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(2))
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(1))
            .andExpect(jsonPath("$.data.encryptedConfig").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        mockMvc.perform(post("/api/v1/snapshots/b-unsupported/rollback")).andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/snapshots/b-missing/rollback")).andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/snapshots/b-conflict/rollback")).andExpect(status().isConflict());
    }
}
