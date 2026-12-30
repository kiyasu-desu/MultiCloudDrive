package com.multiclouddrive.dedup.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.dto.DedupGroupItemResponse;
import com.multiclouddrive.dedup.dto.DedupGroupPageResponse;
import com.multiclouddrive.dedup.dto.DedupGroupPageResponse.TaskGroupSummary;
import com.multiclouddrive.dedup.dto.DedupGroupResponse;
import com.multiclouddrive.dedup.dto.DedupTaskResponse;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper.GroupPageRow;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper.TaskSummaryRow;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupGroupMemberProjection;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.service.DedupGroupQueryService;
import com.multiclouddrive.dedup.support.DedupRecommendationPolicy;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 重复文件冗余簇两段式分页查询与实时状态/空间聚合服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DedupGroupQueryServiceImpl implements DedupGroupQueryService {

    /**
     * 合法主键 ID 最小值
     */
    private static final long MIN_VALID_ID = 1L;

    /**
     * 默认页码
     */
    private static final int DEFAULT_PAGE = 1;

    /**
     * 最小页码
     */
    private static final int MIN_PAGE = 1;

    /**
     * 默认每页条数
     */
    private static final int DEFAULT_PAGE_SIZE = 10;

    /**
     * 最小每页条数
     */
    private static final int MIN_PAGE_SIZE = 1;

    /**
     * 最大每页条数
     */
    private static final int MAX_PAGE_SIZE = 50;

    /**
     * 状态筛选：全部
     */
    private static final String STATUS_ALL = "ALL";

    /**
     * 状态筛选/派生：待处理（活跃副本数 ≥ 2）
     */
    private static final String STATUS_PENDING = "PENDING";

    /**
     * 状态筛选/派生：已解决（活跃副本数 ≤ 1）
     */
    private static final String STATUS_RESOLVED = "RESOLVED";

    /**
     * 排序字段：实时剩余可释放空间
     */
    private static final String SORT_BY_RECLAIMABLE_BYTES = "reclaimableBytes";

    /**
     * 排序字段：单文件字节大小
     */
    private static final String SORT_BY_FILE_SIZE = "fileSize";

    /**
     * 排序字段：活跃副本数量
     */
    private static final String SORT_BY_FILE_COUNT = "fileCount";

    /**
     * 排序方向：降序
     */
    private static final String SORT_ORDER_DESC = "desc";

    /**
     * 排序方向：升序
     */
    private static final String SORT_ORDER_ASC = "asc";

    /**
     * 判定冗余簇仍为待处理的最小活跃副本数量
     */
    private static final int PENDING_ACTIVE_THRESHOLD = 2;

    /**
     * 查重任务表 Mapper
     */
    private final DedupTaskMapper dedupTaskMapper;

    /**
     * 冗余簇表 Mapper
     */
    private final DedupGroupMapper dedupGroupMapper;

    /**
     * 冗余簇成员表 Mapper
     */
    private final DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 存储源表 Mapper
     */
    private final StorageSourceMapper storageSourceMapper;

    @Override
    public DedupGroupPageResponse listGroups(QueryParams params) {
        if (params == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "查询参数不能为空");
        }
        int page = resolvePage(params.page());
        int pageSize = resolvePageSize(params.pageSize());
        validateOptionalId(params.taskId(), "查重任务 ID 非法");
        validateOptionalId(params.storageSourceId(), "存储源 ID 非法");
        String status = normalizeStatus(params.status());
        String sortKey = resolveSortKey(params.sortBy(), params.sortOrder());
        String keywordPattern = buildKeywordPattern(params.keyword());

        DedupTask task = resolveTargetTask(params.taskId());
        if (task == null) {
            return DedupGroupPageResponse.empty(page, pageSize);
        }
        DedupTaskResponse taskResponse = DedupTaskResponse.from(task, resolveSourceName(task.getScopeSourceId()));
        TaskGroupSummary summary = toSummary(dedupGroupMapper.selectTaskGroupSummary(task.getId()));

        long total = dedupGroupMapper.countGroups(task.getId(), keywordPattern, params.storageSourceId(), status);
        long offset = (long) (page - 1) * pageSize;
        if (total == 0L || offset >= total) {
            return new DedupGroupPageResponse(taskResponse, summary, page, pageSize, total, List.of());
        }

        List<GroupPageRow> pageRows = dedupGroupMapper.selectGroupPage(
            task.getId(), keywordPattern, params.storageSourceId(), status, sortKey, pageSize, offset
        );
        if (pageRows == null || pageRows.isEmpty()) {
            return new DedupGroupPageResponse(taskResponse, summary, page, pageSize, total, List.of());
        }

        List<Long> groupIds = new ArrayList<>(pageRows.size());
        for (GroupPageRow row : pageRows) {
            groupIds.add(row.getId());
        }
        Map<Long, List<DedupGroupMemberProjection>> membersByGroupId = groupMembersByGroupId(
            dedupGroupItemMapper.selectMembersByGroupIds(groupIds)
        );
        List<DedupGroupResponse> items = new ArrayList<>(pageRows.size());
        for (GroupPageRow row : pageRows) {
            items.add(buildGroupResponse(row, membersByGroupId.getOrDefault(row.getId(), List.of())));
        }
        log.debug("分页查询冗余簇: taskId={}, page={}, pageSize={}, total={}, returned={}",
            task.getId(), page, pageSize, total, items.size());
        return new DedupGroupPageResponse(taskResponse, summary, page, pageSize, total, items);
    }

    private DedupTask resolveTargetTask(Long taskId) {
        if (taskId == null) {
            return dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED);
        }
        DedupTask task = dedupTaskMapper.selectById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "查重任务不存在");
        }
        return task;
    }

    private String resolveSourceName(Long scopeSourceId) {
        if (scopeSourceId == null) {
            return null;
        }
        StorageSource source = storageSourceMapper.selectById(scopeSourceId);
        return source == null ? null : source.getName();
    }

    private TaskGroupSummary toSummary(TaskSummaryRow row) {
        if (row == null) {
            return TaskGroupSummary.empty();
        }
        return new TaskGroupSummary(
            row.getTotalGroups() != null ? row.getTotalGroups() : 0,
            row.getPendingGroups() != null ? row.getPendingGroups() : 0,
            row.getResolvedGroups() != null ? row.getResolvedGroups() : 0,
            row.getInitialReclaimableBytes() != null ? row.getInitialReclaimableBytes() : 0L,
            row.getRemainingReclaimableBytes() != null ? row.getRemainingReclaimableBytes() : 0L
        );
    }

    private Map<Long, List<DedupGroupMemberProjection>> groupMembersByGroupId(
        List<DedupGroupMemberProjection> members
    ) {
        if (members == null || members.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<DedupGroupMemberProjection>> grouped = new LinkedHashMap<>();
        for (DedupGroupMemberProjection member : members) {
            if (member == null || member.getGroupId() == null) {
                continue;
            }
            grouped.computeIfAbsent(member.getGroupId(), key -> new ArrayList<>()).add(member);
        }
        return grouped;
    }

    private DedupGroupResponse buildGroupResponse(GroupPageRow row, List<DedupGroupMemberProjection> members) {
        long fileSize = row.getFileSize() != null ? row.getFileSize() : 0L;
        int activeFileCount = 0;
        List<Long> activeObjectIds = new ArrayList<>(members.size());
        List<DedupGroupItemResponse> itemResponses = new ArrayList<>(members.size());
        for (DedupGroupMemberProjection member : members) {
            if (member.getNodeStatus() == VirtualNodeStatus.ACTIVE) {
                activeFileCount++;
                activeObjectIds.add(member.getFileObjectId());
            }
            itemResponses.add(DedupGroupItemResponse.from(member));
        }
        long remainingReclaimableBytes = DedupRecommendationPolicy.calculateReclaimableBytes(fileSize, activeObjectIds);
        String groupStatus = activeFileCount >= PENDING_ACTIVE_THRESHOLD ? STATUS_PENDING : STATUS_RESOLVED;
        return new DedupGroupResponse(
            row.getId(),
            row.getTaskId(),
            row.getMatchType(),
            row.getFingerprint(),
            fileSize,
            row.getFileCount() != null ? row.getFileCount() : 0,
            activeFileCount,
            row.getReclaimableBytes() != null ? row.getReclaimableBytes() : 0L,
            remainingReclaimableBytes,
            groupStatus,
            itemResponses
        );
    }

    private int resolvePage(Integer page) {
        int resolved = page == null ? DEFAULT_PAGE : page;
        if (resolved < MIN_PAGE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "页码必须大于或等于 1");
        }
        return resolved;
    }

    private int resolvePageSize(Integer pageSize) {
        int resolved = pageSize == null ? DEFAULT_PAGE_SIZE : pageSize;
        if (resolved < MIN_PAGE_SIZE || resolved > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "每页条数必须在 1 到 50 之间");
        }
        return resolved;
    }

    private void validateOptionalId(Long id, String message) {
        if (id != null && id < MIN_VALID_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, message);
        }
    }

    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return STATUS_ALL;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!STATUS_ALL.equals(normalized)
            && !STATUS_PENDING.equals(normalized)
            && !STATUS_RESOLVED.equals(normalized)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "状态筛选仅支持 ALL、PENDING 或 RESOLVED");
        }
        return normalized;
    }

    private String resolveSortKey(String sortBy, String sortOrder) {
        String resolvedField = (sortBy == null || sortBy.isBlank()) ? SORT_BY_RECLAIMABLE_BYTES : sortBy.trim();
        String fieldKey = switch (resolvedField) {
            case SORT_BY_RECLAIMABLE_BYTES -> "RECLAIMABLE_BYTES";
            case SORT_BY_FILE_SIZE -> "FILE_SIZE";
            case SORT_BY_FILE_COUNT -> "FILE_COUNT";
            default -> throw new BusinessException(
                ErrorCode.BAD_REQUEST, "排序字段仅支持 reclaimableBytes、fileSize 或 fileCount"
            );
        };
        String resolvedOrder = (sortOrder == null || sortOrder.isBlank())
            ? SORT_ORDER_DESC
            : sortOrder.trim().toLowerCase(Locale.ROOT);
        if (!SORT_ORDER_DESC.equals(resolvedOrder) && !SORT_ORDER_ASC.equals(resolvedOrder)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "排序方向仅支持 desc 或 asc");
        }
        return fieldKey + "_" + resolvedOrder.toUpperCase(Locale.ROOT);
    }

    private String buildKeywordPattern(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String escaped = keyword.trim()
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
