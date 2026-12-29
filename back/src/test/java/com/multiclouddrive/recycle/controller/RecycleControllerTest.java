package com.multiclouddrive.recycle.controller;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.GlobalExceptionHandler;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteRequest;
import com.multiclouddrive.recycle.dto.RecycleSoftDeleteResponse;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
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
}
