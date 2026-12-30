package com.multiclouddrive.dashboard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code GET /api/v1/dashboard/health-trend} 端到端集成测试（真实 PostgreSQL + MockMvc） */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DashboardHealthTrendIntegrationTest {

    /** 测试数据名称前缀 */
    private static final String PREFIX = "dashboard-trend-it-";

    /** MockMvc 测试入口 */
    @Autowired
    private MockMvc mockMvc;

    /** JSON 对象映射器 */
    @Autowired
    private ObjectMapper objectMapper;

    /** 数据库夹具与清理工具 */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 用例前清空相关表，保证全库聚合断言可重复 */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /** 用例后清空相关表 */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证零存储源空库返回默认窗口元数据与空序列
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldReturnEmptySeriesWhenNoSourcesExist() throws Exception {
        JsonNode data = fetchData("");
        assertThat(data.path("window").asText()).isEqualTo("24h");
        assertThat(data.path("limitPerSource").asInt()).isEqualTo(60);
        assertThat(data.path("degradedLatencyThresholdMs").asInt()).isEqualTo(1500);
        assertThat(data.path("series").isArray()).isTrue();
        assertThat(data.path("series")).isEmpty();
    }

    /**
     * 验证 6h 窗口全源摘要、全窗口可用率与均值/峰值、无采样源空序列、采样点正序与脱敏
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldAggregateSixHourWindowAcrossSourcesAndRedactSensitiveFields() throws Exception {
        Fixture fixture = buildFixture();
        JsonNode data = fetchData("?window=6h");
        assertThat(data.path("window").asText()).isEqualTo("6h");
        assertThat(data.path("limitPerSource").asInt()).isEqualTo(60);
        assertThat(data.path("degradedLatencyThresholdMs").asInt()).isEqualTo(1500);
        Instant from = Instant.parse(data.path("from").asText());
        Instant to = Instant.parse(data.path("to").asText());
        assertThat(Duration.between(from, to)).isEqualTo(Duration.ofHours(6));
        JsonNode series = data.path("series");
        assertThat(series).hasSize(3);
        assertThat(series.get(0).path("storageSourceId").asLong()).isEqualTo(fixture.s1);
        assertThat(series.get(1).path("storageSourceId").asLong()).isEqualTo(fixture.s2);
        assertThat(series.get(2).path("storageSourceId").asLong()).isEqualTo(fixture.s3);
        JsonNode s1 = series.get(0);
        assertThat(s1.path("storageSourceName").asText()).isEqualTo(PREFIX + "s1");
        assertThat(s1.path("sourceType").asText()).isEqualTo("LOCAL");
        assertThat(s1.path("priorityWeight").asInt()).isEqualTo(80);
        assertThat(s1.path("healthStatus").asText()).isEqualTo("ONLINE");
        assertSummary(s1, 2L, 1L, 1L, 0L, 100.0D, 950.0D, 1800, 2, false);
        JsonNode s1Points = s1.path("points");
        assertPoint(s1Points.get(0), "DEGRADED", 1800, 900L);
        assertPoint(s1Points.get(1), "ONLINE", 100, 1000L);
        assertThat(Instant.parse(s1Points.get(0).path("sampledAt").asText()))
            .isBefore(Instant.parse(s1Points.get(1).path("sampledAt").asText()));
        JsonNode s2 = series.get(1);
        assertSummary(s2, 2L, 1L, 0L, 1L, 50.0D, 300.0D, 500, 2, false);
        JsonNode s2Points = s2.path("points");
        assertPoint(s2Points.get(0), "OFFLINE", 500, 4800L);
        assertPoint(s2Points.get(1), "ONLINE", 100, 5000L);
        assertThat(Instant.parse(s2Points.get(0).path("sampledAt").asText()))
            .isBefore(Instant.parse(s2Points.get(1).path("sampledAt").asText()));
        JsonNode s3 = series.get(2);
        assertThat(s3.path("totalSampleCount").asLong()).isZero();
        assertThat(s3.path("onlineCount").asLong()).isZero();
        assertThat(s3.path("degradedCount").asLong()).isZero();
        assertThat(s3.path("offlineCount").asLong()).isZero();
        assertThat(s3.path("availabilityPercent").isNull()).isTrue();
        assertThat(s3.path("avgLatencyMs").isNull()).isTrue();
        assertThat(s3.path("maxLatencyMs").isNull()).isTrue();
        assertThat(s3.path("truncated").asBoolean()).isFalse();
        assertThat(s3.path("points")).isEmpty();
    }

    /**
     * 验证缺省 24h 与 1h/7d/30d 窗口过滤边界及全窗口摘要口径
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldApplyDefault24hAndFilterAllWindowBoundaries() throws Exception {
        buildFixture();
        JsonNode defaultData = fetchData("");
        assertThat(defaultData.path("window").asText()).isEqualTo("24h");
        assertSummary(defaultData.path("series").get(0), 3L, 2L, 1L, 0L, 100.0D, 700.0D, 1800, 3, false);
        assertSummary(defaultData.path("series").get(1), 2L, 1L, 0L, 1L, 50.0D, 300.0D, 500, 2, false);
        JsonNode oneHour = fetchData("?window=1h");
        assertSummary(oneHour.path("series").get(0), 1L, 1L, 0L, 0L, 100.0D, 100.0D, 100, 1, false);
        assertSummary(oneHour.path("series").get(1), 1L, 1L, 0L, 0L, 100.0D, 100.0D, 100, 1, false);
        JsonNode sevenDays = fetchData("?window=7d");
        assertSummary(sevenDays.path("series").get(0), 4L, 3L, 1L, 0L, 100.0D, 600.0D, 1800, 4, false);
        assertSummary(sevenDays.path("series").get(1), 3L, 2L, 0L, 1L, 66.7D, 250.0D, 500, 3, false);
        JsonNode thirtyDays = fetchData("?window=30d");
        assertSummary(thirtyDays.path("series").get(0), 5L, 3L, 1L, 1L, 80.0D, 490.0D, 1800, 5, false);
        assertSummary(thirtyDays.path("series").get(1), 3L, 2L, 0L, 1L, 66.7D, 250.0D, 500, 3, false);
    }

    /**
     * 验证 limitPerSource 保留最新 N 条并正序返回、truncated 标记、单源筛选及非法参数 400/404
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldLimitLatestPointsPerSourceAndValidateParameters() throws Exception {
        Fixture fixture = buildFixture();
        JsonNode singleData = fetchData("?window=30d&storageSourceId=" + fixture.s1());
        JsonNode singleSeries = singleData.path("series");
        assertThat(singleData.path("limitPerSource").asInt()).isEqualTo(60);
        assertThat(singleSeries).hasSize(1);
        assertThat(singleSeries.get(0).path("truncated").asBoolean()).isFalse();
        assertThat(singleSeries.get(0).path("points")).hasSize(5);
        JsonNode exactLimitSeries = fetchData(
            "?window=30d&storageSourceId=" + fixture.s1() + "&limitPerSource=5"
        ).path("series").get(0);
        assertThat(exactLimitSeries.path("totalSampleCount").asLong()).isEqualTo(5L);
        assertThat(exactLimitSeries.path("truncated").asBoolean()).isFalse();
        assertThat(exactLimitSeries.path("points")).hasSize(5);
        JsonNode globalLimited = fetchData("?window=30d&limitPerSource=1");
        JsonNode limitedSeries = globalLimited.path("series");
        assertThat(limitedSeries).hasSize(3);
        assertThat(limitedSeries.get(0).path("totalSampleCount").asLong()).isEqualTo(5L);
        assertThat(limitedSeries.get(0).path("truncated").asBoolean()).isTrue();
        assertThat(limitedSeries.get(0).path("points")).hasSize(1);
        assertPoint(limitedSeries.get(0).path("points").get(0), "ONLINE", 100, 1000L);
        assertThat(limitedSeries.get(1).path("truncated").asBoolean()).isTrue();
        assertThat(limitedSeries.get(1).path("points")).hasSize(1);
        assertPoint(limitedSeries.get(1).path("points").get(0), "ONLINE", 100, 5000L);
        assertThat(limitedSeries.get(2).path("truncated").asBoolean()).isFalse();
        assertThat(limitedSeries.get(2).path("points")).isEmpty();
        JsonNode limitedSource = fetchData(
            "?window=30d&storageSourceId=" + fixture.s1() + "&limitPerSource=2"
        ).path("series").get(0);
        assertThat(limitedSource.path("truncated").asBoolean()).isTrue();
        JsonNode limitedPoints = limitedSource.path("points");
        assertThat(limitedPoints).hasSize(2);
        assertPoint(limitedPoints.get(0), "DEGRADED", 1800, 900L);
        assertPoint(limitedPoints.get(1), "ONLINE", 100, 1000L);
        assertThat(Instant.parse(limitedPoints.get(0).path("sampledAt").asText()))
            .isBefore(Instant.parse(limitedPoints.get(1).path("sampledAt").asText()));
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("window", "2h"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("window", "abc"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("storageSourceId", "0"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("storageSourceId", "-1"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("storageSourceId", "abc"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("storageSourceId", "999999"))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("limitPerSource", "0"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("limitPerSource", "201"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dashboard/health-trend").param("limitPerSource", "abc"))
            .andExpect(status().isBadRequest());
    }

    /**
     * 验证相同采样时间戳场景下按日志主键稳定升序输出，且限流时保留最新主键记录
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldOrderTiedTimestampsByIdAscendingAndPickLatestOnLimit() throws Exception {
        long sourceId = createSource("tie", 70, "ONLINE");
        Instant tiedAt = Instant.now().minus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS);
        insertLog(sourceId, "ONLINE", 111, 10L, tiedAt);
        insertLog(sourceId, "DEGRADED", 222, 20L, tiedAt);
        insertLog(sourceId, "OFFLINE", 333, 30L, tiedAt);
        JsonNode allPoints = fetchData("?window=1h&storageSourceId=" + sourceId + "&limitPerSource=10")
            .path("series").get(0);
        assertThat(allPoints.path("truncated").asBoolean()).isFalse();
        assertThat(allPoints.path("points")).hasSize(3);
        assertPoint(allPoints.path("points").get(0), "ONLINE", 111, 10L);
        assertPoint(allPoints.path("points").get(1), "DEGRADED", 222, 20L);
        assertPoint(allPoints.path("points").get(2), "OFFLINE", 333, 30L);
        JsonNode latestOne = fetchData("?window=1h&storageSourceId=" + sourceId + "&limitPerSource=1")
            .path("series").get(0);
        assertThat(latestOne.path("truncated").asBoolean()).isTrue();
        assertThat(latestOne.path("points")).hasSize(1);
        assertPoint(latestOne.path("points").get(0), "OFFLINE", 333, 30L);
        JsonNode latestTwo = fetchData("?window=1h&storageSourceId=" + sourceId + "&limitPerSource=2")
            .path("series").get(0);
        assertThat(latestTwo.path("truncated").asBoolean()).isTrue();
        assertThat(latestTwo.path("points")).hasSize(2);
        assertPoint(latestTwo.path("points").get(0), "DEGRADED", 222, 20L);
        assertPoint(latestTwo.path("points").get(1), "OFFLINE", 333, 30L);
    }

    private Fixture buildFixture() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        long s1 = createSource("s1", 80, "ONLINE");
        long s2 = createSource("s2", 60, "DEGRADED");
        long s3 = createSource("s3", 40, "UNVERIFIED");
        insertLog(s1, "ONLINE", 100, 1000L, now.minus(30, ChronoUnit.MINUTES));
        insertLog(s1, "DEGRADED", 1800, 900L, now.minus(3, ChronoUnit.HOURS));
        insertLog(s1, "ONLINE", 200, 800L, now.minus(10, ChronoUnit.HOURS));
        insertLog(s1, "ONLINE", 300, 700L, now.minus(3, ChronoUnit.DAYS));
        insertLog(s1, "OFFLINE", 50, 600L, now.minus(20, ChronoUnit.DAYS));
        insertLog(s1, "OFFLINE", 9999, 100L, now.minus(31, ChronoUnit.DAYS));
        insertLog(s1, "OFFLINE", 8888, 200L, now.plus(5, ChronoUnit.MINUTES));
        insertLog(s2, "ONLINE", 100, 5000L, now.minus(20, ChronoUnit.MINUTES));
        insertLog(s2, "OFFLINE", 500, 4800L, now.minus(2, ChronoUnit.HOURS));
        insertLog(s2, "ONLINE", 150, 4700L, now.minus(5, ChronoUnit.DAYS));
        return new Fixture(s1, s2, s3);
    }

    private JsonNode fetchData(String query) throws Exception {
        String body = mockMvc.perform(get("/api/v1/dashboard/health-trend" + query))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("encryptedConfig", "objectKey", "basePath", "dummy-encrypted-config");
        assertThat(body).doesNotContain(PREFIX + "key", "/tmp/" + PREFIX);
        return objectMapper.readTree(body).path("data");
    }

    private void assertSummary(
        JsonNode node, long total, long online, long degraded, long offline,
        double availabilityPercent, double avgLatencyMs, int maxLatencyMs, int pointCount, boolean truncated
    ) {
        assertThat(node.path("totalSampleCount").asLong()).isEqualTo(total);
        assertThat(node.path("onlineCount").asLong()).isEqualTo(online);
        assertThat(node.path("degradedCount").asLong()).isEqualTo(degraded);
        assertThat(node.path("offlineCount").asLong()).isEqualTo(offline);
        assertThat(node.path("availabilityPercent").asDouble()).isEqualTo(availabilityPercent);
        assertThat(node.path("avgLatencyMs").asDouble()).isEqualTo(avgLatencyMs);
        assertThat(node.path("maxLatencyMs").asInt()).isEqualTo(maxLatencyMs);
        assertThat(node.path("points")).hasSize(pointCount);
        assertThat(node.path("truncated").asBoolean()).isEqualTo(truncated);
    }

    private void assertPoint(JsonNode point, String probeStatus, int latencyMs, long usedBytes) {
        assertThat(point.path("probeStatus").asText()).isEqualTo(probeStatus);
        assertThat(point.path("latencyMs").asInt()).isEqualTo(latencyMs);
        assertThat(point.path("usedBytes").asLong()).isEqualTo(usedBytes);
    }

    private long createSource(String suffix, int weight, String healthStatus) {
        return jdbcTemplate.queryForObject(
            "INSERT INTO storage_source(name, source_type, base_path, encrypted_config, total_bytes, used_bytes, "
                + "priority_weight, health_status, last_latency_ms, last_probed_at, created_at, updated_at) "
                + "VALUES (?, 'LOCAL', ?, 'dummy-encrypted-config-for-redaction-test', 0, 0, ?, ?, 10, NOW(), NOW(), NOW()) "
                + "RETURNING id",
            Long.class, PREFIX + suffix, "/tmp/" + PREFIX + suffix, weight, healthStatus
        );
    }

    private void insertLog(long sourceId, String status, int latencyMs, long usedBytes, Instant sampledAt) {
        jdbcTemplate.update(
            "INSERT INTO storage_health_log(storage_source_id, probe_status, latency_ms, used_bytes, sampled_at) "
                + "VALUES (?, ?, ?, ?, ?)",
            sourceId, status, latencyMs, usedBytes, Timestamp.from(sampledAt)
        );
    }

    private void cleanUpTestData() {
        jdbcTemplate.batchUpdate(
            "DELETE FROM storage_health_log", "DELETE FROM operation_snapshot", "DELETE FROM dedup_task",
            "DELETE FROM virtual_node", "DELETE FROM file_object", "DELETE FROM storage_source"
        );
    }

    private record Fixture(long s1, long s2, long s3) {
    }
}
