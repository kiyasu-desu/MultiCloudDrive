package com.multiclouddrive.dedup.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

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
}
