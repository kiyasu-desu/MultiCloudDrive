package com.multiclouddrive.recycle.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.recycle.dto.RecycleItemResponse;
import com.multiclouddrive.recycle.dto.RecycleListResponse;
import com.multiclouddrive.recycle.model.RecycledNodeProjection;
import com.multiclouddrive.recycle.service.RecycleQueryService;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 虚拟回收站列表浏览、筛选排序与空间汇总查询服务实现
 */
@Service
@RequiredArgsConstructor
public class RecycleQueryServiceImpl implements RecycleQueryService {

    /**
     * 按删除时间排序字段标识
     */
    private static final String SORT_BY_DELETED_AT = "deletedAt";

    /**
     * 按节点名称排序字段标识
     */
    private static final String SORT_BY_NAME = "name";

    /**
     * 按总字节大小排序字段标识
     */
    private static final String SORT_BY_SIZE = "size";

    /**
     * 升序排序方向标识
     */
    private static final String SORT_ORDER_ASC = "asc";

    /**
     * 降序排序方向标识
     */
    private static final String SORT_ORDER_DESC = "desc";

    /**
     * 虚拟节点表 Mapper
     */
    private final VirtualNodeMapper virtualNodeMapper;

    @Override
    public RecycleListResponse listRecycled(String keyword, VirtualNodeType nodeType, String sortBy, String sortOrder) {
        String normalizedSortBy = normalizeSortBy(sortBy);
        boolean descending = isDescendingOrder(sortOrder);
        String normalizedKeyword = normalizeKeyword(keyword);

        List<RecycledNodeProjection> allTopNodes = virtualNodeMapper.selectTopLevelRecycledWithStats();
        if (allTopNodes == null || allTopNodes.isEmpty()) {
            return RecycleListResponse.empty();
        }

        int dirCount = 0;
        int fileCount = 0;
        long totalBytes = 0L;
        List<RecycledNodeProjection> matched = new ArrayList<>(allTopNodes.size());
        for (RecycledNodeProjection node : allTopNodes) {
            if (node == null) {
                continue;
            }
            if (node.getNodeType() == VirtualNodeType.DIR) {
                dirCount++;
            } else if (node.getNodeType() == VirtualNodeType.FILE) {
                fileCount++;
            }
            totalBytes += node.getTotalSize() != null ? node.getTotalSize() : 0L;
            if (matchesFilter(node, normalizedKeyword, nodeType)) {
                matched.add(node);
            }
        }

        matched.sort(buildComparator(normalizedSortBy, descending));
        List<RecycleItemResponse> items = new ArrayList<>(matched.size());
        for (RecycledNodeProjection projection : matched) {
            items.add(RecycleItemResponse.from(projection));
        }
        return new RecycleListResponse(dirCount + fileCount, dirCount, fileCount, totalBytes, items.size(), items);
    }

    private String normalizeSortBy(String sortBy) {
        if (sortBy == null || sortBy.isBlank()) {
            return SORT_BY_DELETED_AT;
        }
        String trimmed = sortBy.trim();
        if (SORT_BY_DELETED_AT.equalsIgnoreCase(trimmed)) {
            return SORT_BY_DELETED_AT;
        }
        if (SORT_BY_NAME.equalsIgnoreCase(trimmed)) {
            return SORT_BY_NAME;
        }
        if (SORT_BY_SIZE.equalsIgnoreCase(trimmed)) {
            return SORT_BY_SIZE;
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的排序字段，仅支持 deletedAt、name 或 size");
    }

    private boolean isDescendingOrder(String sortOrder) {
        if (sortOrder == null || sortOrder.isBlank()) {
            return true;
        }
        String trimmed = sortOrder.trim();
        if (SORT_ORDER_DESC.equalsIgnoreCase(trimmed)) {
            return true;
        }
        if (SORT_ORDER_ASC.equalsIgnoreCase(trimmed)) {
            return false;
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的排序方向，仅支持 desc 或 asc");
    }

    private String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        return keyword.trim().toLowerCase(Locale.ROOT);
    }

    private boolean matchesFilter(RecycledNodeProjection node, String normalizedKeyword, VirtualNodeType nodeType) {
        if (nodeType != null && node.getNodeType() != nodeType) {
            return false;
        }
        if (normalizedKeyword == null) {
            return true;
        }
        String name = node.getName();
        if (name != null && name.toLowerCase(Locale.ROOT).contains(normalizedKeyword)) {
            return true;
        }
        String path = node.getLogicalPath();
        return path != null && path.toLowerCase(Locale.ROOT).contains(normalizedKeyword);
    }

    private Comparator<RecycledNodeProjection> buildComparator(String sortBy, boolean descending) {
        return (left, right) -> {
            int primary = switch (sortBy) {
                case SORT_BY_NAME -> compareByName(left, right, descending);
                case SORT_BY_SIZE -> compareBySize(left, right, descending);
                default -> compareByDeletedAt(left, right, descending);
            };
            if (primary != 0) {
                return primary;
            }
            int timeCmp = compareByDeletedAt(left, right, true);
            if (timeCmp != 0) {
                return timeCmp;
            }
            int nameCmp = compareByName(left, right, false);
            if (nameCmp != 0) {
                return nameCmp;
            }
            return compareIdsDesc(left.getId(), right.getId());
        };
    }

    private int compareByDeletedAt(RecycledNodeProjection left, RecycledNodeProjection right, boolean descending) {
        Instant leftTime = left.getDeletedAt();
        Instant rightTime = right.getDeletedAt();
        if (leftTime == null && rightTime == null) {
            return 0;
        }
        // 无论升序或降序，缺失时间戳的记录均统一置于末尾
        if (leftTime == null) {
            return 1;
        }
        if (rightTime == null) {
            return -1;
        }
        int cmp = leftTime.compareTo(rightTime);
        return descending ? -cmp : cmp;
    }

    private int compareByName(RecycledNodeProjection left, RecycledNodeProjection right, boolean descending) {
        String leftName = left.getName() != null ? left.getName() : "";
        String rightName = right.getName() != null ? right.getName() : "";
        int cmp = String.CASE_INSENSITIVE_ORDER.compare(leftName, rightName);
        if (cmp == 0) {
            cmp = leftName.compareTo(rightName);
        }
        return descending ? -cmp : cmp;
    }

    private int compareBySize(RecycledNodeProjection left, RecycledNodeProjection right, boolean descending) {
        long leftSize = left.getTotalSize() != null ? left.getTotalSize() : 0L;
        long rightSize = right.getTotalSize() != null ? right.getTotalSize() : 0L;
        int cmp = Long.compare(leftSize, rightSize);
        return descending ? -cmp : cmp;
    }

    private int compareIdsDesc(Long leftId, Long rightId) {
        if (leftId == null && rightId == null) {
            return 0;
        }
        if (leftId == null) {
            return 1;
        }
        if (rightId == null) {
            return -1;
        }
        return Long.compare(rightId, leftId);
    }
}
