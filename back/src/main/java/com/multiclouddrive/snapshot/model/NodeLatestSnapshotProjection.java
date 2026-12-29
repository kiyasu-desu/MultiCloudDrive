package com.multiclouddrive.snapshot.model;

import lombok.Data;

/**
 * 虚拟节点最新已提交操作快照 ID 聚合投影
 */
@Data
public class NodeLatestSnapshotProjection {

    /**
     * 目标虚拟节点主键 ID
     */
    private Long targetNodeId;

    /**
     * 该节点当前最新的 {@code COMMITTED} 状态快照主键 ID
     */
    private Long latestSnapshotId;
}
