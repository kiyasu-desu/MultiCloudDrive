package com.multiclouddrive.dedup.support;

import com.multiclouddrive.dedup.support.DedupRecommendationPolicy.Candidate;
import com.multiclouddrive.storage.model.HealthStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DedupRecommendationPolicy} 单元测试（覆盖五级推荐全序、路径深度解析与物理对象去重释放空间核算）
 */
class DedupRecommendationPolicyTest {

    /**
     * 基准创建时间
     */
    private static final Instant BASE_TIME = Instant.parse("2026-12-30T08:00:00Z");

    /**
     * 示例文件字节大小（1 KB）
     */
    private static final long ONE_KB = 1024L;

    /**
     * 验证一级排序（存储源健康度）：{@code ONLINE > DEGRADED > UNVERIFIED > OFFLINE == DISABLED > null}
     */
    @Test
    void shouldRankByHealthStatusFirstAndTreatOfflineAndDisabledEqually() {
        Candidate onlineWorstMeta = new Candidate(
            999L, 1L, "/a/b/c/d/file.pdf", BASE_TIME.plusSeconds(100), HealthStatus.ONLINE, 1
        );
        Candidate degradedBestMeta = new Candidate(
            1L, 2L, "/file.pdf", BASE_TIME, HealthStatus.DEGRADED, 100
        );
        Candidate unverified = new Candidate(
            2L, 3L, "/file.pdf", BASE_TIME, HealthStatus.UNVERIFIED, 100
        );
        Candidate offlineLowWeight = new Candidate(
            3L, 4L, "/file.pdf", BASE_TIME, HealthStatus.OFFLINE, 40
        );
        Candidate disabledHighWeight = new Candidate(
            4L, 5L, "/file.pdf", BASE_TIME, HealthStatus.DISABLED, 80
        );
        Candidate unknownHealth = new Candidate(
            5L, 6L, "/file.pdf", BASE_TIME, null, 100
        );

        assertThat(DedupRecommendationPolicy.resolveHealthRank(HealthStatus.OFFLINE))
            .isEqualTo(DedupRecommendationPolicy.resolveHealthRank(HealthStatus.DISABLED));
        assertThat(DedupRecommendationPolicy.resolveHealthRank(HealthStatus.ONLINE))
            .isLessThan(DedupRecommendationPolicy.resolveHealthRank(HealthStatus.DEGRADED))
            .isLessThan(DedupRecommendationPolicy.resolveHealthRank(HealthStatus.UNVERIFIED))
            .isLessThan(DedupRecommendationPolicy.resolveHealthRank(HealthStatus.OFFLINE))
            .isLessThan(DedupRecommendationPolicy.resolveHealthRank(null));

        List<Candidate> sorted = DedupRecommendationPolicy.sortCandidates(List.of(
            unknownHealth, offlineLowWeight, disabledHighWeight, unverified, degradedBestMeta, onlineWorstMeta
        ));

        assertThat(sorted).extracting(Candidate::virtualNodeId)
            .containsExactly(999L, 1L, 2L, 4L, 3L, 5L);
        assertThat(DedupRecommendationPolicy.selectRecommended(sorted))
            .contains(onlineWorstMeta);
    }

    /**
     * 验证二级排序（优先级权重降序）及 {@code null} 权重按默认值 {@code 50} 回退
     */
    @Test
    void shouldRankByPriorityWeightDescendingWithNullDefaultingToFifty() {
        Candidate weight90 = new Candidate(10L, 1L, "/x/y/a.pdf", BASE_TIME, HealthStatus.ONLINE, 90);
        Candidate weight51 = new Candidate(2L, 2L, "/a.pdf", BASE_TIME, HealthStatus.ONLINE, 51);
        Candidate weightNullShallow = new Candidate(3L, 3L, "/a.pdf", BASE_TIME, HealthStatus.ONLINE, null);
        Candidate weight50Deep = new Candidate(1L, 4L, "/bak/a.pdf", BASE_TIME, HealthStatus.ONLINE, 50);
        Candidate weight49 = new Candidate(4L, 5L, "/a.pdf", BASE_TIME, HealthStatus.ONLINE, 49);

        List<Candidate> sorted = DedupRecommendationPolicy.sortCandidates(List.of(
            weight49, weight50Deep, weightNullShallow, weight51, weight90
        ));

        assertThat(sorted).extracting(Candidate::virtualNodeId)
            .containsExactly(10L, 2L, 3L, 1L, 4L);
    }

