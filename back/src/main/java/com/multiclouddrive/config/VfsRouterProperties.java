package com.multiclouddrive.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 智能写入路由评分配置属性
 */
@Data
@Validated
@ConfigurationProperties(prefix = "mcd.vfs.router")
public class VfsRouterProperties {

    /**
     * 默认剩余容量比例权重（w1）
     */
    public static final double DEFAULT_CAPACITY_WEIGHT = 0.5d;

    /**
     * 默认优先级权重项权重（w2）
     */
    public static final double DEFAULT_PRIORITY_WEIGHT = 0.3d;

    /**
     * 默认延迟健康项权重（w3）
     */
    public static final double DEFAULT_LATENCY_WEIGHT = 0.2d;

    /**
     * 默认延迟归一化基准值（毫秒）
     */
    public static final int DEFAULT_LATENCY_BASELINE_MS = 2_000;

    /**
     * 允许配置的最小延迟归一化基准值（毫秒）
     */
    public static final int MIN_LATENCY_BASELINE_MS = 100;

    /**
     * 探活延迟缺失时参与路由评分的默认回退延迟（毫秒）
     */
    public static final int DEFAULT_FALLBACK_LATENCY_MS = 500;

    /**
     * 允许配置的最小默认回退延迟（毫秒）
     */
    public static final int MIN_FALLBACK_LATENCY_MS = 0;

    /**
     * 总容量未上报或未配置逻辑配额时的默认中性容量比例
     */
    public static final double DEFAULT_UNKNOWN_CAPACITY_RATIO = 0.5d;

    /**
     * 归一化比例与权重的最小值字面量
     */
    private static final String MIN_UNIT_RATIO = "0.0";

    /**
     * 归一化比例与权重的最大值字面量
     */
    private static final String MAX_UNIT_RATIO = "1.0";

    /**
     * 三项路由权重的期望总和
     */
    private static final double EXPECTED_WEIGHT_SUM = 1.0d;

    /**
     * 权重求和浮点误差容忍阈值
     */
    private static final double WEIGHT_SUM_TOLERANCE = 1e-6d;

    /**
     * 剩余容量比例权重（w1）
     */
    @NotNull(message = "容量权重不能为空")
    @DecimalMin(value = MIN_UNIT_RATIO, message = "容量权重不能小于 0.0")
    @DecimalMax(value = MAX_UNIT_RATIO, message = "容量权重不能大于 1.0")
    private Double capacityWeight = DEFAULT_CAPACITY_WEIGHT;

    /**
     * 节点优先级权重（w2）
     */
    @NotNull(message = "优先级权重不能为空")
    @DecimalMin(value = MIN_UNIT_RATIO, message = "优先级权重不能小于 0.0")
    @DecimalMax(value = MAX_UNIT_RATIO, message = "优先级权重不能大于 1.0")
    private Double priorityWeight = DEFAULT_PRIORITY_WEIGHT;

    /**
     * 节点延迟权重（w3）
     */
    @NotNull(message = "延迟权重不能为空")
    @DecimalMin(value = MIN_UNIT_RATIO, message = "延迟权重不能小于 0.0")
    @DecimalMax(value = MAX_UNIT_RATIO, message = "延迟权重不能大于 1.0")
    private Double latencyWeight = DEFAULT_LATENCY_WEIGHT;

    /**
     * 延迟归一化基准阈值（毫秒），达到或超过该值时延迟得分为 0
     */
    @NotNull(message = "延迟归一化基准值不能为空")
    @Min(value = MIN_LATENCY_BASELINE_MS, message = "延迟归一化基准值不能小于 100 毫秒")
    private Integer latencyBaselineMs = DEFAULT_LATENCY_BASELINE_MS;

    /**
     * 节点尚未记录探活延迟时使用的默认延迟（毫秒）
     */
    @NotNull(message = "默认回退延迟不能为空")
    @Min(value = MIN_FALLBACK_LATENCY_MS, message = "默认回退延迟不能小于 0 毫秒")
    private Integer defaultLatencyMs = DEFAULT_FALLBACK_LATENCY_MS;

    /**
     * 未配置总容量配额时的中性剩余容量比例
     */
    @NotNull(message = "未知容量中性比例不能为空")
    @DecimalMin(value = MIN_UNIT_RATIO, message = "未知容量中性比例不能小于 0.0")
    @DecimalMax(value = MAX_UNIT_RATIO, message = "未知容量中性比例不能大于 1.0")
    private Double unknownCapacityRatio = DEFAULT_UNKNOWN_CAPACITY_RATIO;

    /**
     * 校验容量、优先级与延迟三项路由权重之和是否等于 {@code 1.0}
     *
     * @return 当任一权重为空（交由 {@code @NotNull} 单独报错）或权重之和在容差内等于 {@code 1.0} 时返回 {@code true}
     */
    @AssertTrue(message = "路由评分三项权重之和必须等于 1.0")
    public boolean isWeightSumValid() {
        if (capacityWeight == null || priorityWeight == null || latencyWeight == null) {
            return true;
        }
        double sum = capacityWeight + priorityWeight + latencyWeight;
        return Math.abs(sum - EXPECTED_WEIGHT_SUM) <= WEIGHT_SUM_TOLERANCE;
    }
}
