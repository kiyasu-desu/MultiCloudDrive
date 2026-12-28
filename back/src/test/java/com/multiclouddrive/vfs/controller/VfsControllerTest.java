package com.multiclouddrive.vfs.controller;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.common.exception.GlobalExceptionHandler;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse.BreadcrumbItem;
import com.multiclouddrive.vfs.dto.VfsDirectoryItem;
import com.multiclouddrive.vfs.dto.VfsMkdirRequest;
import com.multiclouddrive.vfs.dto.VfsMoveRequest;
import com.multiclouddrive.vfs.dto.VfsMutationResponse;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.dto.VfsRenameRequest;
import com.multiclouddrive.vfs.dto.VfsUploadResponse;
import com.multiclouddrive.vfs.exception.RangeNotSatisfiableException;
import com.multiclouddrive.vfs.model.VfsStreamPayload;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.VfsMutationService;
import com.multiclouddrive.vfs.service.VfsStreamService;
import com.multiclouddrive.vfs.service.VfsTreeService;
import com.multiclouddrive.vfs.service.VfsUploadService;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link VfsController} 与 {@link GlobalExceptionHandler} Web MVC 切片测试
 */
@WebMvcTest(controllers = VfsController.class)
@Import(GlobalExceptionHandler.class)
class VfsControllerTest {

    /**
     * 测试基准时间戳
     */
    private static final Instant SAMPLE_TIME = Instant.parse("2026-12-28T10:00:00Z");

    /**
     * 模拟 MVC 请求执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * 模拟的虚拟目录树服务
     */
    @MockitoBean
    private VfsTreeService vfsTreeService;

    /**
     * 模拟的虚拟节点变更服务
     */
    @MockitoBean
    private VfsMutationService vfsMutationService;

    /**
     * 模拟的虚拟文件系统流式上传服务
     */
    @MockitoBean
    private VfsUploadService vfsUploadService;

    /**
     * 模拟的虚拟文件系统流式下载与预览服务
     */
    @MockitoBean
    private VfsStreamService vfsStreamService;

