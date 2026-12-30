package com.multiclouddrive.dedup.model;

import java.util.Objects;

/**
 * 查重 L2/L3 物理对象按需哈希加载结果（严格脱敏，不包含 {@code objectKey} 或凭据）
 *
 * @param status          加载状态
 * @param quickHash       可用快速预哈希（加载失败或跳过时可为 {@code null}）
 * @param sha256          可用全量 SHA-256 哈希（未计算或跳过时可为 {@code null}）
 * @param fromCache       是否直接命中数据库已有哈希缓存
 * @param storageSourceId 所属存储源主键 ID
 * @param warningMessage  脱敏告警摘要（成功时为 {@code null}）
 */
public record HashLoadOutcome(
    Status status,
    String quickHash,
    String sha256,
    Boolean fromCache,
    Long storageSourceId,
    String warningMessage
) {

    /**
     * 紧凑构造器，校验状态与缓存标志非空
     */
    public HashLoadOutcome {
        Objects.requireNonNull(status, "哈希加载状态不能为空");
        Objects.requireNonNull(fromCache, "缓存命中标志不能为空");
    }

    /**
     * 判断本次哈希加载是否成功（含缓存命中与远端计算回写）
     *
     * @return 成功返回 {@code true}，否则返回 {@code false}
     */
    public boolean isSuccess() {
        return status == Status.CACHED || status == Status.LOADED;
    }

    /**
     * 构造缓存命中结果（零远端 I/O）
     *
     * @param quickHash       快速预哈希
     * @param sha256          全量 SHA-256 哈希
     * @param storageSourceId 所属存储源 ID
     * @return 不可变缓存命中结果
     */
    public static HashLoadOutcome cached(String quickHash, String sha256, Long storageSourceId) {
        return new HashLoadOutcome(Status.CACHED, quickHash, sha256, Boolean.TRUE, storageSourceId, null);
    }

    /**
     * 构造远端计算并条件回写成功的结果
     *
     * @param quickHash       快速预哈希
     * @param sha256          全量 SHA-256 哈希（大文件 L2 阶段为 {@code null}）
     * @param storageSourceId 所属存储源 ID
     * @return 不可变远端加载成功结果
     */
    public static HashLoadOutcome loaded(String quickHash, String sha256, Long storageSourceId) {
        return new HashLoadOutcome(Status.LOADED, quickHash, sha256, Boolean.FALSE, storageSourceId, null);
    }

    /**
     * 构造跳过或异常隔离结果（告警摘要须已脱敏）
     *
     * @param status          跳过状态枚举（不能为 {@link Status#CACHED} 或 {@link Status#LOADED}）
     * @param storageSourceId 所属存储源 ID
     * @param warningMessage  脱敏告警摘要
     * @return 不可变跳过结果
     */
    public static HashLoadOutcome skipped(Status status, Long storageSourceId, String warningMessage) {
        if (status == Status.CACHED || status == Status.LOADED) {
            throw new IllegalArgumentException("跳过结果不能使用成功状态: " + status);
        }
        return new HashLoadOutcome(status, null, null, Boolean.FALSE, storageSourceId, warningMessage);
    }

    /**
     * 哈希加载状态枚举
     */
    public enum Status {

        /**
         * 直接复用数据库内已有哈希，未发起远端读取
         */
        CACHED,

        /**
         * 已从存储源流式计算并条件回写数据库
         */
        LOADED,

        /**
         * 存储源不存在或处于 {@code OFFLINE}/{@code DISABLED} 状态，未发起远端 I/O
         */
        SKIPPED_SOURCE_UNAVAILABLE,

        /**
         * 同任务内存储源连续 {@code 503} 达熔断阈值，已跳过剩余远端读取
         */
        SKIPPED_CIRCUIT_OPEN,

        /**
         * 远端物理对象不存在（{@code 404}），不降级存储源
         */
        SKIPPED_NOT_FOUND,

        /**
         * 远端物理文件被截断、扩容或同长篡改导致长度或 {@code quick_hash} 不一致，不写脏哈希且不降级存储源
         */
        SKIPPED_CONTENT_DRIFT,

        /**
         * 远端 {@code 503} 不可达、流读取 I/O 异常或配置解析失败
         */
        SKIPPED_REMOTE_ERROR
    }
}
