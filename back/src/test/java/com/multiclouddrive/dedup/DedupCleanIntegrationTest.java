package com.multiclouddrive.dedup;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dedup.dto.DedupCleanRequest;
import com.multiclouddrive.dedup.entity.DedupGroup;
import com.multiclouddrive.dedup.entity.DedupGroupItem;
import com.multiclouddrive.dedup.entity.DedupTask;
import com.multiclouddrive.dedup.mapper.DedupGroupItemMapper;
import com.multiclouddrive.dedup.mapper.DedupGroupMapper;
import com.multiclouddrive.dedup.mapper.DedupTaskMapper;
import com.multiclouddrive.dedup.model.DedupItemActionStatus;
import com.multiclouddrive.dedup.model.DedupMatchType;
import com.multiclouddrive.dedup.model.DedupTaskStatus;
import com.multiclouddrive.dedup.service.DedupCleanService;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /api/v1/dedup/clean} 清洗 → 回收站可见 → 快照回滚复位及并发防全删端到端集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DedupCleanIntegrationTest {

    /**
     * 集成测试专用命名前缀
     */
    private static final String TEST_PREFIX = "dedup-clean-it-";

    /**
     * 并发测试线程数
     */
    private static final int CONCURRENT_THREADS = 2;

    /**
     * 并发测试超时秒数
     */
    private static final long CONCURRENT_TIMEOUT_SECONDS = 10L;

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
     * 查重安全清洗服务
     */
    @Autowired
    private DedupCleanService dedupCleanService;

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
     * 当前用例创建的任务 ID 列表
     */
    private final List<Long> createdTaskIds = new ArrayList<>();

    /**
     * 当前用例产生的快照批次号列表
     */
    private final List<String> createdBatchIds = new ArrayList<>();

    /**
     * 用例前清理残留测试数据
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
     * 验证正常分批清洗 → 回收站可见 → 快照回滚复位且保留更早批次 CLEANED 项的全链路闭环
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldCleanRecycleRollbackAndPreserveEarlierCleanedItem() throws Exception {
        StorageSource source = createSource("main");
        DedupTask task1 = createTask(source.getId());
        DedupTask task2 = createTask(source.getId());

        DedupGroup groupA = createGroup(task1.getId(), "a".repeat(64), 1000L, 3, 2000L);
        VirtualNode nA1 = createFile(source.getId(), "a1", "a1.bin", 1000L);
        VirtualNode nA2 = createFile(source.getId(), "a2", "a2.bin", 1000L);
        VirtualNode nA3 = createFile(source.getId(), "a3", "a3.bin", 1000L);
        DedupGroupItem iA1 = addItem(groupA.getId(), nA1.getId(), true);
        DedupGroupItem iA2 = addItem(groupA.getId(), nA2.getId(), false);
        DedupGroupItem iA3 = addItem(groupA.getId(), nA3.getId(), false);

        DedupGroup groupB = createGroup(task1.getId(), "b".repeat(64), 500L, 2, 500L);
        DedupGroupItem iB1 = addItem(groupB.getId(), createFile(source.getId(), "b1", "b1.bin", 500L).getId(), true);
        DedupGroupItem iB2 = addItem(groupB.getId(), createFile(source.getId(), "b2", "b2.bin", 500L).getId(), false);

        DedupGroup groupD = createGroup(task2.getId(), "d".repeat(64), 500L, 2, 500L);
        DedupGroupItem iD1 = addItem(groupD.getId(), createFile(source.getId(), "d1", "d1.bin", 500L).getId(), false);
        addItem(groupD.getId(), createFile(source.getId(), "d2", "d2.bin", 500L).getId(), true);

        // 边界校验：空列表、非法 ID、跨任务混选、缺失项与整组全删
        mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[]}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[0]}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + iA2.getId() + "," + iD1.getId() + "]}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[999999]}"))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + iB1.getId() + "," + iB2.getId() + "]}"))
            .andExpect(status().isConflict());

        // 第一批：簇 A 清理第 1 份（iA2），其余两份保持 PENDING
        String body1 = mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + iA2.getId() + "]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.taskId").value(task1.getId()))
            .andExpect(jsonPath("$.data.cleanedCount").value(1))
            .andExpect(jsonPath("$.data.affectedGroupCount").value(1))
            .andExpect(jsonPath("$.data.estimatedReclaimableBytes").value(1000))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body1).doesNotContain("encryptedConfig", "objectKey", "basePath");
        createdBatchIds.add(objectMapper.readTree(body1).path("data").path("batchId").asText());
        assertThat(dedupGroupItemMapper.selectById(iA2.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.CLEANED);
        assertThat(dedupGroupItemMapper.selectById(iA1.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.PENDING);
        assertThat(dedupGroupItemMapper.selectById(iA3.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.PENDING);
        assertThat(virtualNodeMapper.selectById(nA2.getId()).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);

        // 第二批：簇 A 清理第 2 份（iA3），幸存项 iA1 置 KEPT，再清 iA1 被 409 拦截
        String body2 = mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + iA3.getId() + "]}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String batchId2 = objectMapper.readTree(body2).path("data").path("batchId").asText();
        createdBatchIds.add(batchId2);
        assertThat(dedupGroupItemMapper.selectById(iA3.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.CLEANED);
        assertThat(dedupGroupItemMapper.selectById(iA1.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.KEPT);
        mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + iA1.getId() + "]}"))
            .andExpect(status().isConflict());

        // 回滚第二批快照：iA3 恢复 ACTIVE，iA3/iA1 复位 PENDING，更早的 iA2 仍保持 CLEANED
        mockMvc.perform(post("/api/v1/snapshots/" + batchId2 + "/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.opType").value("DEDUP_CLEAN"))
            .andExpect(jsonPath("$.data.restoredCount").value(1));
        assertThat(virtualNodeMapper.selectById(nA3.getId()).getStatus()).isEqualTo(VirtualNodeStatus.ACTIVE);
        assertThat(dedupGroupItemMapper.selectById(iA3.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.PENDING);
        assertThat(dedupGroupItemMapper.selectById(iA1.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.PENDING);
        assertThat(dedupGroupItemMapper.selectById(iA2.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.CLEANED);

        mockMvc.perform(get("/api/v1/dedup/groups").param("taskId", String.valueOf(task1.getId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].id").value(groupA.getId()))
            .andExpect(jsonPath("$.data.items[0].groupStatus").value("PENDING"))
            .andExpect(jsonPath("$.data.items[0].activeFileCount").value(2))
            .andExpect(jsonPath("$.data.items[0].remainingReclaimableBytes").value(1000));
    }

    /**
     * 验证多线程并发试图分别清理同组 2 副本时，严格 1 个成功、1 个被 409 拦截，绝不删空整组
     *
     * @throws Exception 线程调度异常
     */
    @Test
    void shouldPreventAllDeleteUnderConcurrentCleanRequests() throws Exception {
        StorageSource source = createSource("conc");
        DedupTask task = createTask(source.getId());
        DedupGroup groupC = createGroup(task.getId(), "c".repeat(64), 2048L, 2, 2048L);
        VirtualNode nC1 = createFile(source.getId(), "c1", "c1.bin", 2048L);
        VirtualNode nC2 = createFile(source.getId(), "c2", "c2.bin", 2048L);
        DedupGroupItem iC1 = addItem(groupC.getId(), nC1.getId(), true);
        DedupGroupItem iC2 = addItem(groupC.getId(), nC2.getId(), false);

        AtomicInteger threadSeq = new AtomicInteger(1);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
            CONCURRENT_THREADS, CONCURRENT_THREADS, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(CONCURRENT_THREADS),
            r -> new Thread(r, "dedup-clean-race-" + threadSeq.getAndIncrement())
        );
        CountDownLatch ready = new CountDownLatch(CONCURRENT_THREADS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> f1 = executor.submit(() -> invokeConcurrentClean(ready, start, iC1.getId()));
            Future<String> f2 = executor.submit(() -> invokeConcurrentClean(ready, start, iC2.getId()));
            assertThat(ready.await(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<String> outcomes = List.of(
                f1.get(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS),
                f2.get(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            );
            long successCount = outcomes.stream().filter(s -> s.startsWith("OK:")).count();
            long conflictCount = outcomes.stream().filter("CONFLICT"::equals).count();
            assertThat(successCount).isEqualTo(1);
            assertThat(conflictCount).isEqualTo(1);
            for (String outcome : outcomes) {
                if (outcome.startsWith("OK:")) {
                    createdBatchIds.add(outcome.substring(3));
                }
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }

        List<VirtualNodeStatus> statuses = List.of(
            virtualNodeMapper.selectById(nC1.getId()).getStatus(),
            virtualNodeMapper.selectById(nC2.getId()).getStatus()
        );
        assertThat(statuses).containsExactlyInAnyOrder(VirtualNodeStatus.ACTIVE, VirtualNodeStatus.RECYCLED);
        List<DedupItemActionStatus> actions = List.of(
            dedupGroupItemMapper.selectById(iC1.getId()).getActionStatus(),
            dedupGroupItemMapper.selectById(iC2.getId()).getActionStatus()
        );
        assertThat(actions).containsExactlyInAnyOrder(DedupItemActionStatus.KEPT, DedupItemActionStatus.CLEANED);
    }

    /**
     * 验证已清洗副本经回收站直接还原（不走快照回滚）后，关联查重项与幸存 KEPT 项同事务复位为 PENDING
     *
     * @throws Exception MockMvc 异常
     */
    @Test
    void shouldResetDedupActionStatusWhenCleanedFileRestoredFromRecycleBin() throws Exception {
        StorageSource source = createSource("restore-sync");
        DedupTask task = createTask(source.getId());
        DedupGroup group = createGroup(task.getId(), "e".repeat(64), 1000L, 3, 2000L);
        VirtualNode n1 = createFile(source.getId(), "r1", "r1.bin", 1000L);
        VirtualNode n2 = createFile(source.getId(), "r2", "r2.bin", 1000L);
        VirtualNode n3 = createFile(source.getId(), "r3", "r3.bin", 1000L);
        DedupGroupItem i1 = addItem(group.getId(), n1.getId(), true);
        DedupGroupItem i2 = addItem(group.getId(), n2.getId(), false);
        DedupGroupItem i3 = addItem(group.getId(), n3.getId(), false);

        String body1 = mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + i2.getId() + "]}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        createdBatchIds.add(objectMapper.readTree(body1).path("data").path("batchId").asText());

        String body2 = mockMvc.perform(post("/api/v1/dedup/clean").contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + i3.getId() + "]}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        createdBatchIds.add(objectMapper.readTree(body2).path("data").path("batchId").asText());
        assertThat(dedupGroupItemMapper.selectById(i1.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.KEPT);

        String restoreBody = mockMvc.perform(post("/api/v1/recycle/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nodeIds\":[" + n3.getId() + "]}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        createdBatchIds.add(objectMapper.readTree(restoreBody).path("data").path("batchId").asText());

        assertThat(virtualNodeMapper.selectById(n3.getId()).getStatus()).isEqualTo(VirtualNodeStatus.ACTIVE);
        assertThat(dedupGroupItemMapper.selectById(i3.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.PENDING);
        assertThat(dedupGroupItemMapper.selectById(i1.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.PENDING);
        assertThat(dedupGroupItemMapper.selectById(i2.getId()).getActionStatus()).isEqualTo(DedupItemActionStatus.CLEANED);

        mockMvc.perform(get("/api/v1/dedup/groups").param("taskId", String.valueOf(task.getId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].groupStatus").value("PENDING"))
            .andExpect(jsonPath("$.data.items[0].activeFileCount").value(2))
            .andExpect(jsonPath("$.data.items[0].remainingReclaimableBytes").value(1000));
    }

    private String invokeConcurrentClean(CountDownLatch ready, CountDownLatch start, Long itemId) throws Exception {
        ready.countDown();
        start.await(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        try {
            return "OK:" + dedupCleanService.cleanItems(new DedupCleanRequest(List.of(itemId))).batchId();
        } catch (BusinessException ex) {
            if (ex.getErrorCode() == ErrorCode.CONFLICT) {
                return "CONFLICT";
            }
            throw ex;
        }
    }

    private StorageSource createSource(String suffix) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        StorageSource source = new StorageSource();
        source.setName(TEST_PREFIX + suffix);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath("/tmp/" + TEST_PREFIX + suffix);
        source.setEncryptedConfig("dummy-encrypted-config");
        source.setTotalBytes(1024L * 1024L);
        source.setUsedBytes(0L);
        source.setPriorityWeight(100);
        source.setHealthStatus(HealthStatus.ONLINE);
        source.setCreatedAt(now);
        source.setUpdatedAt(now);
        storageSourceMapper.insert(source);
        return source;
    }

    private DedupTask createTask(Long scopeSourceId) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        DedupTask task = new DedupTask();
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(DedupTaskStatus.COMPLETED);
        task.setScannedFiles(5);
        task.setL1Candidates(5);
        task.setL2Candidates(5);
        task.setDuplicateGroups(2);
        task.setReclaimableBytes(2500L);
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

    private VirtualNode createFile(Long sourceId, String keySuffix, String name, long fileSize) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        FileObject fo = new FileObject();
        fo.setStorageSourceId(sourceId);
        fo.setObjectKey(TEST_PREFIX + keySuffix);
        fo.setFileSize(fileSize);
        fo.setMimeType("application/octet-stream");
        fo.setRefCount(1);
        fo.setCreatedAt(now);
        fileObjectMapper.insert(fo);

        VirtualNode node = new VirtualNode();
        node.setParentId(0L);
        node.setName(TEST_PREFIX + name);
        node.setNodeType(VirtualNodeType.FILE);
        node.setLogicalPath("/" + TEST_PREFIX + name);
        node.setFileObjectId(fo.getId());
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
        return node;
    }

    private DedupGroupItem addItem(Long groupId, Long nodeId, boolean recommended) {
        DedupGroupItem item = new DedupGroupItem();
        item.setGroupId(groupId);
        item.setVirtualNodeId(nodeId);
        item.setRecommended(recommended);
        item.setActionStatus(DedupItemActionStatus.PENDING);
        dedupGroupItemMapper.insert(item);
        return item;
    }

    private void cleanUpTestData() {
        for (String batchId : createdBatchIds) {
            jdbcTemplate.update("DELETE FROM operation_snapshot WHERE batch_id = ?", batchId);
        }
        createdBatchIds.clear();
        for (Long taskId : createdTaskIds) {
            jdbcTemplate.update("DELETE FROM dedup_task WHERE id = ?", taskId);
        }
        createdTaskIds.clear();
        jdbcTemplate.update(
            "DELETE FROM operation_snapshot WHERE target_node_id IN (SELECT id FROM virtual_node WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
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
