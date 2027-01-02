package com.multiclouddrive.config;

import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.throttle.model.ThrottleMetricsSnapshot;
import com.multiclouddrive.throttle.model.ThrottleMode;
import com.multiclouddrive.throttle.model.ThrottlePolicy;
import com.multiclouddrive.throttle.model.TransferContext;
import com.multiclouddrive.throttle.model.TransferDirection;
import com.multiclouddrive.throttle.model.TransferPriority;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ThrottleProperties} 配置绑定、跨字段校验及限流领域模型单元测试
 */
class ThrottlePropertiesTest {

    /**
     * 预期默认安静模式上行限速（512 KiB/s）
     */
    private static final long EXPECTED_DEFAULT_QUIET_UPLOAD = 524_288L;

    /**
     * 预期默认安静模式下行限速（2 MiB/s）
     */
    private static final long EXPECTED_DEFAULT_QUIET_DOWNLOAD = 2_097_152L;

    /**
     * 预期默认最小限速下界（16 KiB/s）
     */
    private static final long EXPECTED_DEFAULT_MIN_LIMIT = 16_384L;

    /**
     * 预期默认最大限速上界（1 GiB/s）
     */
    private static final long EXPECTED_DEFAULT_MAX_LIMIT = 1_073_741_824L;

    /**
     * 预期默认切片窗口时长（毫秒）
     */
    private static final int EXPECTED_DEFAULT_SLICE_WINDOW_MS = 100;

    /**
     * 预期默认突发窗口时长（毫秒）
     */
    private static final int EXPECTED_DEFAULT_BURST_WINDOW_MS = 250;

    /**
     * 预期默认最小切片字节数
     */
    private static final int EXPECTED_DEFAULT_MIN_SLICE_BYTES = 4_096;

    /**
     * 测试上下文运行器，加载属性绑定与校验自动配置
     */
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(TestThrottlePropertiesConfig.class);

