package com.multiclouddrive.recycle.service;

import com.multiclouddrive.recycle.dto.RecycleListResponse;
import com.multiclouddrive.vfs.model.VirtualNodeType;

/**
 * 虚拟回收站列表浏览、筛选排序与空间汇总查询服务接口
 */
public interface RecycleQueryService {

    /**
     * 查询虚拟回收站顶层条目列表与全局汇总统计
     *
     * @param keyword   可选名称或删除前路径关键词（忽略大小写包含匹配）
     * @param nodeType  可选节点类型过滤（{@code DIR} / {@code FILE}）
     * @param sortBy    可选排序字段（{@code deletedAt} / {@code name} / {@code size}，默认 {@code deletedAt}）
     * @param sortOrder 可选排序方向（{@code desc} / {@code asc}，默认 {@code desc}）
     * @return 全局统计与筛选排序后的回收站条目列表
     */
    RecycleListResponse listRecycled(String keyword, VirtualNodeType nodeType, String sortBy, String sortOrder);
}
