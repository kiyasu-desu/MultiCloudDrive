package com.multiclouddrive.vfs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.recycle.model.RecycledNodeProjection;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.Collection;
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

    /**
     * 按主键升序加排他锁查询种子节点、其全部活跃目录祖先链以及可选子树的全部活跃后代节点
     * <br>
     * 基于 {@code parent_id} 关系边递归而非 {@code LIKE} 字符串前缀，避免目录名含 {@code %}/{@code _} 误伤兄弟目录
     *
     * @param seedIds        待锁定的种子节点 ID 集合（调用方须确保非空）
     * @param subtreeRootIds 需一并锁定的子树根节点 ID 集合（可为空或 {@code null}）
     * @return 按主键升序排列并已加 {@code FOR UPDATE} 锁的节点列表
     */
    @Select("<script>"
        + "WITH RECURSIVE up_chain AS ("
        + "SELECT id, parent_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node "
        + "WHERE id IN "
        + "<foreach collection='seedIds' item='seedId' open='(' separator=',' close=')'>#{seedId}</foreach> "
        + "UNION ALL "
        + "SELECT p.id, p.parent_id, c.depth + 1, c.visited || p.id "
        + "FROM virtual_node p "
        + "INNER JOIN up_chain c ON p.id = c.parent_id "
        + "WHERE c.parent_id &gt; 0 AND p.status = 'ACTIVE' AND p.node_type = 'DIR' "
        + "AND c.depth &lt; 1024 AND NOT (p.id = ANY(c.visited))"
        + ")"
        + "<if test='subtreeRootIds != null and !subtreeRootIds.isEmpty()'>"
        + ", down_tree AS ("
        + "SELECT id, parent_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node "
        + "WHERE status = 'ACTIVE' AND id IN "
        + "<foreach collection='subtreeRootIds' item='rootId' open='(' separator=',' close=')'>#{rootId}</foreach> "
        + "UNION ALL "
        + "SELECT ch.id, ch.parent_id, d.depth + 1, d.visited || ch.id "
        + "FROM virtual_node ch "
        + "INNER JOIN down_tree d ON ch.parent_id = d.id "
        + "WHERE ch.status = 'ACTIVE' AND d.depth &lt; 1024 AND NOT (ch.id = ANY(d.visited))"
        + ")"
        + "</if>"
        + "SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at "
        + "FROM virtual_node "
        + "WHERE id IN ("
        + "SELECT id FROM up_chain"
        + "<if test='subtreeRootIds != null and !subtreeRootIds.isEmpty()'>"
        + " UNION SELECT id FROM down_tree"
        + "</if>"
        + ") "
        + "ORDER BY id "
        + "FOR UPDATE"
        + "</script>")
    List<VirtualNode> selectSubtreeAndAncestorsForUpdate(
        @Param("seedIds") Collection<Long> seedIds,
        @Param("subtreeRootIds") Collection<Long> subtreeRootIds
    );

    /**
     * 递归查询指定根节点集合下的全部 {@code ACTIVE} 后代节点 ID（不含根节点自身，含深度上限与环检测）
     *
     * @param rootIds 起始根节点 ID 集合（调用方须确保非空）
     * @return 按主键升序排列的活跃后代节点 ID 列表
     */
    @Select("<script>"
        + "WITH RECURSIVE down_tree AS ("
        + "SELECT id, parent_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node "
        + "WHERE status = 'ACTIVE' AND id IN "
        + "<foreach collection='rootIds' item='rootId' open='(' separator=',' close=')'>#{rootId}</foreach> "
        + "UNION ALL "
        + "SELECT ch.id, ch.parent_id, d.depth + 1, d.visited || ch.id "
        + "FROM virtual_node ch "
        + "INNER JOIN down_tree d ON ch.parent_id = d.id "
        + "WHERE ch.status = 'ACTIVE' AND d.depth &lt; 1024 AND NOT (ch.id = ANY(d.visited))"
        + ") "
        + "SELECT DISTINCT id FROM down_tree WHERE depth &gt; 0 ORDER BY id"
        + "</script>")
    List<Long> selectActiveDescendantIds(@Param("rootIds") Collection<Long> rootIds);

    /**
     * 更新 {@code ACTIVE} 虚拟节点的父目录、名称、完整逻辑路径与更新时间
     *
     * @param id          虚拟节点主键 ID
     * @param parentId    新父目录 ID（{@code 0} 表示逻辑根目录）
     * @param name        新节点名称
     * @param logicalPath 新完整逻辑路径
     * @param updatedAt   更新时间
     * @return 受影响行数（非活跃或不存在时返回 {@code 0}）
     */
    @Update("UPDATE virtual_node "
            + "SET parent_id = #{parentId}, name = #{name}, logical_path = #{logicalPath}, updated_at = #{updatedAt} "
            + "WHERE id = #{id} AND status = 'ACTIVE'")
    int updateLocationAndPath(
        @Param("id") Long id,
        @Param("parentId") Long parentId,
        @Param("name") String name,
        @Param("logicalPath") String logicalPath,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 级联更新 {@code ACTIVE} 后代虚拟节点的完整逻辑路径与更新时间
     *
     * @param id          后代虚拟节点主键 ID
     * @param logicalPath 新完整逻辑路径
     * @param updatedAt   更新时间
     * @return 受影响行数（非活跃或不存在时返回 {@code 0}）
     */
    @Update("UPDATE virtual_node "
        + "SET logical_path = #{logicalPath}, updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND status = 'ACTIVE'")
    int updateLogicalPath(
        @Param("id") Long id,
        @Param("logicalPath") String logicalPath,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 将处于 {@code ACTIVE} 状态的虚拟节点标记为 {@code RECYCLED}，同时更新回收态父节点、原父节点 ID、删除时间与更新时间
     * <br>
     * 顶层软删除节点传入 {@code parentId = 0} 以挂入虚拟回收站根视图；级联软删除的活跃后代保留其当前 {@code parentId} 不变
     *
     * @param id               虚拟节点主键 ID
     * @param parentId         回收后的父节点 ID（顶层软删除为 {@code 0}，级联后代为原 {@code parentId}）
     * @param originalParentId 软删除前的父节点 ID
     * @param deletedAt        移入虚拟回收站的时间
     * @param updatedAt        更新时间
     * @return 受影响行数（非活跃或不存在时返回 {@code 0}）
     */
    @Update("UPDATE virtual_node "
        + "SET parent_id = #{parentId}, status = 'RECYCLED', "
        + "original_parent_id = #{originalParentId}, deleted_at = #{deletedAt}, updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND status = 'ACTIVE'")
    int markRecycled(
        @Param("id") Long id,
        @Param("parentId") Long parentId,
        @Param("originalParentId") Long originalParentId,
        @Param("deletedAt") Instant deletedAt,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 将处于 {@code ACTIVE} 状态的虚拟节点逆向回滚为 {@code RECYCLED}，并同步恢复其删除前逻辑路径与回收元信息
     *
     * @param id               虚拟节点主键 ID
     * @param parentId         回收后的父节点 ID（顶层节点为 {@code 0}，级联后代保留内部 {@code parentId}）
     * @param logicalPath      恢复后的逻辑路径
     * @param originalParentId 软删除前的父节点 ID
     * @param deletedAt        原移入虚拟回收站的时间
     * @param updatedAt        更新时间
     * @return 受影响行数（非活跃或不存在时返回 {@code 0}）
     */
    @Update("UPDATE virtual_node "
        + "SET parent_id = #{parentId}, logical_path = #{logicalPath}, status = 'RECYCLED', "
        + "original_parent_id = #{originalParentId}, deleted_at = #{deletedAt}, updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND status = 'ACTIVE'")
    int markRecycledWithPath(
        @Param("id") Long id,
        @Param("parentId") Long parentId,
        @Param("logicalPath") String logicalPath,
        @Param("originalParentId") Long originalParentId,
        @Param("deletedAt") Instant deletedAt,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 使用单条递归 CTE 查询虚拟回收站全部顶层条目（{@code parent_id = 0 AND status = 'RECYCLED'}），
     * 并聚合目录随同回收子树统计、原父目录可达活跃状态与脱敏存储源摘要
     *
     * @return 默认按删除时间与主键倒序排列的顶层回收投影列表
     */
    @Select("WITH RECURSIVE top_nodes AS ("
        + "SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at "
        + "FROM virtual_node WHERE parent_id = 0 AND status = 'RECYCLED'"
        + "), subtree AS ("
        + "SELECT id AS root_id, id, node_type, file_object_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM top_nodes "
        + "UNION ALL "
        + "SELECT s.root_id, c.id, c.node_type, c.file_object_id, s.depth + 1, s.visited || c.id "
        + "FROM virtual_node c INNER JOIN subtree s ON c.parent_id = s.id "
        + "WHERE s.node_type = 'DIR' AND c.status = 'RECYCLED' "
        + "AND s.depth < 1024 AND NOT (c.id = ANY(s.visited))"
        + "), subtree_stats AS ("
        + "SELECT s.root_id, "
        + "CAST(COUNT(*) FILTER (WHERE s.depth > 0) AS INTEGER) AS child_count, "
        + "CAST(COUNT(*) FILTER (WHERE s.node_type = 'FILE') AS INTEGER) AS file_count, "
        + "CAST(COALESCE(SUM(CASE WHEN s.node_type = 'FILE' THEN COALESCE(fo.file_size, 0) ELSE 0 END), 0) AS BIGINT) "
        + "AS total_size "
        + "FROM subtree s LEFT JOIN file_object fo ON s.file_object_id = fo.id GROUP BY s.root_id"
        + "), orig_targets AS ("
        + "SELECT DISTINCT original_parent_id AS target_id FROM top_nodes "
        + "WHERE original_parent_id IS NOT NULL AND original_parent_id > 0"
        + "), orig_chain AS ("
        + "SELECT t.target_id, p.id, p.parent_id, 0 AS depth, ARRAY[p.id] AS visited "
        + "FROM orig_targets t INNER JOIN virtual_node p ON p.id = t.target_id "
        + "WHERE p.status = 'ACTIVE' AND p.node_type = 'DIR' "
        + "UNION ALL "
        + "SELECT oc.target_id, a.id, a.parent_id, oc.depth + 1, oc.visited || a.id "
        + "FROM orig_chain oc INNER JOIN virtual_node a ON a.id = oc.parent_id "
        + "WHERE oc.parent_id > 0 AND a.status = 'ACTIVE' AND a.node_type = 'DIR' "
        + "AND oc.depth < 1024 AND NOT (a.id = ANY(oc.visited))"
        + "), valid_orig_parents AS ("
        + "SELECT DISTINCT target_id FROM orig_chain WHERE parent_id = 0"
        + ") "
        + "SELECT tn.id, tn.parent_id, tn.node_type, tn.name, tn.logical_path, "
        + "tn.file_object_id, tn.status, tn.original_parent_id, "
        + "CASE WHEN tn.original_parent_id IS NULL OR tn.original_parent_id = 0 THEN TRUE WHEN vop.target_id IS NOT NULL THEN TRUE ELSE FALSE END "
        + "AS original_parent_available, "
        + "tn.deleted_at, tn.created_at, tn.updated_at, "
        + "fo.file_size, fo.mime_type, fo.storage_source_id, "
        + "ss.name AS storage_source_name, ss.source_type AS storage_source_type, "
        + "ss.health_status AS storage_health_status, "
        + "CAST(COALESCE(st.child_count, 0) AS INTEGER) AS child_count, "
        + "CAST(COALESCE(st.file_count, 0) AS INTEGER) AS file_count, "
        + "CAST(COALESCE(st.total_size, 0) AS BIGINT) AS total_size "
        + "FROM top_nodes tn "
        + "LEFT JOIN file_object fo ON tn.file_object_id = fo.id "
        + "LEFT JOIN storage_source ss ON fo.storage_source_id = ss.id "
        + "LEFT JOIN subtree_stats st ON st.root_id = tn.id "
        + "LEFT JOIN valid_orig_parents vop ON vop.target_id = tn.original_parent_id "
        + "ORDER BY tn.deleted_at DESC NULLS LAST, tn.id DESC")
    List<RecycledNodeProjection> selectTopLevelRecycledWithStats();

    /**
     * 按主键升序加排他锁查询待还原回收节点、其全部 {@code RECYCLED} 子树以及目标/原父目录的活跃祖先链路
     *
     * @param rootIds        待还原的种子节点 ID 集合（调用方须确保非空）
     * @param targetParentId 可选显式目标父目录 ID（{@code null} 时按各顶层节点的 {@code original_parent_id} 锁定；
     *                       {@code 0} 时仅锁定回收子树）
     * @return 按主键升序排列并已加 {@code FOR UPDATE} 锁的节点列表
     */
    @Select("<script>"
        + "WITH RECURSIVE seed_nodes AS ("
        + "SELECT id, parent_id, node_type, status, original_parent_id FROM virtual_node WHERE id IN "
        + "<foreach collection='rootIds' item='rootId' open='(' separator=',' close=')'>#{rootId}</foreach>"
        + "), down_recycled AS ("
        + "SELECT id, parent_id, node_type, 0 AS depth, ARRAY[id] AS visited FROM seed_nodes WHERE status = 'RECYCLED' "
        + "UNION ALL "
        + "SELECT c.id, c.parent_id, c.node_type, d.depth + 1, d.visited || c.id "
        + "FROM virtual_node c INNER JOIN down_recycled d ON c.parent_id = d.id "
        + "WHERE d.node_type = 'DIR' AND c.status = 'RECYCLED' "
        + "AND d.depth &lt; 1024 AND NOT (c.id = ANY(d.visited))"
        + "), parent_seeds AS ("
        + "<choose>"
        + "<when test='targetParentId != null and targetParentId &gt; 0'>"
        + "SELECT id, parent_id, 0 AS depth, ARRAY[id] AS visited FROM virtual_node WHERE id = #{targetParentId}"
        + "</when>"
        + "<when test='targetParentId != null and targetParentId == 0'>"
        + "SELECT id, parent_id, 0 AS depth, ARRAY[id] AS visited FROM virtual_node WHERE 1 = 0"
        + "</when>"
        + "<otherwise>"
        + "SELECT p.id, p.parent_id, 0 AS depth, ARRAY[p.id] AS visited FROM virtual_node p "
        + "WHERE p.status = 'ACTIVE' AND p.node_type = 'DIR' AND p.id IN ("
        + "SELECT DISTINCT original_parent_id FROM seed_nodes "
        + "WHERE status = 'RECYCLED' AND parent_id = 0 AND original_parent_id IS NOT NULL AND original_parent_id &gt; 0)"
        + "</otherwise>"
        + "</choose>"
        + "), up_active_parents AS ("
        + "SELECT id, parent_id, depth, visited FROM parent_seeds "
        + "UNION ALL "
        + "SELECT a.id, a.parent_id, u.depth + 1, u.visited || a.id "
        + "FROM virtual_node a INNER JOIN up_active_parents u ON a.id = u.parent_id "
        + "WHERE u.parent_id &gt; 0 AND a.status = 'ACTIVE' AND a.node_type = 'DIR' "
        + "AND u.depth &lt; 1024 AND NOT (a.id = ANY(u.visited))"
        + ") "
        + "SELECT id, parent_id, node_type, name, logical_path, file_object_id, status, "
        + "original_parent_id, deleted_at, created_at, updated_at FROM virtual_node "
        + "WHERE id IN (SELECT id FROM seed_nodes UNION SELECT id FROM down_recycled "
        + "UNION SELECT id FROM up_active_parents) ORDER BY id FOR UPDATE"
        + "</script>")
    List<VirtualNode> selectRecycledSubtreesForUpdate(
        @Param("rootIds") Collection<Long> rootIds,
        @Param("targetParentId") Long targetParentId
    );

    /**
     * 将处于 {@code RECYCLED} 状态的虚拟节点还原为 {@code ACTIVE}，清空回收元信息并更新父节点与完整逻辑路径
     *
     * @param id          虚拟节点主键 ID
     * @param parentId    还原后的父节点 ID（{@code 0} 表示逻辑根目录）
     * @param logicalPath 还原后重新计算的完整逻辑路径
     * @param updatedAt   更新时间
     * @return 受影响行数（非回收态或不存在时返回 {@code 0}）
     */
    @Update("UPDATE virtual_node SET parent_id = #{parentId}, logical_path = #{logicalPath}, "
        + "status = 'ACTIVE', original_parent_id = NULL, deleted_at = NULL, updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND status = 'RECYCLED'")
    int markRestored(
        @Param("id") Long id,
        @Param("parentId") Long parentId,
        @Param("logicalPath") String logicalPath,
        @Param("updatedAt") Instant updatedAt
    );

    /**
     * 查询当前虚拟回收站全部顶层条目主键 ID（按主键升序排列）
     *
     * @return 顶层回收节点 ID 列表
     */
    @Select("SELECT id FROM virtual_node WHERE parent_id = 0 AND status = 'RECYCLED' ORDER BY id")
    List<Long> selectTopLevelRecycledIds();

    /**
     * 无锁预发现指定顶层回收节点及其全部 {@code RECYCLED} 后代关联的物理文件对象 ID（按主键升序去重），
     * 供阶段 1 按全局锁序提前锁定 {@code storage_source} 与 {@code file_object}
     *
     * @param rootIds 顶层回收节点 ID 集合（调用方须确保非空）
     * @return 去重且按主键升序排列的物理文件对象 ID 列表
     */
    @Select("<script>"
        + "WITH RECURSIVE down_recycled AS ("
        + "SELECT id, node_type, file_object_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node WHERE status = 'RECYCLED' AND parent_id = 0 AND id IN "
        + "<foreach collection='rootIds' item='rootId' open='(' separator=',' close=')'>#{rootId}</foreach> "
        + "UNION ALL "
        + "SELECT c.id, c.node_type, c.file_object_id, d.depth + 1, d.visited || c.id "
        + "FROM virtual_node c INNER JOIN down_recycled d ON c.parent_id = d.id "
        + "WHERE d.node_type = 'DIR' AND c.status = 'RECYCLED' "
        + "AND d.depth &lt; 1024 AND NOT (c.id = ANY(d.visited))"
        + ") "
        + "SELECT DISTINCT file_object_id FROM down_recycled WHERE file_object_id IS NOT NULL ORDER BY file_object_id"
        + "</script>")
    List<Long> selectRecycledSubtreeFileObjectIds(@Param("rootIds") Collection<Long> rootIds);

    /**
     * 无锁预发现指定顶层回收节点及其全部 {@code RECYCLED} 后代关联的物理文件对象 ID（保留重复项以统计共享引用扣减次数）
     *
     * @param rootIds 顶层回收节点 ID 集合（调用方须确保非空）
     * @return 按主键升序排列且保留重复项的物理文件对象 ID 列表
     */
    @Select("<script>"
        + "WITH RECURSIVE down_recycled AS ("
        + "SELECT id, node_type, file_object_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node WHERE status = 'RECYCLED' AND parent_id = 0 AND id IN "
        + "<foreach collection='rootIds' item='rootId' open='(' separator=',' close=')'>#{rootId}</foreach> "
        + "UNION ALL "
        + "SELECT c.id, c.node_type, c.file_object_id, d.depth + 1, d.visited || c.id "
        + "FROM virtual_node c INNER JOIN down_recycled d ON c.parent_id = d.id "
        + "WHERE d.node_type = 'DIR' AND c.status = 'RECYCLED' "
        + "AND d.depth &lt; 1024 AND NOT (c.id = ANY(d.visited))"
        + ") "
        + "SELECT file_object_id FROM down_recycled WHERE file_object_id IS NOT NULL ORDER BY file_object_id"
        + "</script>")
    List<Long> selectRecycledSubtreeFileObjectIdsAll(@Param("rootIds") Collection<Long> rootIds);

    /**
     * 递归查询指定根节点集合下的全部 {@code RECYCLED} 后代节点 ID（不含根节点自身，含深度上限与环检测）
     *
     * @param rootIds 起始根节点 ID 集合（调用方须确保非空）
     * @return 按主键升序排列的回收态后代节点 ID 列表
     */
    @Select("<script>"
        + "WITH RECURSIVE down_tree AS ("
        + "SELECT id, parent_id, 0 AS depth, ARRAY[id] AS visited "
        + "FROM virtual_node "
        + "WHERE status = 'RECYCLED' AND id IN "
        + "<foreach collection='rootIds' item='rootId' open='(' separator=',' close=')'>#{rootId}</foreach> "
        + "UNION ALL "
        + "SELECT ch.id, ch.parent_id, d.depth + 1, d.visited || ch.id "
        + "FROM virtual_node ch "
        + "INNER JOIN down_tree d ON ch.parent_id = d.id "
        + "WHERE ch.status = 'RECYCLED' AND d.depth &lt; 1024 AND NOT (ch.id = ANY(d.visited))"
        + ") "
        + "SELECT DISTINCT id FROM down_tree WHERE depth &gt; 0 ORDER BY id"
        + "</script>")
    List<Long> selectRecycledDescendantIds(@Param("rootIds") Collection<Long> rootIds);

    /**
     * 批量查询指定父目录集合下全部 {@code ACTIVE} 子节点的主键、父节点 ID 与名称（供回滚重名预判复用）
     *
     * @param parentIds 父目录节点 ID 集合（调用方须确保非空）
     * @return 仅包含 {@code id}、{@code parentId} 与 {@code name} 的活跃子节点列表
     */
    @Select("<script>"
        + "SELECT id, parent_id, name FROM virtual_node "
        + "WHERE status = 'ACTIVE' AND parent_id IN "
        + "<foreach collection='parentIds' item='pid' open='(' separator=',' close=')'>#{pid}</foreach>"
        + "</script>")
    List<VirtualNode> selectActiveIdParentNameByParentIds(@Param("parentIds") Collection<Long> parentIds);

    /**
     * 将处于 {@code RECYCLED} 状态的虚拟节点标记为终态 {@code PURGED} 并解绑物理文件对象引用
     *
     * @param id        虚拟节点主键 ID
     * @param updatedAt 更新时间
     * @return 受影响行数（非回收态或不存在时返回 {@code 0}）
     */
    @Update("UPDATE virtual_node SET status = 'PURGED', file_object_id = NULL, updated_at = #{updatedAt} "
        + "WHERE id = #{id} AND status = 'RECYCLED'")
    int markPurged(@Param("id") Long id, @Param("updatedAt") Instant updatedAt);
}
