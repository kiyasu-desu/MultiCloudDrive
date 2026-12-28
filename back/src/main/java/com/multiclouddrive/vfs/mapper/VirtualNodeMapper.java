package com.multiclouddrive.vfs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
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

    /**
     * 联表查询指定父目录下全部处于 {@code ACTIVE} 状态的直接子节点（不含凭证密文与物理对象键）
     *
     * @param parentId 父节点 ID（{@code 0} 表示逻辑根目录）
     * @return 默认按目录优先、名称升序排列的节点投影列表
     */
    @Select("SELECT vn.id, vn.parent_id, vn.node_type, vn.name, vn.logical_path, "
        + "vn.file_object_id, vn.status, vn.created_at, vn.updated_at, "
        + "fo.file_size, fo.mime_type, fo.storage_source_id, "
        + "ss.name AS storage_source_name, "
        + "ss.source_type AS storage_source_type, "
        + "ss.health_status AS storage_health_status "
        + "FROM virtual_node vn "
        + "LEFT JOIN file_object fo ON vn.file_object_id = fo.id "
        + "LEFT JOIN storage_source ss ON fo.storage_source_id = ss.id "
        + "WHERE vn.parent_id = #{parentId} AND vn.status = 'ACTIVE' "
        + "ORDER BY CASE WHEN vn.node_type = 'DIR' THEN 0 ELSE 1 END, vn.name, vn.id")
    List<VfsNodeProjection> selectActiveChildrenWithMeta(@Param("parentId") Long parentId);

    /**
     * 按主键联表查询单个处于 {@code ACTIVE} 状态的虚拟节点脱敏元信息
     *
     * @param id 虚拟节点主键 ID
     * @return 节点投影，不存在或非活跃状态时返回 {@code null}
     */
    @Select("SELECT vn.id, vn.parent_id, vn.node_type, vn.name, vn.logical_path, "
        + "vn.file_object_id, vn.status, vn.created_at, vn.updated_at, "
        + "fo.file_size, fo.mime_type, fo.storage_source_id, "
        + "ss.name AS storage_source_name, "
        + "ss.source_type AS storage_source_type, "
        + "ss.health_status AS storage_health_status "
        + "FROM virtual_node vn "
        + "LEFT JOIN file_object fo ON vn.file_object_id = fo.id "
        + "LEFT JOIN storage_source ss ON fo.storage_source_id = ss.id "
        + "WHERE vn.id = #{id} AND vn.status = 'ACTIVE'")
    VfsNodeProjection selectActiveNodeWithMetaById(@Param("id") Long id);

    /**
     * 使用自顶向下递归 CTE 查询从根目录可达的全部 {@code ACTIVE} 逻辑目录节点（深度上限 1024，含环检测）
     *
     * @return 按逻辑路径升序排列的目录节点列表
     */
    @Select("WITH RECURSIVE active_dirs AS ("
        + "SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node "
        + "WHERE parent_id = 0 AND node_type = 'DIR' AND status = 'ACTIVE' "
        + "UNION ALL "
        + "SELECT c.id, c.parent_id, c.node_type, c.name, c.logical_path, c.file_object_id, c.status, "
        + "c.original_parent_id, c.deleted_at, c.created_at, c.updated_at, p.depth + 1, p.visited || c.id "
        + "FROM virtual_node c "
        + "INNER JOIN active_dirs p ON c.parent_id = p.id "
        + "WHERE c.node_type = 'DIR' AND c.status = 'ACTIVE' "
        + "AND p.depth < 1024 AND NOT (c.id = ANY(p.visited))"
        + ") "
        + "SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at "
        + "FROM active_dirs "
        + "ORDER BY logical_path, id")
    List<VirtualNode> selectAllActiveDirectories();

    /**
     * 使用递归 CTE 向上追溯指定 {@code ACTIVE} 节点的全部活跃目录祖先链路（含自身，深度上限 1024，含环检测）
     *
     * @param nodeId 起始虚拟节点主键 ID
     * @return 从顶层祖先到目标节点升序排列的链路列表
     */
    @Select("WITH RECURSIVE chain AS ("
        + "SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node "
        + "WHERE id = #{nodeId} AND status = 'ACTIVE' "
        + "UNION ALL "
        + "SELECT p.id, p.parent_id, p.node_type, p.name, p.logical_path, p.file_object_id, p.status, "
        + "p.original_parent_id, p.deleted_at, p.created_at, p.updated_at, c.depth + 1, c.visited || p.id "
        + "FROM virtual_node p "
        + "INNER JOIN chain c ON p.id = c.parent_id "
        + "WHERE c.parent_id > 0 AND p.status = 'ACTIVE' AND p.node_type = 'DIR' "
        + "AND c.depth < 1024 AND NOT (p.id = ANY(c.visited))"
        + ") "
        + "SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at "
        + "FROM chain "
        + "ORDER BY depth DESC")
    List<VirtualNode> selectActiveAncestors(@Param("nodeId") Long nodeId);

    /**
     * 按主键升序对指定 {@code ACTIVE} 节点及其全部活跃目录祖先加行级共享锁，供短事务复核链路完整性使用
     *
     * @param nodeId 起始虚拟节点主键 ID
     * @return 已加 {@code FOR SHARE} 锁并按主键升序排列的节点列表
     */
    @Select("SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at "
        + "FROM virtual_node "
        + "WHERE id IN ("
        + "WITH RECURSIVE chain AS ("
        + "SELECT id, parent_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node "
        + "WHERE id = #{nodeId} AND status = 'ACTIVE' "
        + "UNION ALL "
        + "SELECT p.id, p.parent_id, c.depth + 1, c.visited || p.id "
        + "FROM virtual_node p "
        + "INNER JOIN chain c ON p.id = c.parent_id "
        + "WHERE c.parent_id > 0 AND p.status = 'ACTIVE' AND p.node_type = 'DIR' "
        + "AND c.depth < 1024 AND NOT (p.id = ANY(c.visited))"
        + ") "
        + "SELECT id FROM chain"
        + ") "
        + "ORDER BY id "
        + "FOR SHARE")
    List<VirtualNode> selectActiveAncestorsForShare(@Param("nodeId") Long nodeId);
}
