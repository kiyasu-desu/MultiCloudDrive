package com.multiclouddrive.dedup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.dedup.model.DedupMatchType;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.source.entity.StorageSource;
import com.multiclouddrive.source.mapper.StorageSourceMapper;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.entity.FileObject;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.FileObjectMapper;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /api/v1/dedup/groups} 端到端集成测试（真实 PostgreSQL + MockMvc）
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DedupGroupQueryIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "dedup-group-it-";

    /**
     * MockMvc 测试入口
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * JSON 解析器
     */
    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 查重任务表 Mapper
     */
    @Autowired
    private DedupTaskMapper dedupTaskMapper;

    /**
     * 冗余簇表 Mapper
     */
    @Autowired
    private DedupGroupMapper dedupGroupMapper;

    /**
     * 冗余簇成员表 Mapper
     */
    @Autowired
    private DedupGroupItemMapper dedupGroupItemMapper;

    /**
     * 存储源表 Mapper
     */
    @Autowired
    private StorageSourceMapper storageSourceMapper;

    /**
     * 物理文件对象表 Mapper
     */
    @Autowired
    private FileObjectMapper fileObjectMapper;

    /**
     * 虚拟节点表 Mapper
     */
    @Autowired
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 数据库清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 本用例创建的任务主键列表
     */
    private final List<Long> createdTaskIds = new ArrayList<>();

    /**
     * 用例前清理历史测试残留
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 用例后彻底清理测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 覆盖默认最新任务、多条件筛选、通配符转义、排序分页、外部软删实时状态联动与严格脱敏断言
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldFilterSortPaginateAndReflectLiveNodeStatusWithRedaction() throws Exception {
        StorageSource srcA = createSource("src-a", 100);
        StorageSource srcB = createSource("src-b", 60);
        DedupTask task = createCompletedTask(srcA.getId());

        // 簇 1：跨源 3 副本，单文件 1000B，可释放 2000B（含下划线与百分号验证 ILIKE 转义）
        DedupGroup g1 = createGroup(task.getId(), "1".repeat(64), 1000L, 3, 2000L);
        VirtualNode g1n1 = createNode(srcA.getId(), "g1-a", TEST_PREFIX + "report_100%.pdf", 1000L);
        VirtualNode g1n2 = createNode(srcB.getId(), "g1-b", TEST_PREFIX + "bak-a.pdf", 1000L);
        VirtualNode g1n3 = createNode(srcB.getId(), "g1-c", TEST_PREFIX + "bak-b.pdf", 1000L);
        addItem(g1.getId(), g1n1.getId(), true);
        addItem(g1.getId(), g1n2.getId(), false);
        addItem(g1.getId(), g1n3.getId(), false);

        // 簇 2：跨源 2 副本，单文件 5000B，可释放 5000B（含易误匹配 reportX100 名称）
        DedupGroup g2 = createGroup(task.getId(), "2".repeat(64), 5000L, 2, 5000L);
        VirtualNode g2n1 = createNode(srcA.getId(), "g2-a", TEST_PREFIX + "reportX1009.pdf", 5000L);
        VirtualNode g2n2 = createNode(srcB.getId(), "g2-b", TEST_PREFIX + "big-copy.pdf", 5000L);
        addItem(g2.getId(), g2n1.getId(), true);
        addItem(g2.getId(), g2n2.getId(), false);

        // 簇 3：同源共享同一 file_object 的 2 副本，单文件 3000B，物理可释放 0B
        DedupGroup g3 = createGroup(task.getId(), "3".repeat(64), 3000L, 2, 0L);
        FileObject sharedFo = createFileObject(srcA.getId(), "g3-shared", 3000L);
        VirtualNode g3n1 = createNodeWithFileObject(sharedFo.getId(), TEST_PREFIX + "shared-1.bin");
        VirtualNode g3n2 = createNodeWithFileObject(sharedFo.getId(), TEST_PREFIX + "shared-2.bin");
        addItem(g3.getId(), g3n1.getId(), true);
        addItem(g3.getId(), g3n2.getId(), false);

        // 错误边界校验
        mockMvc.perform(get("/api/v1/dedup/groups").param("taskId", "0")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/groups").param("page", "0")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/groups").param("pageSize", "51")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/groups").param("status", "BAD")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/groups").param("sortBy", "bad")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/groups").param("sortOrder", "bad")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/dedup/groups").param("taskId", "999999")).andExpect(status().isNotFound());

        // 缺省 taskId 自动取最新 COMPLETED 任务 + 默认按剩余可释放空间倒序 + 脱敏校验
        String defaultBody = mockMvc.perform(get("/api/v1/dedup/groups"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(task.getId()))
            .andExpect(jsonPath("$.data.summary.totalGroups").value(3))
            .andExpect(jsonPath("$.data.summary.pendingGroups").value(3))
            .andExpect(jsonPath("$.data.summary.resolvedGroups").value(0))
            .andExpect(jsonPath("$.data.summary.initialReclaimableBytes").value(7000))
            .andExpect(jsonPath("$.data.summary.remainingReclaimableBytes").value(7000))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(defaultBody).doesNotContain("encryptedConfig", "objectKey", "basePath");
        JsonNode defaultItems = objectMapper.readTree(defaultBody).path("data").path("items");
        assertThat(defaultItems.get(0).path("id").asLong()).isEqualTo(g2.getId());
        assertThat(defaultItems.get(1).path("id").asLong()).isEqualTo(g1.getId());
        assertThat(defaultItems.get(2).path("id").asLong()).isEqualTo(g3.getId());
        assertThat(defaultItems.get(1).path("items").get(0).path("recommended").asBoolean()).isTrue();
        assertThat(defaultItems.get(1).path("items").get(0).path("virtualNodeId").asLong()).isEqualTo(g1n1.getId());

        // 关键词通配符转义：仅命中 report_100% 所在的簇 1
        mockMvc.perform(get("/api/v1/dedup/groups").param("keyword", "report_100%"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value(g1.getId()));

        // 按存储源过滤并保留完整兄弟副本
        mockMvc.perform(get("/api/v1/dedup/groups")
                .param("storageSourceId", String.valueOf(srcB.getId()))
                .param("sortBy", "fileCount")
                .param("sortOrder", "desc"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.items[0].id").value(g1.getId()))
            .andExpect(jsonPath("$.data.items[0].items.length()").value(3));

        // 排序与分页（按单文件大小升序：g1 -> g3 -> g2）
        mockMvc.perform(get("/api/v1/dedup/groups")
                .param("sortBy", "fileSize")
                .param("sortOrder", "asc")
                .param("page", "1")
                .param("pageSize", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(3))
            .andExpect(jsonPath("$.data.items[0].id").value(g1.getId()))
            .andExpect(jsonPath("$.data.items[1].id").value(g3.getId()));
        mockMvc.perform(get("/api/v1/dedup/groups")
                .param("sortBy", "fileSize")
                .param("sortOrder", "asc")
                .param("page", "2")
                .param("pageSize", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items.length()").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value(g2.getId()));

        // 模拟外部通过 VFS 将簇 2 的 1 份副本软删入回收站，验证实时状态与剩余空间联动
        jdbcTemplate.update("UPDATE virtual_node SET status = 'RECYCLED' WHERE id = ?", g2n2.getId());
        mockMvc.perform(get("/api/v1/dedup/groups").param("taskId", String.valueOf(task.getId())).param("status", "RESOLVED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.summary.pendingGroups").value(2))
            .andExpect(jsonPath("$.data.summary.resolvedGroups").value(1))
            .andExpect(jsonPath("$.data.summary.remainingReclaimableBytes").value(2000))
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value(g2.getId()))
            .andExpect(jsonPath("$.data.items[0].groupStatus").value("RESOLVED"))
            .andExpect(jsonPath("$.data.items[0].activeFileCount").value(1))
            .andExpect(jsonPath("$.data.items[0].remainingReclaimableBytes").value(0))
            .andExpect(jsonPath("$.data.items[0].items[1].nodeStatus").value("RECYCLED"));

        // 模拟成员被彻底销毁（PURGED 且 file_object_id = NULL），验证 LEFT JOIN 与空值脱敏契约
        jdbcTemplate.update("UPDATE virtual_node SET status = 'PURGED', file_object_id = NULL WHERE id = ?", g2n2.getId());
        mockMvc.perform(get("/api/v1/dedup/groups").param("taskId", String.valueOf(task.getId())).param("status", "RESOLVED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].id").value(g2.getId()))
            .andExpect(jsonPath("$.data.items[0].items[1].nodeStatus").value("PURGED"))
            .andExpect(jsonPath("$.data.items[0].items[1].fileSize").doesNotExist())
            .andExpect(jsonPath("$.data.items[0].items[1].storageSourceId").doesNotExist());
    }

    private StorageSource createSource(String suffix, int weight) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        StorageSource source = new StorageSource();
        source.setName(TEST_PREFIX + suffix);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath("/tmp/" + TEST_PREFIX + suffix);
        source.setEncryptedConfig("dummy-encrypted-config-for-redaction-test");
        source.setTotalBytes(1024L * 1024L);
        source.setUsedBytes(0L);
        source.setPriorityWeight(weight);
        source.setHealthStatus(HealthStatus.ONLINE);
        source.setCreatedAt(now);
        source.setUpdatedAt(now);
        storageSourceMapper.insert(source);
        return source;
    }

    private DedupTask createCompletedTask(Long scopeSourceId) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        DedupTask task = new DedupTask();
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(DedupTaskStatus.COMPLETED);
        task.setScannedFiles(7);
        task.setL1Candidates(7);
        task.setL2Candidates(7);
        task.setDuplicateGroups(3);
        task.setReclaimableBytes(7000L);
        task.setStartedAt(now);
        task.setFinishedAt(now.plusSeconds(1));
        dedupTaskMapper.insert(task);
        createdTaskIds.add(task.getId());
        return task;
    }

    private DedupGroup createGroup(Long taskId, String fingerprint, long fileSize, int fileCount, long reclaimable) {
        DedupGroup group = new DedupGroup();
        group.setTaskId(taskId);
        group.setMatchType(DedupMatchType.EXACT_SHA256);
        group.setFingerprint(fingerprint);
        group.setFileSize(fileSize);
        group.setFileCount(fileCount);
        group.setReclaimableBytes(reclaimable);
        dedupGroupMapper.insert(group);
        return group;
    }

    private FileObject createFileObject(Long sourceId, String keySuffix, long fileSize) {
        FileObject fo = new FileObject();
        fo.setStorageSourceId(sourceId);
        fo.setObjectKey(TEST_PREFIX + keySuffix);
        fo.setFileSize(fileSize);
        fo.setMimeType("application/octet-stream");
        fo.setRefCount(1);
        fo.setCreatedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        fileObjectMapper.insert(fo);
        return fo;
    }

    private VirtualNode createNode(Long sourceId, String keySuffix, String name, long fileSize) {
        return createNodeWithFileObject(createFileObject(sourceId, keySuffix, fileSize).getId(), name);
    }

    private VirtualNode createNodeWithFileObject(Long fileObjectId, String name) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode node = new VirtualNode();
        node.setParentId(0L);
        node.setName(name);
        node.setNodeType(VirtualNodeType.FILE);
        node.setLogicalPath("/" + name);
        node.setFileObjectId(fileObjectId);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
        return node;
    }

    private void addItem(Long groupId, Long nodeId, boolean recommended) {
        DedupGroupItem item = new DedupGroupItem();
        item.setGroupId(groupId);
        item.setVirtualNodeId(nodeId);
        item.setRecommended(recommended);
        item.setActionStatus(DedupItemActionStatus.PENDING);
        dedupGroupItemMapper.insert(item);
    }

    private void cleanUpTestData() {
        for (Long taskId : createdTaskIds) {
            jdbcTemplate.update("DELETE FROM dedup_task WHERE id = ?", taskId);
        }
        createdTaskIds.clear();
        jdbcTemplate.update(
            "DELETE FROM dedup_task WHERE scope_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM virtual_node WHERE name LIKE ?", TEST_PREFIX + "%");
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_PREFIX + "%");
    }
}