    /**
     * 验证三级排序（逻辑路径深度浅优先）
     */
    @Test
    void shouldRankByLogicalPathDepthAscendingWhenHealthAndWeightTie() {
        Candidate depth1 = new Candidate(30L, 1L, "/a.pdf", BASE_TIME.plusSeconds(10), HealthStatus.ONLINE, 50);
        Candidate depth2 = new Candidate(20L, 2L, "/bak/a.pdf", BASE_TIME.plusSeconds(5), HealthStatus.ONLINE, 50);
        Candidate depth3 = new Candidate(10L, 3L, "/bak/2025/a.pdf", BASE_TIME, HealthStatus.ONLINE, 50);
        Candidate nullPath = new Candidate(1L, 4L, null, BASE_TIME, HealthStatus.ONLINE, 50);

        List<Candidate> sorted = DedupRecommendationPolicy.sortCandidates(List.of(
            nullPath, depth3, depth2, depth1
        ));

        assertThat(sorted).extracting(Candidate::virtualNodeId)
            .containsExactly(30L, 20L, 10L, 1L);
    }

    /**
     * 参数化验证逻辑路径深度解析边界
     *
     * @param path          待解析逻辑路径
     * @param expectedDepth 预期路径深度
     */
    @ParameterizedTest
    @CsvSource({
        "'/', 0",
        "'/a.pdf', 1",
        "'/bak/a.pdf', 2",
        "'/bak/2025/a.pdf', 3",
        "'/bak/2025/a.pdf/', 3",
        "'//bak//a.pdf', 2",
        "'a.pdf', 1"
    })
    void shouldComputeLogicalPathDepthAccurately(String path, int expectedDepth) {
        assertThat(DedupRecommendationPolicy.computePathDepth(path)).isEqualTo(expectedDepth);
    }

    /**
     * 验证空或空白逻辑路径返回最大深度哨兵值
     *
     * @param path 空或空白路径
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t"})
    void shouldReturnMaxDepthForNullOrBlankPaths(String path) {
        assertThat(DedupRecommendationPolicy.computePathDepth(path)).isEqualTo(Integer.MAX_VALUE);
    }

    /**
     * 验证四级排序（创建时间升序）与五级排序（虚拟节点 ID 升序）及空值排后语义
     */
    @Test
    void shouldTieBreakByCreatedAtThenVirtualNodeIdAscendingWithNullsLast() {
        Candidate earliestId9 = new Candidate(9L, 1L, "/dir/a.pdf", BASE_TIME, HealthStatus.ONLINE, 50);
        Candidate earliestId3 = new Candidate(3L, 2L, "/dir/b.pdf", BASE_TIME, HealthStatus.ONLINE, 50);
        Candidate earliestNullId = new Candidate(null, 3L, "/dir/c.pdf", BASE_TIME, HealthStatus.ONLINE, 50);
        Candidate later = new Candidate(1L, 4L, "/dir/d.pdf", BASE_TIME.plusSeconds(1), HealthStatus.ONLINE, 50);
        Candidate nullTime = new Candidate(0L, 5L, "/dir/e.pdf", null, HealthStatus.ONLINE, 50);

        List<Candidate> sorted = DedupRecommendationPolicy.sortCandidates(List.of(
            nullTime, later, earliestNullId, earliestId9, earliestId3
        ));

        assertThat(sorted).extracting(Candidate::logicalPath)
            .containsExactly("/dir/b.pdf", "/dir/a.pdf", "/dir/c.pdf", "/dir/d.pdf", "/dir/e.pdf");
    }

