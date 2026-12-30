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
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /api/v1/dashboard/overview} 端到端集成测试（真实 PostgreSQL + MockMvc）
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DashboardOverviewIntegrationTest {

    /** 测试数据名称前缀 */
    private static final String PREFIX = "dashboard-overview-it-";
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

    /** 验证无存储源空库场景返回零值总览、空源列表与 null 使用率且不含敏感字段 */
    @Test
    void shouldReturnZeroOverviewWhenNoSourcesExist() throws Exception {
        String body = mockMvc.perform(get("/api/v1/dashboard/overview"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("encryptedConfig", "objectKey", "basePath");
        JsonNode data = objectMapper.readTree(body).path("data");
        assertThat(data.path("generatedAt").isTextual()).isTrue();
        assertThat(data.path("sources").isArray()).isTrue();
        assertThat(data.path("sources")).isEmpty();
        JsonNode cap = data.path("capacitySummary");
        assertThat(cap.path("knownCapacityTotalBytes").asLong()).isZero();
        assertThat(cap.path("knownCapacityUsedBytes").asLong()).isZero();
        assertThat(cap.path("totalUsedBytes").asLong()).isZero();
        assertThat(cap.path("totalManagedFileBytes").asLong()).isZero();
        assertThat(cap.path("usagePercent").isNull()).isTrue();
        assertThat(cap.path("unknownCapacitySourceCount").asLong()).isZero();
        assertThat(data.path("healthCounts").path("total").asLong()).isZero();
        JsonNode stats = data.path("storageStats");
        assertThat(stats.path("activeFileCount").asLong()).isZero();
        assertThat(stats.path("activeDirectoryCount").asLong()).isZero();
        assertThat(stats.path("physicalObjectCount").asLong()).isZero();
        assertThat(stats.path("recycledTopLevelCount").asLong()).isZero();
        assertThat(stats.path("recycledFileCount").asLong()).isZero();
        assertThat(stats.path("recycledBytes").asLong()).isZero();
        JsonNode dedup = data.path("dedupSummary");
        assertThat(dedup.path("hasRunningTask").asBoolean()).isFalse();
        assertThat(dedup.path("latestCompletedTask").isNull()).isTrue();
        assertThat(dedup.path("cleanBatchCount").asLong()).isZero();
        assertThat(dedup.path("cleanItemCount").asLong()).isZero();
    }

    /** 验证多源容量水位、活跃可达 VFS、回收站、去重收益及已回滚清洗快照剔除的真实聚合与脱敏 */
    @Test
    void shouldAggregateCapacityVfsRecycleDedupAndRedactSensitiveFields() throws Exception {
        long s1 = createSource("s1", 80, 1000L, 250L, "ONLINE");
        long s2 = createSource("s2", 60, 0L, 400L, "DEGRADED");
        long s3 = createSource("s3", 60, 200L, 300L, "OFFLINE");
        createSource("s4", 40, 0L, 0L, "UNVERIFIED");
        createSource("s5", 20, 0L, 0L, "DISABLED");
        long o1 = createObject(s1, "o1", 100L);
        long o2 = createObject(s2, "o2", 200L);
        long o3 = createObject(s3, "o3", 50L);
        long o4 = createObject(s1, "o4", 300L);
        long o5 = createObject(s2, "o5", 150L);
        long o6 = createObject(s1, "o6", 70L);
        long o7 = createObject(s1, "o7", 500L);
        long o8 = createObject(s2, "o8", 500L);
        long o9 = createObject(s1, "o9", 300L);
        long o10 = createObject(s1, "o10", 80L);
        long o11 = createObject(s1, "o11", 110L);
        long oShared = createObject(s2, "o-shared", 250L, 2);
        long d1 = createNode(0L, "DIR", "d1", null, "ACTIVE");
        long d2 = createNode(d1, "DIR", "d2", null, "ACTIVE");
        createNode(d1, "FILE", "f1", o1, "ACTIVE");
        createNode(d2, "FILE", "f2", o2, "ACTIVE");
        createNode(0L, "FILE", "f3", o3, "ACTIVE");
        createNode(0L, "FILE", "shared-1", oShared, "ACTIVE");
        createNode(d1, "FILE", "shared-2", oShared, "ACTIVE");
        createNode(999_999L, "FILE", "orphan-file", o6, "ACTIVE");
        createNode(999_999L, "DIR", "orphan-dir", null, "ACTIVE");
        createNode(0L, "FILE", "purged-file", null, "PURGED");
        long recycledDir = createNode(0L, "DIR", "r1", null, "RECYCLED");
        long recycledSubDir = createNode(recycledDir, "DIR", "r2", null, "RECYCLED");
        createNode(recycledDir, "FILE", "rf1", o4, "RECYCLED");
        createNode(recycledSubDir, "FILE", "rf-nested", o10, "RECYCLED");
        createNode(recycledDir, "FILE", "active-under-recycled", o11, "ACTIVE");
        long recycledFile = createNode(0L, "FILE", "rf2", o5, "RECYCLED");
        long df1 = createNode(0L, "FILE", "df1", o7, "ACTIVE");
        long df2 = createNode(0L, "FILE", "df2", o8, "ACTIVE");
        long df3 = createNode(0L, "FILE", "df3", o9, "ACTIVE");
        long oldTask = createTask(s2, "COMPLETED", 7200);
        long latestTask = createTask(s1, "COMPLETED", 0);
        createTask(null, "RUNNING", 0);
        long g1 = createGroup(latestTask, "a".repeat(64), 500L, 2, 500L);
        addGroupItem(g1, df1, true);
        addGroupItem(g1, df2, false);
        long g2 = createGroup(latestTask, "b".repeat(64), 300L, 2, 300L);
        addGroupItem(g2, df3, true);
        addGroupItem(g2, recycledFile, false);
        createGroup(oldTask, "c".repeat(64), 999L, 2, 999L);
        insertSnapshot("batch-ok-1", "DEDUP_CLEAN", df1, "COMMITTED");
        insertSnapshot("batch-ok-1", "DEDUP_CLEAN", df2, "COMMITTED");
        insertSnapshot("batch-ok-2", "DEDUP_CLEAN", df3, "COMMITTED");
        insertSnapshot("batch-rb", "DEDUP_CLEAN", df1, "ROLLED_BACK");
        insertSnapshot("batch-rb", "DEDUP_CLEAN", df2, "ROLLED_BACK");
        insertSnapshot("batch-soft-del", "SOFT_DELETE", df1, "COMMITTED");
        insertSnapshot("batch-move", "MOVE", df2, "COMMITTED");
        String body = mockMvc.perform(get("/api/v1/dashboard/overview"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("encryptedConfig", "objectKey", "basePath", "dummy-encrypted-config");
        assertThat(body).doesNotContain(PREFIX + "key", "/tmp/" + PREFIX);
        JsonNode data = objectMapper.readTree(body).path("data");
        JsonNode sources = data.path("sources");
        assertThat(sources).hasSize(5);
        assertThat(sources.get(0).path("id").asLong()).isEqualTo(s1);
        assertThat(sources.get(1).path("id").asLong()).isEqualTo(s2);
        assertThat(sources.get(2).path("id").asLong()).isEqualTo(s3);
        JsonNode first = sources.get(0);
        assertThat(first.path("sourceType").asText()).isEqualTo("LOCAL");
        assertThat(first.path("priorityWeight").asInt()).isEqualTo(80);
        assertThat(first.path("lastLatencyMs").asInt()).isEqualTo(10);
        assertThat(first.path("lastProbedAt").isTextual()).isTrue();
        assertThat(first.path("totalBytes").asLong()).isEqualTo(1000L);
        assertThat(first.path("usedBytes").asLong()).isEqualTo(250L);
        assertThat(first.path("managedFileCount").asLong()).isEqualTo(7L);
        assertThat(first.path("managedFileBytes").asLong()).isEqualTo(1460L);
        assertThat(first.path("capacityKnown").asBoolean()).isTrue();
        assertThat(first.path("usagePercent").asDouble()).isEqualTo(25.0D);
        assertThat(first.path("overQuota").asBoolean()).isFalse();
        JsonNode second = sources.get(1);
        assertThat(second.path("capacityKnown").asBoolean()).isFalse();
        assertThat(second.path("usagePercent").isNull()).isTrue();
        assertThat(second.path("overQuota").asBoolean()).isFalse();
        assertThat(second.path("managedFileCount").asLong()).isEqualTo(4L);
        assertThat(second.path("managedFileBytes").asLong()).isEqualTo(1100L);
        JsonNode third = sources.get(2);
        assertThat(third.path("usagePercent").asDouble()).isEqualTo(100.0D);
        assertThat(third.path("overQuota").asBoolean()).isTrue();
        JsonNode cap = data.path("capacitySummary");
        assertThat(cap.path("knownCapacityTotalBytes").asLong()).isEqualTo(1200L);
        assertThat(cap.path("knownCapacityUsedBytes").asLong()).isEqualTo(550L);
        assertThat(cap.path("totalUsedBytes").asLong()).isEqualTo(950L);
        assertThat(cap.path("totalManagedFileBytes").asLong()).isEqualTo(2610L);
        assertThat(cap.path("usagePercent").asDouble()).isEqualTo(45.8D);
        assertThat(cap.path("unknownCapacitySourceCount").asLong()).isEqualTo(3L);
        JsonNode health = data.path("healthCounts");
        assertThat(health.path("online").asLong()).isEqualTo(1L);
        assertThat(health.path("degraded").asLong()).isEqualTo(1L);
        assertThat(health.path("offline").asLong()).isEqualTo(1L);
        assertThat(health.path("unverified").asLong()).isEqualTo(1L);
        assertThat(health.path("disabled").asLong()).isEqualTo(1L);
        assertThat(health.path("total").asLong()).isEqualTo(5L);
        JsonNode stats = data.path("storageStats");
        assertThat(stats.path("activeFileCount").asLong()).isEqualTo(8L);
        assertThat(stats.path("activeDirectoryCount").asLong()).isEqualTo(2L);
        assertThat(stats.path("physicalObjectCount").asLong()).isEqualTo(12L);
        assertThat(stats.path("recycledTopLevelCount").asLong()).isEqualTo(2L);
        assertThat(stats.path("recycledFileCount").asLong()).isEqualTo(3L);
        assertThat(stats.path("recycledBytes").asLong()).isEqualTo(530L);
        JsonNode dedup = data.path("dedupSummary");
        assertThat(dedup.path("hasRunningTask").asBoolean()).isTrue();
        JsonNode latest = dedup.path("latestCompletedTask");
        assertThat(latest.path("id").asLong()).isEqualTo(latestTask);
        assertThat(latest.path("scopeSourceId").asLong()).isEqualTo(s1);
        assertThat(latest.path("scopeSourceName").asText()).isEqualTo(PREFIX + "s1");
        assertThat(latest.path("reclaimableBytes").asLong()).isEqualTo(800L);
        assertThat(dedup.path("initialReclaimableBytes").asLong()).isEqualTo(800L);
        assertThat(dedup.path("remainingReclaimableBytes").asLong()).isEqualTo(500L);
        assertThat(dedup.path("resolvedReclaimableBytes").asLong()).isEqualTo(300L);
        assertThat(dedup.path("pendingGroups").asLong()).isEqualTo(1L);
        assertThat(dedup.path("resolvedGroups").asLong()).isEqualTo(1L);
        assertThat(dedup.path("cleanBatchCount").asLong()).isEqualTo(2L);
        assertThat(dedup.path("cleanItemCount").asLong()).isEqualTo(3L);
    }

    private long createSource(String suffix, int weight, long totalBytes, long usedBytes, String healthStatus) {
        return jdbcTemplate.queryForObject("INSERT INTO storage_source(name, source_type, base_path, "
            + "encrypted_config, total_bytes, used_bytes, priority_weight, health_status, last_latency_ms, "
            + "last_probed_at, created_at, updated_at) VALUES (?, 'LOCAL', ?, "
            + "'dummy-encrypted-config-for-redaction-test', ?, ?, ?, ?, 10, NOW(), NOW(), NOW()) RETURNING id",
            Long.class, PREFIX + suffix, "/tmp/" + PREFIX + suffix, totalBytes, usedBytes, weight, healthStatus);
    }

    private long createObject(long sourceId, String suffix, long fileSize) {
        return createObject(sourceId, suffix, fileSize, 1);
    }

    private long createObject(long sourceId, String suffix, long fileSize, int refCount) {
        return jdbcTemplate.queryForObject("INSERT INTO file_object(storage_source_id, object_key, file_size, "
            + "mime_type, ref_count) VALUES (?, ?, ?, 'application/octet-stream', ?) RETURNING id",
            Long.class, sourceId, PREFIX + "key-" + suffix, fileSize, refCount);
    }

    private long createNode(long parentId, String type, String name, Long fileObjectId, String status) {
        return jdbcTemplate.queryForObject("INSERT INTO virtual_node(parent_id, node_type, name, logical_path, "
            + "file_object_id, status, deleted_at) VALUES (?, ?, ?, ?, ?, ?, "
            + "CASE WHEN ? = 'RECYCLED' THEN NOW() ELSE NULL END) RETURNING id",
            Long.class, parentId, type, PREFIX + name, "/" + PREFIX + name, fileObjectId, status, status);
    }

    private long createTask(Long scopeSourceId, String status, long secondsAgo) {
        Timestamp startedAt = Timestamp.from(Instant.now().minusSeconds(secondsAgo));
        Timestamp finishedAt = "COMPLETED".equals(status)
            ? Timestamp.from(startedAt.toInstant().plusSeconds(1)) : null;
        return jdbcTemplate.queryForObject("INSERT INTO dedup_task(scope_source_id, status, scanned_files, "
            + "l1_candidates, l2_candidates, duplicate_groups, reclaimable_bytes, started_at, finished_at) "
            + "VALUES (?, ?, 7, 3, 2, 2, 800, ?, ?) RETURNING id",
            Long.class, scopeSourceId, status, startedAt, finishedAt);
    }

    private long createGroup(long taskId, String fingerprint, long fileSize, int fileCount, long reclaimable) {
        return jdbcTemplate.queryForObject("INSERT INTO dedup_group(task_id, match_type, fingerprint, file_size, "
            + "file_count, reclaimable_bytes) VALUES (?, 'EXACT_SHA256', ?, ?, ?, ?) RETURNING id",
            Long.class, taskId, fingerprint, fileSize, fileCount, reclaimable);
    }

    private void addGroupItem(long groupId, long nodeId, boolean recommended) {
        jdbcTemplate.update("INSERT INTO dedup_group_item(group_id, virtual_node_id, is_recommended, action_status) "
            + "VALUES (?, ?, ?, 'PENDING')", groupId, nodeId, recommended);
    }

    private void insertSnapshot(String batchSuffix, String opType, long nodeId, String status) {
        jdbcTemplate.update("INSERT INTO operation_snapshot(batch_id, op_type, target_node_id, before_state, "
            + "after_state, status, rolled_back_at) VALUES (?, ?, ?, '{}'::jsonb, '{}'::jsonb, ?, "
            + "CASE WHEN ? = 'ROLLED_BACK' THEN NOW() ELSE NULL END)",
            PREFIX + batchSuffix, opType, nodeId, status, status);
    }

    private void cleanUpTestData() {
        jdbcTemplate.batchUpdate("DELETE FROM operation_snapshot", "DELETE FROM dedup_task",
            "DELETE FROM virtual_node", "DELETE FROM file_object", "DELETE FROM storage_source");
    }
}
