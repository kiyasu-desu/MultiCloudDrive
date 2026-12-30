package com.multiclouddrive.dedup.support;

import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.recycle.service.RecycleRestoreService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 监听回收站直连还原同事务领域事件，原子复位关联查重成员的 {@code CLEANED}/{@code KEPT} 状态回 {@code PENDING}
 *
 * <p>监听器在发布方既有事务内同步执行（不额外声明新事务），严格遵守 {@code virtual_node -> dedup_group_item} 全局锁序。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DedupRecycleRestoreListener {

    /**
     * 冗余簇成员表 Mapper
     */
    private final DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 同步响应回收站文件还原事件并复位受影响查重成员状态
     *
     * @param event 回收站批量还原文件节点事件
     */
    @EventListener
    public void onNodesRestored(RecycleRestoreService.NodesRestoredEvent event) {
        if (event == null || event.restoredFileNodeIds() == null || event.restoredFileNodeIds().isEmpty()) {
            return;
        }
        List<Long> resetItemIds = dedupGroupItemMapper.selectItemIdsToResetForUpdate(event.restoredFileNodeIds());
        if (resetItemIds == null || resetItemIds.isEmpty()) {
            return;
        }
        int updated = dedupGroupItemMapper.updateActionStatusByIds(resetItemIds, DedupItemActionStatus.PENDING);
        log.debug("回收站还原联动复位查重成员状态: restoredFiles={}, resetItems={}",
            event.restoredFileNodeIds().size(), updated);
    }
}
