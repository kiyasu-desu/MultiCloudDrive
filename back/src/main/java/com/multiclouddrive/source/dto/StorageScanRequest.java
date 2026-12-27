package com.multiclouddrive.source.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * 存量物理文件扫描纳管请求参数
 *
 * @param prefix           相对基准路径的子目录前缀（为空时扫描全部）
 * @param targetParentId   纳管至逻辑虚拟目录树的目标父目录 ID（为空时挂载至根目录 {@code 0}）
 * @param conflictStrategy 同名有效节点冲突处理策略（为空时默认 {@link ConflictStrategy#AUTO_RENAME}）
 */
public record StorageScanRequest(
    @Size(max = MAX_PREFIX_LENGTH, message = "扫描前缀长度不能超过 512 个字符")
    String prefix,
    @Min(value = ROOT_PARENT_ID, message = "目标父目录 ID 不能小于 0")
    Long targetParentId,
    ConflictStrategy conflictStrategy
) {

    /**
     * 扫描前缀最大允许字符长度
     */
    public static final int MAX_PREFIX_LENGTH = 512;

    /**
     * 逻辑根目录父节点 ID
     */
    public static final long ROOT_PARENT_ID = 0L;

    /**
     * 返回生效的目标父目录 ID（未指定时默认根目录 {@code 0}）
     *
     * @return 目标父目录 ID
     */
    public long effectiveTargetParentId() {
        return targetParentId == null ? ROOT_PARENT_ID : targetParentId;
    }

    /**
     * 返回生效的冲突处理策略（未指定时默认 {@link ConflictStrategy#AUTO_RENAME}）
     *
     * @return 冲突处理策略
     */
    public ConflictStrategy effectiveConflictStrategy() {
        return conflictStrategy == null ? ConflictStrategy.AUTO_RENAME : conflictStrategy;
    }

    /**
     * 同名 {@code ACTIVE} 虚拟节点冲突处理策略
     */
    public enum ConflictStrategy {

        /**
         * 自动追加递增序号重命名（保留文件扩展名）
         */
        AUTO_RENAME,

        /**
         * 跳过冲突项并记录告警
         */
        SKIP
    }
}
