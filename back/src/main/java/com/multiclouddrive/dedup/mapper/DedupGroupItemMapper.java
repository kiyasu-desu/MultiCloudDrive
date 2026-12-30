package com.multiclouddrive.dedup.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.model.DedupGroupMemberProjection;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/**
 * 冗余簇成员明细表 {@code dedup_group_item} Mapper 接口
 */
@Mapper
public interface DedupGroupItemMapper extends BaseMapper<DedupGroupItem> {

    /**
     * 单条多行 {@code INSERT} 最大分片行数
     */
    int INSERT_BATCH_CHUNK_SIZE = 500;

    /**
     * 批量状态更新与回滚复位锁行查询单批最大绑定 ID 数（远低于 PostgreSQL 参数上限）
     */
    int UPDATE_BATCH_CHUNK_SIZE = 1000;

    /**
     * 批量插入单分片冗余簇成员记录
     *
     * @param items 非空成员明细集合
     * @return 受影响行数
     */
    @Insert("<script>"
        + "INSERT INTO dedup_group_item (group_id, virtual_node_id, is_recommended, action_status) VALUES "
        + "<foreach collection='items' item='item' separator=','>"
        + "(#{item.groupId}, #{item.virtualNodeId}, #{item.recommended}, #{item.actionStatus})"
        + "</foreach>"
        + "</script>")
    int insertBatchChunk(@Param("items") Collection<DedupGroupItem> items);