    /**
     * 验证未显式配置时可正确绑定全部 9 个默认值
     */
    @Test
    void shouldLoadDefaultThrottleProperties() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            ThrottleProperties properties = context.getBean(ThrottleProperties.class);
            assertThat(properties.getDefaultMode()).isEqualTo(ThrottleMode.FULL_SPEED);
            assertThat(properties.getQuietUploadLimitBytesPerSec()).isEqualTo(EXPECTED_DEFAULT_QUIET_UPLOAD);
            assertThat(properties.getQuietDownloadLimitBytesPerSec()).isEqualTo(EXPECTED_DEFAULT_QUIET_DOWNLOAD);
            assertThat(properties.getMinLimitBytesPerSec()).isEqualTo(EXPECTED_DEFAULT_MIN_LIMIT);
            assertThat(properties.getMaxLimitBytesPerSec()).isEqualTo(EXPECTED_DEFAULT_MAX_LIMIT);
            assertThat(properties.getSliceWindowMs()).isEqualTo(EXPECTED_DEFAULT_SLICE_WINDOW_MS);
            assertThat(properties.getBurstWindowMs()).isEqualTo(EXPECTED_DEFAULT_BURST_WINDOW_MS);
            assertThat(properties.getMinSliceBytes()).isEqualTo(EXPECTED_DEFAULT_MIN_SLICE_BYTES);
            assertThat(properties.getApplyToLocal()).isFalse();
        });
    }

    /**
     * 验证合法自定义属性（含 quiet-download-limit-bytes-per-sec=0）可正确绑定
     */
    @Test
    void shouldBindCustomThrottlePropertiesIncludingUnlimitedQuietDownload() {
        contextRunner
                .withPropertyValues(
                        "mcd.throttle.default-mode=QUIET",
                        "mcd.throttle.quiet-upload-limit-bytes-per-sec=131072",
                        "mcd.throttle.quiet-download-limit-bytes-per-sec=0",
                        "mcd.throttle.min-limit-bytes-per-sec=32768",
                        "mcd.throttle.max-limit-bytes-per-sec=104857600",
                        "mcd.throttle.slice-window-ms=50",
                        "mcd.throttle.burst-window-ms=200",
                        "mcd.throttle.min-slice-bytes=4096",
                        "mcd.throttle.apply-to-local=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ThrottleProperties properties = context.getBean(ThrottleProperties.class);
                    assertThat(properties.getDefaultMode()).isEqualTo(ThrottleMode.QUIET);
                    assertThat(properties.getQuietUploadLimitBytesPerSec()).isEqualTo(131_072L);
                    assertThat(properties.getQuietDownloadLimitBytesPerSec()).isZero();
                    assertThat(properties.getMinLimitBytesPerSec()).isEqualTo(32_768L);
                    assertThat(properties.getMaxLimitBytesPerSec()).isEqualTo(104_857_600L);
                    assertThat(properties.getSliceWindowMs()).isEqualTo(50);
                    assertThat(properties.getBurstWindowMs()).isEqualTo(200);
                    assertThat(properties.getMinSliceBytes()).isEqualTo(4_096);
                    assertThat(properties.getApplyToLocal()).isTrue();
                });
    }

    /**
     * 验证最大限速小于最小限速时启动校验失败
     */
    @Test
    void shouldRejectMaxLimitLessThanMinLimit() {
        contextRunner
                .withPropertyValues(
                        "mcd.throttle.min-limit-bytes-per-sec=65536",
                        "mcd.throttle.max-limit-bytes-per-sec=32768"
                )
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 验证安静模式上下行限速非 0 且越界时均触发校验失败
     */
    @Test
    void shouldRejectQuietLimitsOutsideAllowedRange() {
        contextRunner
                .withPropertyValues("mcd.throttle.quiet-upload-limit-bytes-per-sec=1024")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("mcd.throttle.quiet-download-limit-bytes-per-sec=2147483648")
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 验证突发窗口小于切片窗口时启动校验失败
     */
    @Test
    void shouldRejectBurstWindowLessThanSliceWindow() {
        contextRunner
                .withPropertyValues(
                        "mcd.throttle.slice-window-ms=200",
                        "mcd.throttle.burst-window-ms=100"
                )
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 验证最小限速下的突发容量不足以容纳最小切片时启动校验失败
     */
    @Test
    void shouldRejectInsufficientBurstCapacityForMinSlice() {
        contextRunner
                .withPropertyValues(
                        "mcd.throttle.min-limit-bytes-per-sec=8192",
                        "mcd.throttle.burst-window-ms=250",
                        "mcd.throttle.min-slice-bytes=4096"
                )
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 验证 4 个跨字段校验方法在关联字段为 null 时返回 true 且不抛 NullPointerException
     */
    @Test
    void shouldReturnTrueForCrossFieldChecksWhenRelatedFieldsAreNull() {
        ThrottleProperties properties = new ThrottleProperties();
        properties.setMinLimitBytesPerSec(null);
        properties.setMaxLimitBytesPerSec(null);
        properties.setQuietUploadLimitBytesPerSec(null);
        properties.setQuietDownloadLimitBytesPerSec(null);
        properties.setSliceWindowMs(null);
        properties.setBurstWindowMs(null);
        properties.setMinSliceBytes(null);

        assertThat(properties.isLimitRangeValid()).isTrue();
        assertThat(properties.isQuietLimitsValid()).isTrue();
        assertThat(properties.isWindowRangeValid()).isTrue();
        assertThat(properties.isBurstCapacitySufficientForMinSlice()).isTrue();

        ThrottleProperties partialQuiet = new ThrottleProperties();
        partialQuiet.setQuietUploadLimitBytesPerSec(null);
        partialQuiet.setQuietDownloadLimitBytesPerSec(1024L);
        assertThat(partialQuiet.isQuietLimitsValid()).isTrue();

        ThrottleProperties partialBurst = new ThrottleProperties();
        partialBurst.setMinLimitBytesPerSec(8_192L);
        partialBurst.setBurstWindowMs(null);
        assertThat(partialBurst.isBurstCapacitySufficientForMinSlice()).isTrue();
    }

    /**
     * 验证 {@link TransferContext#of} 必选参数非空校验并允许 sourceId 为 null
     */
    @Test
    void shouldValidateTransferContextRequiredFieldsAndAllowNullSourceId() {
        TransferContext context = TransferContext.of(
                TransferDirection.DOWNLOAD,
                TransferPriority.P0_FOREGROUND,
                StorageType.S3,
                null
        );
        assertThat(context.direction()).isEqualTo(TransferDirection.DOWNLOAD);
        assertThat(context.priority()).isEqualTo(TransferPriority.P0_FOREGROUND);
        assertThat(context.sourceType()).isEqualTo(StorageType.S3);
        assertThat(context.sourceId()).isNull();

        assertThatThrownBy(() -> TransferContext.of(
                null, TransferPriority.P1_NORMAL, StorageType.LOCAL, 1L
        )).isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> TransferContext.of(
                TransferDirection.UPLOAD, null, StorageType.LOCAL, 1L
        )).isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> TransferContext.of(
                TransferDirection.UPLOAD, TransferPriority.P2_BACKGROUND, null, 1L
        )).isInstanceOf(NullPointerException.class);
    }

    /**
     * 验证 {@link ThrottlePolicy} 非空与非负校验以及 {@link ThrottleMetricsSnapshot} 校验和 empty() 全零快照
     */
    @Test
    void shouldValidateThrottlePolicyAndMetricsSnapshotInvariants() {
        Instant now = Instant.parse("2027-01-01T00:00:00Z");
        ThrottlePolicy policy = new ThrottlePolicy(
                ThrottleMode.CUSTOM, 1024L, 2048L, 1024L, 2048L, Boolean.FALSE, now
        );
        assertThat(policy.applyToLocal()).isFalse();

        assertThatThrownBy(() -> new ThrottlePolicy(
                null, 0L, 0L, 0L, 0L, Boolean.FALSE, now
        )).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ThrottlePolicy(
                ThrottleMode.FULL_SPEED, 0L, 0L, 0L, 0L, null, now
        )).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ThrottlePolicy(
                ThrottleMode.FULL_SPEED, 0L, 0L, 0L, 0L, Boolean.FALSE, null
        )).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ThrottlePolicy(
                ThrottleMode.CUSTOM, -1L, 0L, 0L, 0L, Boolean.FALSE, now
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottlePolicy(
                ThrottleMode.CUSTOM, 0L, -1L, 0L, 0L, Boolean.FALSE, now
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottlePolicy(
                ThrottleMode.CUSTOM, 0L, 0L, -1L, 0L, Boolean.FALSE, now
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottlePolicy(
                ThrottleMode.CUSTOM, 0L, 0L, 0L, -1L, Boolean.FALSE, now
        )).isInstanceOf(IllegalArgumentException.class);

        ThrottleMetricsSnapshot empty = ThrottleMetricsSnapshot.empty();
        assertThat(empty.uploadBytesPerSec()).isZero();
        assertThat(empty.downloadBytesPerSec()).isZero();
        assertThat(empty.totalUploadBytes()).isZero();
        assertThat(empty.totalDownloadBytes()).isZero();
        assertThat(empty.activeUploadStreams()).isZero();
        assertThat(empty.activeDownloadStreams()).isZero();
        assertThat(empty.totalThrottledWaitMs()).isZero();

        assertThatThrownBy(() -> new ThrottleMetricsSnapshot(-1L, 0L, 0L, 0L, 0, 0, 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottleMetricsSnapshot(0L, -1L, 0L, 0L, 0, 0, 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottleMetricsSnapshot(0L, 0L, -1L, 0L, 0, 0, 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottleMetricsSnapshot(0L, 0L, 0L, -1L, 0, 0, 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottleMetricsSnapshot(0L, 0L, 0L, 0L, -1, 0, 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottleMetricsSnapshot(0L, 0L, 0L, 0L, 0, -1, 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ThrottleMetricsSnapshot(0L, 0L, 0L, 0L, 0, 0, -1L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 仅用于启用 {@link ThrottleProperties} 绑定的测试配置类
     */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ThrottleProperties.class)
    static class TestThrottlePropertiesConfig {
    }
}
