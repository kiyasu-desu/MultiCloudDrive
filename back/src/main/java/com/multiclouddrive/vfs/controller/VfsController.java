package com.multiclouddrive.vfs.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.common.exception.GlobalExceptionHandler;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse;
import com.multiclouddrive.vfs.dto.VfsDirectoryItem;
import com.multiclouddrive.vfs.dto.VfsMkdirRequest;
import com.multiclouddrive.vfs.dto.VfsMoveRequest;
import com.multiclouddrive.vfs.dto.VfsMutationResponse;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.dto.VfsRenameRequest;
import com.multiclouddrive.vfs.dto.VfsUploadResponse;
import com.multiclouddrive.vfs.model.VfsStreamPayload;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.VfsMutationService;
import com.multiclouddrive.vfs.service.VfsStreamService;
import com.multiclouddrive.vfs.service.VfsTreeService;
import com.multiclouddrive.vfs.service.VfsUploadService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 逻辑虚拟文件系统 REST 控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/vfs")
@RequiredArgsConstructor
public class VfsController {

    /**
     * Range 接受单位响应头值
     */
    private static final String ACCEPT_RANGES_BYTES = "bytes";

    /**
     * 防 MIME 嗅探响应头名称
     */
    private static final String HEADER_X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";

    /**
     * 防 MIME 嗅探响应头取值
     */
    private static final String NOSNIFF_VALUE = "nosniff";

    /**
     * 流式下载与预览默认缓存控制策略（私有且禁止代理压缩改写字节区间）
     */
    private static final String STREAM_CACHE_CONTROL = "private, no-transform";

    /**
     * 输入流读取结束标识
     */
    private static final int EOF = -1;

    /**
     * 虚拟目录树浏览与建目录服务
     */
    private final VfsTreeService vfsTreeService;

    /**
     * 虚拟目录树重命名与批量移动变更服务
     */
    private final VfsMutationService vfsMutationService;

    /**
     * 虚拟文件系统流式上传服务
     */
    private final VfsUploadService vfsUploadService;

    /**
     * 虚拟文件系统流式下载与 Range 在线预览服务
     */
    private final VfsStreamService vfsStreamService;