    /**
     * 按分片批量插入冗余簇成员明细记录
     *
     * @param items 待插入成员明细集合
     * @return 累计插入行数；集合为空时返回 {@code 0}
     * @throws IllegalArgumentException 集合中包含 {@code null} 元素时抛出
     */
    default int insertBatch(Collection<DedupGroupItem> items) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        List<DedupGroupItem> list = new ArrayList<>(items.size());
        for (DedupGroupItem item : items) {
            if (item == null) {
                throw new IllegalArgumentException("批量插入的冗余簇成员不能为空");
            }
            list.add(item);
        }
        int totalInserted = 0;
        for (int i = 0; i < list.size(); i += INSERT_BATCH_CHUNK_SIZE) {
            int end = Math.min(list.size(), i + INSERT_BATCH_CHUNK_SIZE);
            totalInserted += insertBatchChunk(list.subList(i, end));
        }
        return totalInserted;
    }

    /**
     * 按冗余簇 ID 查询全部成员明细（推荐保留项优先、主键升序）
     *
     * @param groupId 冗余簇 ID
     * @return 成员明细列表；簇 ID 为空时返回空列表
     */
    default List<DedupGroupItem> selectByGroupId(Long groupId) {
        if (groupId == null) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DedupGroupItem>()
            .eq(DedupGroupItem::getGroupId, groupId)
            .orderByDesc(DedupGroupItem::getRecommended)
            .orderByAsc(DedupGroupItem::getId));
    }

    /**
     * 按冗余簇 ID 集合批量查询成员明细（按簇 ID 升序、推荐保留项优先、主键升序）
     *
     * @param groupIds 冗余簇 ID 集合
     * @return 成员明细列表；集合为空或 {@code null} 时返回空列表
     */
    default List<DedupGroupItem> selectByGroupIds(Collection<Long> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DedupGroupItem>()
            .in(DedupGroupItem::getGroupId, groupIds)
            .orderByAsc(DedupGroupItem::getGroupId)
            .orderByDesc(DedupGroupItem::getRecommended)
            .orderByAsc(DedupGroupItem::getId));
    }

    /**
     * 按虚拟文件节点 ID 查询其关联的全部冗余簇成员记录
     *
     * @param virtualNodeId 虚拟文件节点 ID
     * @return 按主键升序排列的成员明细列表；节点 ID 为空时返回空列表
     */
    default List<DedupGroupItem> selectByVirtualNodeId(Long virtualNodeId) {
        if (virtualNodeId == null) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DedupGroupItem>()
            .eq(DedupGroupItem::getVirtualNodeId, virtualNodeId)
            .orderByAsc(DedupGroupItem::getId));
    }

    /**
     * 两段式查询第二阶段：按冗余簇 ID 集合单条 {@code IN} 联表查询脱敏成员实时详情
     *
     * @param groupIds 冗余簇 ID 集合
     * @return 按簇 ID 升序、推荐优先、路径升序排列的成员投影列表
     */
    default List<DedupGroupMemberProjection> selectMembersByGroupIds(Collection<Long> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return List.of();
        }
        return selectMembersByGroupIdsInternal(groupIds);
    }

    /**
     * 内部联表 SQL：严禁查询 {@code encrypted_config}、{@code object_key} 与 {@code base_path}
     *
     * @param groupIds 非空冗余簇 ID 集合
     * @return 脱敏成员投影列表
     */
    @Select("<script>"
        + "SELECT dgi.id AS item_id, dgi.group_id, dgi.virtual_node_id, "
        + "dgi.is_recommended AS recommended, dgi.action_status, "
        + "vn.parent_id, vn.name AS file_name, vn.logical_path, vn.status AS node_status, "
        + "vn.created_at AS node_created_at, vn.updated_at AS node_updated_at, "
        + "fo.id AS file_object_id, fo.file_size, fo.mime_type, "
        + "ss.id AS storage_source_id, ss.name AS storage_source_name, "
        + "ss.source_type AS storage_source_type, ss.health_status AS storage_health_status, "
        + "ss.priority_weight AS storage_priority_weight "
        + "FROM dedup_group_item dgi "
        + "INNER JOIN virtual_node vn ON vn.id = dgi.virtual_node_id "
        + "LEFT JOIN file_object fo ON fo.id = vn.file_object_id "
        + "LEFT JOIN storage_source ss ON ss.id = fo.storage_source_id "
        + "WHERE dgi.group_id IN "
        + "<foreach collection='groupIds' item='groupId' open='(' separator=',' close=')'>#{groupId}</foreach> "
        + "ORDER BY dgi.group_id ASC, dgi.is_recommended DESC, vn.logical_path ASC, dgi.id ASC"
        + "</script>")
    List<DedupGroupMemberProjection> selectMembersByGroupIdsInternal(@Param("groupIds") Collection<Long> groupIds);

    /**
     * 按主键升序加排他锁查询指定冗余簇的全部兄弟成员（须在锁定 {@code virtual_node} 之后调用）
     *
     * @param groupIds 冗余簇 ID 集合
     * @return 按主键升序排列并已加 {@code FOR UPDATE} 锁的成员列表；集合为空时返回空列表
     */
    default List<DedupGroupItem> selectByGroupIdsForUpdate(Collection<Long> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return List.of();
        }
        return selectByGroupIdsForUpdateInternal(groupIds);
    }

    /**
     * 内部锁行 SQL：查询受影响簇全部兄弟成员
     *
     * @param groupIds 非空冗余簇 ID 集合
     * @return 已加锁成员列表
     */
    @Select("<script>"
        + "SELECT id, group_id, virtual_node_id, is_recommended, action_status "
        + "FROM dedup_group_item WHERE group_id IN "
        + "<foreach collection='groupIds' item='groupId' open='(' separator=',' close=')'>#{groupId}</foreach> "
        + "ORDER BY id ASC FOR UPDATE"
        + "</script>")
    List<DedupGroupItem> selectByGroupIdsForUpdateInternal(@Param("groupIds") Collection<Long> groupIds);

    /**
     * {@code DEDUP_CLEAN} 快照回滚专用：按主键升序锁定待复位为 {@code PENDING} 的成员 ID
     * <p>仅复位被本批次还原节点对应的 {@code CLEANED} 项及同簇 {@code KEPT} 项，
     * 保留同簇由更早未回滚批次清理的 {@code CLEANED} 项不变
     *
     * @param restoredNodeIds 本批次还原的虚拟文件节点 ID 集合
     * @return 按主键升序排列并已加 {@code FOR UPDATE} 锁的待复位成员主键 ID 列表
     */
    default List<Long> selectItemIdsToResetForUpdate(Collection<Long> restoredNodeIds) {
        if (restoredNodeIds == null || restoredNodeIds.isEmpty()) {
            return List.of();
        }
        TreeSet<Long> uniqueIds = new TreeSet<>();
        for (Long nodeId : restoredNodeIds) {
            if (nodeId != null) {
                uniqueIds.add(nodeId);
            }
        }
        if (uniqueIds.isEmpty()) {
            return List.of();
        }
        if (uniqueIds.size() <= UPDATE_BATCH_CHUNK_SIZE) {
            return selectItemIdsToResetForUpdateInternal(uniqueIds);
        }
        List<Long> idList = new ArrayList<>(uniqueIds);
        TreeSet<Long> lockedItemIds = new TreeSet<>();
        for (int i = 0; i < idList.size(); i += UPDATE_BATCH_CHUNK_SIZE) {
            int end = Math.min(idList.size(), i + UPDATE_BATCH_CHUNK_SIZE);
            List<Long> chunk = selectItemIdsToResetForUpdateInternal(idList.subList(i, end));
            if (chunk != null && !chunk.isEmpty()) {
                lockedItemIds.addAll(chunk);
            }
        }
        return new ArrayList<>(lockedItemIds);
    }

    /**
     * 内部锁行 SQL：定位并锁定需随 {@code DEDUP_CLEAN} 回滚复位的成员 ID
     *
     * @param restoredNodeIds 非空被还原节点 ID 集合
     * @return 已加锁待复位成员主键 ID 列表
     */
    @Select("<script>"
        + "SELECT dgi.id FROM dedup_group_item dgi "
        + "WHERE EXISTS ("
        + "SELECT 1 FROM dedup_group_item ref WHERE ref.group_id = dgi.group_id "
        + "AND ref.virtual_node_id IN "
        + "<foreach collection='restoredNodeIds' item='nodeId' open='(' separator=',' close=')'>#{nodeId}</foreach>"
        + ") "
        + "AND ((dgi.virtual_node_id IN "
        + "<foreach collection='restoredNodeIds' item='nodeId' open='(' separator=',' close=')'>#{nodeId}</foreach> "
        + "AND dgi.action_status = 'CLEANED') "
        + "OR dgi.action_status = 'KEPT') "
        + "ORDER BY dgi.id ASC FOR UPDATE"
        + "</script>")
    List<Long> selectItemIdsToResetForUpdateInternal(@Param("restoredNodeIds") Collection<Long> restoredNodeIds);

    /**
     * 按主键集合批量更新冗余簇成员处置状态
     *
     * @param itemIds      成员主键 ID 集合
     * @param actionStatus 目标处置状态
     * @return 受影响行数；集合或状态为空时返回 {@code 0}
     */
    default int updateActionStatusByIds(Collection<Long> itemIds, DedupItemActionStatus actionStatus) {
        if (itemIds == null || itemIds.isEmpty() || actionStatus == null) {
            return 0;
        }
        TreeSet<Long> uniqueIds = new TreeSet<>();
        for (Long itemId : itemIds) {
            if (itemId != null) {
                uniqueIds.add(itemId);
            }
        }
        if (uniqueIds.isEmpty()) {
            return 0;
        }
        if (uniqueIds.size() <= UPDATE_BATCH_CHUNK_SIZE) {
            return updateActionStatusByIdsInternal(uniqueIds, actionStatus);
        }
        List<Long> idList = new ArrayList<>(uniqueIds);
        int totalUpdated = 0;
        for (int i = 0; i < idList.size(); i += UPDATE_BATCH_CHUNK_SIZE) {
            int end = Math.min(idList.size(), i + UPDATE_BATCH_CHUNK_SIZE);
            totalUpdated += updateActionStatusByIdsInternal(idList.subList(i, end), actionStatus);
        }
        return totalUpdated;
    }

    /**
     * 内部批量状态更新 SQL
     *
     * @param itemIds      非空成员主键 ID 集合
     * @param actionStatus 目标处置状态
     * @return 受影响行数
     */
    @Update("<script>"
        + "UPDATE dedup_group_item SET action_status = #{actionStatus} "
        + "WHERE id IN "
        + "<foreach collection='itemIds' item='itemId' open='(' separator=',' close=')'>#{itemId}</foreach>"
        + "</script>")
    int updateActionStatusByIdsInternal(
        @Param("itemIds") Collection<Long> itemIds,
        @Param("actionStatus") DedupItemActionStatus actionStatus
    );
}
