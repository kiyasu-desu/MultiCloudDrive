package com.multiclouddrive.throttle.model;

import com.multiclouddrive.storage.model.StorageType;

import java.util.Objects;

/**
 * 单次数据流传输的限流上下文
 *
 * @param direction  传输方向，不能为空
 * @param priority   传输优先级，不能为空
 * @param sourceType 目标存储源类型，不能为空
 * @param sourceId   目标存储源主键 ID，允许为空（如未绑定具体存储源的场景）
 */
public record TransferContext(
        TransferDirection direction,
        TransferPriority priority,
        StorageType sourceType,
        Long sourceId
) {

    /**
     * 紧凑构造器，校验必选上下文属性非空
     */
    public TransferContext {
        Objects.requireNonNull(direction, "传输方向不能为空");
        Objects.requireNonNull(priority, "传输优先级不能为空");
        Objects.requireNonNull(sourceType, "存储源类型不能为空");
    }

    /**
     * 构造不可变的传输限流上下文
     *
     * @param direction  传输方向
     * @param priority   传输优先级
     * @param sourceType 存储源类型
     * @param sourceId   存储源主键 ID，允许为 {@code null}
     * @return 传输上下文实例
     */
    public static TransferContext of(
            TransferDirection direction,
            TransferPriority priority,
            StorageType sourceType,
            Long sourceId
    ) {
        return new TransferContext(direction, priority, sourceType, sourceId);
    }
}
