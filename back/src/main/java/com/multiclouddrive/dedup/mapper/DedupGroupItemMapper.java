package com.multiclouddrive.dedup.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

/**
 * 冗余簇成员明细表 {@code dedup_group_item} Mapper 接口
 */
@Mapper
public interface DedupGroupItemMapper extends BaseMapper<DedupGroupItem> {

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
