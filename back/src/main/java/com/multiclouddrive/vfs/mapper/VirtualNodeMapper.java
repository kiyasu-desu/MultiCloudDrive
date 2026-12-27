package com.multiclouddrive.vfs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.vfs.entity.VirtualNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 全局逻辑虚拟目录树 {@code virtual_node} 表 Mapper 接口
 */
@Mapper
public interface VirtualNodeMapper extends BaseMapper<VirtualNode> {

    /**
     * 按父节点 ID 与名称查询处于 {@code ACTIVE} 状态的虚拟节点
     *
     * @param parentId 父节点 ID（{@code 0} 表示根目录）
     * @param name     节点名称
     * @return 匹配的有效节点，不存在时返回 {@code null}
     */
    @Select("SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at "
        + "FROM virtual_node WHERE parent_id = #{parentId} AND name = #{name} AND status = 'ACTIVE'")
    VirtualNode selectActiveByParentIdAndName(@Param("parentId") Long parentId, @Param("name") String name);

    /**
     * 查询指定父目录下全部处于 {@code ACTIVE} 状态的直接子节点名称列表
     *
     * @param parentId 父节点 ID（{@code 0} 表示根目录）
     * @return 直接子节点名称列表
     */
    @Select("SELECT name FROM virtual_node WHERE parent_id = #{parentId} AND status = 'ACTIVE'")
    List<String> selectActiveNamesByParentId(@Param("parentId") Long parentId);

    /**
     * 加行级共享锁查询指定虚拟节点，供存量扫描短事务校验目标父目录实时路径与状态使用
     *
     * @param id 虚拟节点主键 ID
     * @return 虚拟节点实体，不存在时返回 {@code null}
     */
    @Select("SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at "
        + "FROM virtual_node WHERE id = #{id} FOR SHARE")
    VirtualNode selectByIdForShare(@Param("id") Long id);
}