    /**
     * 验证目录浏览（默认与全参绑定）、目录树列表及节点详情查询路由与字段序列化
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRouteChildrenDirectoriesAndNodeDetailQueries() throws Exception {
        VfsNodeResponse fileNode = new VfsNodeResponse(
            12L, 2L, VirtualNodeType.FILE, "report.pdf", "/docs/report.pdf",
            2048L, "application/pdf", 3L, "本地主盘", StorageType.LOCAL, HealthStatus.ONLINE,
            SAMPLE_TIME, SAMPLE_TIME
        );
        VfsChildrenResponse childrenResp = new VfsChildrenResponse(
            2L,
            "/docs",
            List.of(new BreadcrumbItem(0L, "根目录", "/"), new BreadcrumbItem(2L, "docs", "/docs")),
            List.of(fileNode)
        );
        when(vfsTreeService.listChildren(null, null, null, null, null)).thenReturn(childrenResp);
        when(vfsTreeService.listChildren(2L, "rep", VirtualNodeType.FILE, "size", "desc")).thenReturn(childrenResp);
        when(vfsTreeService.listDirectories()).thenReturn(List.of(new VfsDirectoryItem(2L, 0L, "docs", "/docs")));
        when(vfsTreeService.getNodeDetail(12L)).thenReturn(fileNode);

        mockMvc.perform(get("/api/v1/vfs/children"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.parentId").value(2))
            .andExpect(jsonPath("$.data.breadcrumbs[0].name").value("根目录"))
            .andExpect(jsonPath("$.data.items[0].name").value("report.pdf"));

        mockMvc.perform(get("/api/v1/vfs/children")
                .param("parentId", "2")
                .param("keyword", "rep")
                .param("nodeType", "FILE")
                .param("sortBy", "size")
                .param("sortOrder", "desc"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].storageSourceName").value("本地主盘"));

        mockMvc.perform(get("/api/v1/vfs/directories"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(2))
            .andExpect(jsonPath("$.data[0].logicalPath").value("/docs"));

        mockMvc.perform(get("/api/v1/vfs/nodes/12"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(12))
            .andExpect(jsonPath("$.data.storageSourceType").value("LOCAL"))
            .andExpect(jsonPath("$.data.storageHealthStatus").value("ONLINE"));

        verify(vfsTreeService).listChildren(null, null, null, null, null);
        verify(vfsTreeService).listChildren(2L, "rep", VirtualNodeType.FILE, "size", "desc");
    }

    /**
     * 验证新建目录成功路由（含省略 {@code parentId}）及 {@code @Valid} 非法参数拦截
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldCreateDirectoryAndRejectInvalidMkdirPayloads() throws Exception {
        VfsNodeResponse created = new VfsNodeResponse(
            5L, 0L, VirtualNodeType.DIR, "notes", "/notes",
            null, null, null, null, null, null, SAMPLE_TIME, SAMPLE_TIME
        );
        when(vfsTreeService.createDirectory(any(VfsMkdirRequest.class))).thenReturn(created);

        mockMvc.perform(post("/api/v1/vfs/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"notes\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.id").value(5))
            .andExpect(jsonPath("$.data.logicalPath").value("/notes"));
        verify(vfsTreeService).createDirectory(eq(new VfsMkdirRequest(null, "notes")));
    }

    /**
     * 验证 {@code @Valid} 拦截空名称、负 {@code parentId} 及超长目录名时返回 400 且不调用服务
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidMkdirBodiesWithoutInvokingService() throws Exception {
        mockMvc.perform(post("/api/v1/vfs/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"parentId\":0,\"name\":\"   \"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(post("/api/v1/vfs/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"parentId\":-1,\"name\":\"notes\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        String overlongName = "a".repeat(VfsPathSupport.MAX_NODE_NAME_LENGTH + 1);
        mockMvc.perform(post("/api/v1/vfs/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"parentId\":0,\"name\":\"" + overlongName + "\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(vfsTreeService);
    }

    /**
     * 验证非法枚举查询参数、非数字路径参数以及业务异常状态码映射
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldMapBadQueryParamsAndBusinessExceptionsProperly() throws Exception {
        mockMvc.perform(get("/api/v1/vfs/children").param("nodeType", "INVALID"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(get("/api/v1/vfs/nodes/abc"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        when(vfsTreeService.getNodeDetail(999L))
            .thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "虚拟节点不存在或已失效"));
        mockMvc.perform(get("/api/v1/vfs/nodes/999"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));

        when(vfsTreeService.createDirectory(any(VfsMkdirRequest.class)))
            .thenThrow(new BusinessException(ErrorCode.CONFLICT, "当前目录下已存在同名节点"));
        mockMvc.perform(post("/api/v1/vfs/mkdir")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"parentId\":0,\"name\":\"dup\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value(409));
    }

    /**
     * 验证重命名与批量移动 REST 接口正常路由及响应字段序列化
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRouteRenameAndMoveEndpoints() throws Exception {
        VfsNodeResponse renamedDir = new VfsNodeResponse(
            2L, 0L, VirtualNodeType.DIR, "archive", "/archive",
            null, null, null, null, null, null, SAMPLE_TIME, SAMPLE_TIME
        );
        VfsMutationResponse renameResp = new VfsMutationResponse("batch-r-1", 1, 3, List.of(renamedDir));
        VfsMutationResponse moveResp = new VfsMutationResponse("batch-m-1", 2, 1, List.of(renamedDir));
        when(vfsMutationService.renameNode(any(VfsRenameRequest.class))).thenReturn(renameResp);
        when(vfsMutationService.moveNodes(any(VfsMoveRequest.class))).thenReturn(moveResp);

        mockMvc.perform(patch("/api/v1/vfs/rename")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeId\":2,\"newName\":\"archive\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.batchId").value("batch-r-1"))
            .andExpect(jsonPath("$.data.affectedCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(3))
            .andExpect(jsonPath("$.data.affectedNodes[0].logicalPath").value("/archive"));

        mockMvc.perform(patch("/api/v1/vfs/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[2,5],\"targetParentId\":0}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.batchId").value("batch-m-1"))
            .andExpect(jsonPath("$.data.affectedCount").value(2))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1));

        verify(vfsMutationService).renameNode(eq(new VfsRenameRequest(2L, "archive")));
        verify(vfsMutationService).moveNodes(eq(new VfsMoveRequest(List.of(2L, 5L), 0L)));
    }

    /**
     * 验证 {@code @Valid} 拦截非法重命名与批量移动请求时返回 400 且不调用变更服务
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectInvalidRenameAndMoveBodiesWithoutInvokingMutationService() throws Exception {
        mockMvc.perform(patch("/api/v1/vfs/rename")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeId\":0,\"newName\":\"ok\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(patch("/api/v1/vfs/rename")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeId\":2,\"newName\":\"   \"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(patch("/api/v1/vfs/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[],\"targetParentId\":0}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(patch("/api/v1/vfs/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[1],\"targetParentId\":-1}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(patch("/api/v1/vfs/move")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[1,0],\"targetParentId\":0}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(vfsMutationService);
    }

    /**
     * 验证文件上传接口支持自动路由与显式指定存储源，且响应不包含敏感字段
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRouteAutoAndExplicitMultipartUploadsWithoutSensitiveFields() throws Exception {
        VfsNodeResponse uploadedNode = new VfsNodeResponse(
            21L, 0L, VirtualNodeType.FILE, "hello.txt", "/hello.txt",
            5L, "text/plain", 3L, "本地主盘", StorageType.LOCAL, HealthStatus.ONLINE,
            SAMPLE_TIME, SAMPLE_TIME
        );
        when(vfsUploadService.uploadFile(isNull(), any(), isNull()))
            .thenReturn(new VfsUploadResponse(uploadedNode, 0.78d, Boolean.TRUE));
        when(vfsUploadService.uploadFile(eq(2L), any(), eq(4L)))
            .thenReturn(new VfsUploadResponse(uploadedNode, 0.62d, Boolean.FALSE));

        MockMultipartFile file = new MockMultipartFile(
            "file",
            "hello.txt",
            MediaType.TEXT_PLAIN_VALUE,
            "hello".getBytes(StandardCharsets.UTF_8)
        );

        mockMvc.perform(multipart("/api/v1/vfs/upload").file(file))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.node.id").value(21))
            .andExpect(jsonPath("$.data.routeScore").value(0.78d))
            .andExpect(jsonPath("$.data.autoRouted").value(true))
            .andExpect(jsonPath("$.data.node.objectKey").doesNotExist())
            .andExpect(jsonPath("$.data.encryptedConfig").doesNotExist());

        mockMvc.perform(multipart("/api/v1/vfs/upload")
                .file(file)
                .param("parentId", "2")
                .param("storageSourceId", "4"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.routeScore").value(0.62d))
            .andExpect(jsonPath("$.data.autoRouted").value(false));

        verify(vfsUploadService).uploadFile(isNull(), any(), isNull());
        verify(vfsUploadService).uploadFile(eq(2L), any(), eq(4L));
    }

    /**
     * 验证缺失文件分片、错误媒体类型、文件超限与存储源不可达异常映射
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldMapUploadValidationMediaTypeAndExceptionStatusCodes() throws Exception {
        mockMvc.perform(multipart("/api/v1/vfs/upload").param("parentId", "0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(post("/api/v1/vfs/upload")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(vfsUploadService);

        MockMultipartFile file = new MockMultipartFile("file", "big.bin", MediaType.APPLICATION_OCTET_STREAM_VALUE, new byte[]{1, 2});
        when(vfsUploadService.uploadFile(eq(1L), any(), isNull()))
            .thenThrow(new MaxUploadSizeExceededException(1L));
        mockMvc.perform(multipart("/api/v1/vfs/upload").file(file).param("parentId", "1"))
            .andExpect(status().isPayloadTooLarge())
            .andExpect(jsonPath("$.code").value(413));

        when(vfsUploadService.uploadFile(eq(2L), any(), isNull()))
            .thenThrow(new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "无可用在线存储源"));
        mockMvc.perform(multipart("/api/v1/vfs/upload").file(file).param("parentId", "2"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value(503));
    }

    /**
     * 验证流式下载中文文件名（RFC 5987 attachment）与 Range 206 内联预览响应头及字节体
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldStreamDownloadAndPartialInlinePreviewWithSecurityHeaders() throws Exception {
        byte[] fullData = "hello-stream-body".getBytes(StandardCharsets.UTF_8);
        byte[] sliceData = "stream".getBytes(StandardCharsets.UTF_8);
        when(vfsStreamService.openDownloadStream(10L, null)).thenReturn(new VfsStreamPayload(
            10L,
            "测试报告.txt",
            "text/plain",
            HttpStatus.OK,
            fullData.length,
            fullData.length,
            null,
            Boolean.FALSE,
            64 * 1024,
            new ByteArrayInputStream(fullData)
        ));
        when(vfsStreamService.openPreviewStream(11L, "bytes=6-11")).thenReturn(new VfsStreamPayload(
            11L,
            "page.html",
            "text/plain; charset=utf-8",
            HttpStatus.PARTIAL_CONTENT,
            sliceData.length,
            fullData.length,
            "bytes 6-11/" + fullData.length,
            Boolean.TRUE,
            64 * 1024,
            new ByteArrayInputStream(sliceData)
        ));

        MvcResult downloadAsync = mockMvc.perform(get("/api/v1/vfs/download/10"))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(downloadAsync))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment")))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("filename*=UTF-8''")))
            .andExpect(content().bytes(fullData));

        MvcResult previewAsync = mockMvc.perform(get("/api/v1/vfs/preview/11")
                .header(HttpHeaders.RANGE, "bytes=6-11"))
            .andExpect(request().asyncStarted())
            .andReturn();
        mockMvc.perform(asyncDispatch(previewAsync))
            .andExpect(status().isPartialContent())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 6-11/" + fullData.length))
            .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("text/plain")))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("inline")))
            .andExpect(content().bytes(sliceData));
    }

    /**
     * 验证 416、404 与 503 在流式响应启动前直接返回标准 JSON 错误响应
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldReturnJsonErrorsFor416AndStreamPrecheckFailures() throws Exception {
        when(vfsStreamService.openPreviewStream(20L, "bytes=999-"))
            .thenThrow(new RangeNotSatisfiableException(100L, "Range 起始偏移超出文件长度"));
        when(vfsStreamService.openPreviewStream(21L, null))
            .thenThrow(new BusinessException(ErrorCode.NOT_FOUND, "目标文件不存在"));
        when(vfsStreamService.openDownloadStream(22L, null))
            .thenThrow(new BusinessException(ErrorCode.STORAGE_UNAVAILABLE, "存储源不可达"));

        mockMvc.perform(get("/api/v1/vfs/preview/20").header(HttpHeaders.RANGE, "bytes=999-"))
            .andExpect(status().isRequestedRangeNotSatisfiable())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */100"))
            .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
            .andExpect(jsonPath("$.code").value(416));

        mockMvc.perform(get("/api/v1/vfs/preview/21"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));

        mockMvc.perform(get("/api/v1/vfs/download/22"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value(503));
    }
}