    /**
     * 验证排序与推荐选择对输入顺序无关、不修改原集合且返回不可变列表
     */
    @Test
    void shouldBeDeterministicAndImmutableAcrossInputOrders() {
        Candidate c1 = new Candidate(1L, 1L, "/a.pdf", BASE_TIME, HealthStatus.ONLINE, 80);
        Candidate c2 = new Candidate(2L, 2L, "/bak/a.pdf", BASE_TIME, HealthStatus.ONLINE, 80);
        Candidate c3 = new Candidate(3L, 3L, "/a.pdf", BASE_TIME, HealthStatus.DEGRADED, 90);
        List<Candidate> original = new ArrayList<>(List.of(c3, c1, c2));
        List<Candidate> snapshot = new ArrayList<>(original);

        List<Candidate> reversed = new ArrayList<>(original);
        Collections.reverse(reversed);

        List<Candidate> sortedFromOriginal = DedupRecommendationPolicy.sortCandidates(original);
        List<Candidate> sortedFromReversed = DedupRecommendationPolicy.sortCandidates(reversed);

        assertThat(sortedFromOriginal).containsExactly(c1, c2, c3);
        assertThat(sortedFromReversed).isEqualTo(sortedFromOriginal);
        assertThat(original).isEqualTo(snapshot);
        assertThatThrownBy(() -> sortedFromOriginal.add(c1))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThat(DedupRecommendationPolicy.selectRecommended(reversed)).isEqualTo(Optional.of(c1));

        assertThat(DedupRecommendationPolicy.sortCandidates(null)).isEmpty();
        assertThat(DedupRecommendationPolicy.sortCandidates(List.of())).isEmpty();
        assertThat(DedupRecommendationPolicy.selectRecommended(null)).isEmpty();
        assertThat(DedupRecommendationPolicy.selectRecommended(List.of())).isEmpty();
    }

    /**
     * 验证按去重物理对象数量核算可释放空间（避免共享物理对象虚增收益）
     */
    @Test
    void shouldCalculateReclaimableBytesByDistinctFileObjectCount() {
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(ONE_KB, List.of(10L, 20L, 30L)))
            .isEqualTo(2 * ONE_KB);
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(ONE_KB, List.of(10L, 10L, 20L)))
            .isEqualTo(ONE_KB);
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(ONE_KB, List.of(10L, 10L, 10L)))
            .isZero();
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(ONE_KB, List.of(10L))).isZero();
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(ONE_KB, List.of())).isZero();
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(ONE_KB, null)).isZero();
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(
            ONE_KB, Arrays.asList(null, null)
        )).isZero();
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytes(0L, List.of(10L, 20L))).isZero();

        List<Candidate> sharedCandidates = List.of(
            new Candidate(1L, 10L, "/a.pdf", BASE_TIME, HealthStatus.ONLINE, 50),
            new Candidate(2L, 10L, "/link-a.pdf", BASE_TIME, HealthStatus.ONLINE, 50),
            new Candidate(3L, 20L, "/copy-a.pdf", BASE_TIME, HealthStatus.ONLINE, 50)
        );
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytesForCandidates(ONE_KB, sharedCandidates))
            .isEqualTo(ONE_KB);
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytesForCandidates(ONE_KB, null))
            .isZero();
        assertThat(DedupRecommendationPolicy.calculateReclaimableBytesForCandidates(ONE_KB, List.of()))
            .isZero();
    }

    /**
     * 验证负数文件大小、包含空候选元素及空间计算溢出会抛出显式异常
     */
    @Test
    void shouldRejectInvalidReclaimableInputsAndOverflow() {
        assertThatThrownBy(() -> DedupRecommendationPolicy.calculateReclaimableBytes(-1L, List.of(1L, 2L)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DedupRecommendationPolicy.calculateReclaimableBytesForCandidates(-1L, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DedupRecommendationPolicy.calculateReclaimableBytes(
            Long.MAX_VALUE, List.of(1L, 2L, 3L)
        )).isInstanceOf(ArithmeticException.class);

        List<Candidate> withNull = Arrays.asList((Candidate) null);
        assertThatThrownBy(() -> DedupRecommendationPolicy.sortCandidates(withNull))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DedupRecommendationPolicy.selectRecommended(withNull))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DedupRecommendationPolicy.calculateReclaimableBytesForCandidates(ONE_KB, withNull))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
