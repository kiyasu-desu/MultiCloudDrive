package com.multiclouddrive.throttle.model;

/**
 * 数据传输调度优先级枚举
 */
public enum TransferPriority {

    /**
     * 前台交互高优先级（如在线预览、用户主动上传下载）
     */
    P0_FOREGROUND,

    /**
     * 普通业务优先级
     */
    P1_NORMAL,

    /**
     * 后台任务低优先级（如查重扫描、快照同步等）
     */
    P2_BACKGROUND
}