    /**
     * 浏览指定逻辑目录下的活跃直接子节点与面包屑导航
     *
     * @param parentId  父目录节点 ID（缺省表示逻辑根目录 {@code 0}）
     * @param keyword   可选名称关键词过滤（忽略大小写包含匹配）
     * @param nodeType  可选节点类型过滤（{@code DIR} / {@code FILE}）
     * @param sortBy    可选排序字段（{@code name} / {@code size} / {@code updatedAt}）
     * @param sortOrder 可选排序方向（{@code asc} / {@code desc}）
     * @return 当前目录信息、面包屑与子节点列表
     */
    @GetMapping("/children")
    public ApiResponse<VfsChildrenResponse> listChildren(
        @RequestParam(required = false) Long parentId,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) VirtualNodeType nodeType,
        @RequestParam(required = false) String sortBy,
        @RequestParam(required = false) String sortOrder
    ) {
        return ApiResponse.ok(vfsTreeService.listChildren(parentId, keyword, nodeType, sortBy, sortOrder));
    }

    /**
     * 查询全局全部处于 {@code ACTIVE} 状态的轻量逻辑目录清单
     *
     * @return 按逻辑路径升序排列的目录项列表
     */
    @GetMapping("/directories")
    public ApiResponse<List<VfsDirectoryItem>> listDirectories() {
        return ApiResponse.ok(vfsTreeService.listDirectories());
    }

    /**
     * 查询单个活跃虚拟节点的脱敏元信息
     *
     * @param nodeId 虚拟节点主键 ID
     * @return 节点脱敏响应对象
     */
    @GetMapping("/nodes/{nodeId}")
    public ApiResponse<VfsNodeResponse> getNodeDetail(@PathVariable Long nodeId) {
        return ApiResponse.ok(vfsTreeService.getNodeDetail(nodeId));
    }

    /**
     * 在指定父目录下新建逻辑虚拟目录
     *
     * @param request 新建目录请求体
     * @return 新创建目录节点响应对象
     */
    @PostMapping("/mkdir")
    public ApiResponse<VfsNodeResponse> createDirectory(@Valid @RequestBody VfsMkdirRequest request) {
        return ApiResponse.ok(vfsTreeService.createDirectory(request));
    }

    /**
     * 重命名单个活跃虚拟节点并同事务级联更新后代路径与操作快照
     *
     * @param request 重命名请求体
     * @return 变更结果响应对象
     */
    @PatchMapping("/rename")
    public ApiResponse<VfsMutationResponse> renameNode(@Valid @RequestBody VfsRenameRequest request) {
        return ApiResponse.ok(vfsMutationService.renameNode(request));
    }

    /**
     * 批量逻辑移动活跃虚拟节点至目标目录并同事务级联更新后代路径与操作快照
     *
     * @param request 批量移动请求体
     * @return 变更结果响应对象
     */
    @PatchMapping("/move")
    public ApiResponse<VfsMutationResponse> moveNodes(@Valid @RequestBody VfsMoveRequest request) {
        return ApiResponse.ok(vfsMutationService.moveNodes(request));
    }

    /**
     * 按智能自动路由或指定存储源流式上传文件至目标虚拟目录
     *
     * @param parentId        目标父目录 ID（缺省表示逻辑根目录 {@code 0}）
     * @param file            待上传的 multipart 文件分片
     * @param storageSourceId 可选的显式存储源 ID（缺省时启用智能自动路由）
     * @return 上传后的脱敏文件节点信息与路由决策摘要
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<VfsUploadResponse> uploadFile(
        @RequestParam(required = false) Long parentId,
        @RequestParam("file") MultipartFile file,
        @RequestParam(required = false) Long storageSourceId
    ) {
        return ApiResponse.ok(vfsUploadService.uploadFile(parentId, file, storageSourceId));
    }

    /**
     * 流式下载指定虚拟文件节点（支持 RFC 9110 单区间 {@code Range} 续传）
     *
     * @param nodeId      虚拟文件节点 ID
     * @param rangeHeader 可选 HTTP {@code Range} 请求头
     * @return 流式下载响应（{@code 200} 或 {@code 206}）
     */
    @GetMapping("/download/{nodeId}")
    public ResponseEntity<StreamingResponseBody> downloadFile(
        @PathVariable Long nodeId,
        @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader
    ) {
        return buildStreamResponse(vfsStreamService.openDownloadStream(nodeId, rangeHeader));
    }

    /**
     * 基于 HTTP {@code Range} 内联流式预览指定虚拟文件节点（高危类型自动 XSS 降级）
     *
     * @param nodeId      虚拟文件节点 ID
     * @param rangeHeader 可选 HTTP {@code Range} 请求头
     * @return 内联流式预览响应（{@code 200} 或 {@code 206}）
     */
    @GetMapping("/preview/{nodeId}")
    public ResponseEntity<StreamingResponseBody> previewFile(
        @PathVariable Long nodeId,
        @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader
    ) {
        return buildStreamResponse(vfsStreamService.openPreviewStream(nodeId, rangeHeader));
    }

    private ResponseEntity<StreamingResponseBody> buildStreamResponse(VfsStreamPayload payload) {
        try {
            MediaType mediaType = parseMediaTypeSafely(payload.contentType());
            ContentDisposition disposition = (Boolean.TRUE.equals(payload.inline())
                ? ContentDisposition.inline()
                : ContentDisposition.attachment())
                .filename(payload.fileName(), StandardCharsets.UTF_8)
                .build();

            ResponseEntity.BodyBuilder builder = ResponseEntity.status(payload.httpStatus())
                .contentType(mediaType)
                .contentLength(payload.contentLength())
                .header(HttpHeaders.ACCEPT_RANGES, ACCEPT_RANGES_BYTES)
                .header(HEADER_X_CONTENT_TYPE_OPTIONS, NOSNIFF_VALUE)
                .header(HttpHeaders.CACHE_CONTROL, STREAM_CACHE_CONTROL)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
            if (payload.contentRange() != null) {
                builder.header(HttpHeaders.CONTENT_RANGE, payload.contentRange());
            }
            StreamingResponseBody body = outputStream -> writePayloadStream(payload, outputStream);
            return builder.body(body);
        } catch (RuntimeException | Error ex) {
            closeStreamQuietly(payload.inputStream());
            throw ex;
        }
    }

    private void writePayloadStream(VfsStreamPayload payload, OutputStream outputStream) throws IOException {
        try (InputStream inputStream = payload.inputStream()) {
            byte[] buffer = new byte[payload.bufferSizeBytes()];
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != EOF) {
                if (bytesRead > 0) {
                    outputStream.write(buffer, 0, bytesRead);
                }
            }
            outputStream.flush();
        } catch (IOException ex) {
            if (GlobalExceptionHandler.isClientAbort(ex)) {
                log.debug("客户端已主动中止文件流式传输: nodeId={}, message={}", payload.nodeId(), ex.getMessage());
                return;
            }
            throw ex;
        }
    }

    private MediaType parseMediaTypeSafely(String rawContentType) {
        try {
            return MediaType.parseMediaType(rawContentType);
        } catch (InvalidMediaTypeException ex) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private void closeStreamQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ex) {
            log.debug("释放响应载荷输入流失败: {}", ex.getMessage());
        }
    }
}
