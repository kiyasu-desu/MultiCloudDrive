package com.multiclouddrive.vfs.controller;

import com.multiclouddrive.common.api.ApiResponse;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse;
import com.multiclouddrive.vfs.dto.VfsDirectoryItem;
import com.multiclouddrive.vfs.dto.VfsMkdirRequest;
import com.multiclouddrive.vfs.dto.VfsMoveRequest;
import com.multiclouddrive.vfs.dto.VfsMutationResponse;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.dto.VfsRenameRequest;
import com.multiclouddrive.vfs.dto.VfsUploadResponse;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.service.VfsMutationService;
import com.multiclouddrive.vfs.service.VfsTreeService;
import com.multiclouddrive.vfs.service.VfsUploadService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 逻辑虚拟文件系统 REST 控制器
 */
@RestController
@RequestMapping("/api/v1/vfs")
@RequiredArgsConstructor
public class VfsController {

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
}
