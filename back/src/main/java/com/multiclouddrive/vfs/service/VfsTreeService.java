package com.multiclouddrive.vfs.service;

import com.multiclouddrive.vfs.dto.VfsChildrenResponse;
import com.multiclouddrive.vfs.dto.VfsDirectoryItem;
import com.multiclouddrive.vfs.dto.VfsMkdirRequest;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.model.VirtualNodeType;

import java.util.List;

/**
 * 逻辑虚拟目录树浏览与建目录服务接口
 */
public interface VfsTreeService {

    /**
     * 查询指定父目录下的活跃直接子节点与完整面包屑导航
     *
     * @param parentId  父目录节点 ID，为空时默认逻辑根目录 {@code 0}
     * @param keyword   可选名称关键词过滤（忽略大小写包含匹配）
     * @param nodeType  可选节点类型过滤（{@code DIR} / {@code FILE}）
     * @param sortBy    可选排序字段（{@code name} / {@code size} / {@code updatedAt}，默认 {@code name}）
     * @param sortOrder 可选排序方向（{@code asc} / {@code desc}，默认 {@code asc}）
     * @return 当前目录信息、面包屑与排序过滤后的直接子节点列表
     */
    VfsChildrenResponse listChildren(
        Long parentId,
        String keyword,
        VirtualNodeType nodeType,
        String sortBy,
        String sortOrder
    );

    /**
     * 查询全局全部处于 {@code ACTIVE} 状态的轻量逻辑目录清单
     *
     * @return 按逻辑路径升序排列的目录项列表
     */
    List<VfsDirectoryItem> listDirectories();

    /**
     * 查询单个处于 {@code ACTIVE} 状态的虚拟节点脱敏元信息
     *
     * @param nodeId 虚拟节点主键 ID
     * @return 节点脱敏响应对象
     */
    VfsNodeResponse getNodeDetail(Long nodeId);

    /**
     * 在指定父目录下新建逻辑虚拟目录
     *
     * @param request 新建目录请求参数
     * @return 新创建目录节点响应对象
     */
    VfsNodeResponse createDirectory(VfsMkdirRequest request);
}
