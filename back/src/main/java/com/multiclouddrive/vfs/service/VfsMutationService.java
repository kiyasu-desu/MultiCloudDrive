package com.multiclouddrive.vfs.service;

import com.multiclouddrive.vfs.dto.VfsMoveRequest;
import com.multiclouddrive.vfs.dto.VfsMutationResponse;
import com.multiclouddrive.vfs.dto.VfsRenameRequest;

/**
 * 逻辑虚拟目录树重命名与批量移动变更服务接口
 */
public interface VfsMutationService {

    /**
     * 对单个 {@code ACTIVE} 虚拟节点执行逻辑重命名，若为目录则同事务级联更新全部活跃后代路径并写入 {@code RENAME} 快照
     *
     * @param request 重命名请求参数
     * @return 变更结果
     */
    VfsMutationResponse renameNode(VfsRenameRequest request);

    /**
     * 将一个或多个 {@code ACTIVE} 虚拟节点批量逻辑移动至目标目录，执行防成环、冲突校验、路径级联与 {@code MOVE} 快照记录
     *
     * @param request 批量移动请求参数
     * @return 变更结果
     */
    VfsMutationResponse moveNodes(VfsMoveRequest request);
}
