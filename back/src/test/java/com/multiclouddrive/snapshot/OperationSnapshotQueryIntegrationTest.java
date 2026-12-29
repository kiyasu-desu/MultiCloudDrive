package com.multiclouddrive.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.NodeLatestSnapshotProjection;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.vfs.entity.VirtualNode;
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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 操作快照查询 Mapper 与 REST 接口 PostgreSQL 集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OperationSnapshotQueryIntegrationTest {

    /**
     * 集成测试专用前缀
     */
    private static final String TEST_PREFIX = "snap-qry-it-";

    /**
     * 模拟 MVC 执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * JSON 解析器
     */
    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 操作快照表 Mapper
     */
    @Autowired
    private OperationSnapshotMapper operationSnapshotMapper;

    /**
     * 虚拟节点表 Mapper
     */
    @Autowired
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * PostgreSQL 清理与辅助工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 测试前清理残留数据
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 测试后清理数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证批次聚合计数、倒序分页、通配符转义筛选及 JSONB 反序列化
     */
    @Test
    void shouldCountPaginateFilterBatchesAndDeserializeJsonb() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(100);
        VirtualNode n1 = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "a%b_1", base);
        VirtualNode n2 = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "plain-2", base);
        String b1 = TEST_PREFIX + "batch-1";
        String b2 = TEST_PREFIX + "batch-2";
        String b3 = TEST_PREFIX + "batch-3";

        insertSnapshot(b1, OperationType.RENAME, n1.getId(), SnapshotStatus.COMMITTED, base, "old%1", "a%b_1");
        insertSnapshot(b1, OperationType.RENAME, n2.getId(), SnapshotStatus.COMMITTED, base, "old2", "plain-2");
        insertSnapshot(b2, OperationType.MOVE, n1.getId(), SnapshotStatus.ROLLED_BACK, base.plusSeconds(10), "a%b_1", "a%b_1");
        insertSnapshot(b3, OperationType.SOFT_DELETE, n2.getId(), SnapshotStatus.COMMITTED, base.plusSeconds(20), "plain-2", "plain-2");

        assertThat(operationSnapshotMapper.countBatches(null, null, null)).isGreaterThanOrEqualTo(3L);
        assertThat(operationSnapshotMapper.countBatches("RENAME", "COMMITTED", "%a\\%b\\_1%")).isEqualTo(1L);
        assertThat(operationSnapshotMapper.countBatches(null, "ROLLED_BACK", "%" + TEST_PREFIX + "%")).isEqualTo(1L);
        assertThat(operationSnapshotMapper.countBatches(null, null, "%plain\\%2%")).isZero();

        List<String> page1 = operationSnapshotMapper.selectBatchIdsPage(null, null, "%" + TEST_PREFIX + "%", 2, 0);
        List<String> page2 = operationSnapshotMapper.selectBatchIdsPage(null, null, "%" + TEST_PREFIX + "%", 2, 2);
        assertThat(page1).containsExactly(b3, b2);
        assertThat(page2).containsExactly(b1);

        List<OperationSnapshot> rows = operationSnapshotMapper.selectByBatchIds(List.of(b1, b2));
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).getBeforeState().name()).isEqualTo("old%1");
        assertThat(rows.get(0).getAfterState().name()).isEqualTo("a%b_1");
        assertThat(operationSnapshotMapper.selectByBatchIds(List.of())).isEmpty();
    }

    /**
     * 验证节点最新已提交快照查询与 RESTORE 目录新增/移入子节点检测
     */
    @Test
    void shouldDetectLatestCommittedSnapshotAndNewerChildrenInRestoredDirs() {
        Instant t0 = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(60);
        Instant t1 = t0.plusSeconds(10);
        Instant t2 = t0.plusSeconds(20);

        VirtualNode cleanDir = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "clean", t0);
        cleanDir.setUpdatedAt(t1);
        virtualNodeMapper.updateById(cleanDir);
        VirtualNode cleanChild = insertNode(cleanDir.getId(), VirtualNodeType.DIR, "sub-clean", t0);
        cleanChild.setUpdatedAt(t1);
        virtualNodeMapper.updateById(cleanChild);

        VirtualNode renamedDir = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "renamed", t0);
        renamedDir.setUpdatedAt(t2);
        virtualNodeMapper.updateById(renamedDir);
        VirtualNode renamedChild = insertNode(renamedDir.getId(), VirtualNodeType.DIR, "sub-r", t0);
        renamedChild.setUpdatedAt(t2);
        virtualNodeMapper.updateById(renamedChild);

        VirtualNode newChildDir = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "with-new", t0);
        insertNode(newChildDir.getId(), VirtualNodeType.DIR, "fresh", t1.plusSeconds(1));

        VirtualNode movedInDir = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "with-moved", t0);
        VirtualNode oldMoved = insertNode(movedInDir.getId(), VirtualNodeType.DIR, "old-moved", t0);

        OperationSnapshot sClean = insertSnapshot(TEST_PREFIX + "r1", OperationType.RESTORE, cleanDir.getId(), SnapshotStatus.COMMITTED, t1, "clean", "clean");
        OperationSnapshot sRenamed = insertSnapshot(TEST_PREFIX + "r2", OperationType.RESTORE, renamedDir.getId(), SnapshotStatus.COMMITTED, t1, "renamed", "renamed");
        OperationSnapshot sNewChild = insertSnapshot(TEST_PREFIX + "r3", OperationType.RESTORE, newChildDir.getId(), SnapshotStatus.COMMITTED, t1, "with-new", "with-new");
        OperationSnapshot sMovedIn = insertSnapshot(TEST_PREFIX + "r4", OperationType.RESTORE, movedInDir.getId(), SnapshotStatus.COMMITTED, t1, "with-moved", "with-moved");
        OperationSnapshot sMoveChild = insertSnapshot(TEST_PREFIX + "mv", OperationType.MOVE, oldMoved.getId(), SnapshotStatus.COMMITTED, t2, "old-moved", "old-moved");
        insertSnapshot(TEST_PREFIX + "rb", OperationType.RENAME, cleanDir.getId(), SnapshotStatus.ROLLED_BACK, t2, "clean", "clean2");

        Map<Long, Long> latest = operationSnapshotMapper
            .selectLatestCommittedSnapshotIds(List.of(cleanDir.getId(), oldMoved.getId()))
            .stream()
            .collect(Collectors.toMap(NodeLatestSnapshotProjection::getTargetNodeId, NodeLatestSnapshotProjection::getLatestSnapshotId));
        assertThat(latest).containsEntry(cleanDir.getId(), sClean.getId())
            .containsEntry(oldMoved.getId(), sMoveChild.getId());

        List<Long> blocked = operationSnapshotMapper.selectRestoreSnapshotIdsWithNewerChildren(
            List.of(sClean.getId(), sRenamed.getId(), sNewChild.getId(), sMovedIn.getId())
        );
        assertThat(blocked).containsExactlyInAnyOrder(sNewChild.getId(), sMovedIn.getId());
    }

    /**
     * 端到端验证快照列表筛选分页、详情三态对照、脱敏与可回滚状态预判
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldQuerySnapshotsEndToEndWithRollbackabilityChecks() throws Exception {
        long parentId = mkdir(0L, TEST_PREFIX + "parent");
        long targetParentId = mkdir(0L, TEST_PREFIX + "dest");
        long childId = mkdir(parentId, TEST_PREFIX + "item%1");
        String renameBatch = mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", childId, "newName", TEST_PREFIX + "item%2"));
        String moveBatch = mutateBatch(patch("/api/v1/vfs/move"), Map.of("nodeIds", List.of(childId), "targetParentId", targetParentId));

        // 连续操作后旧批次被拦截、新批次可回滚；父目录更名仅改 logicalPath 不误拦
        mockMvc.perform(get("/api/v1/snapshots/" + renameBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false))
            .andExpect(jsonPath("$.data.nonRollbackReason").exists());
        mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", targetParentId, "newName", TEST_PREFIX + "dest-renamed"));
        String detailJson = mockMvc.perform(get("/api/v1/snapshots/" + moveBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(true))
            .andExpect(jsonPath("$.data.items[0].beforeState.parentId").value(parentId))
            .andExpect(jsonPath("$.data.items[0].afterState.parentId").value(targetParentId))
            .andExpect(jsonPath("$.data.items[0].currentState.logicalPath").value("/" + TEST_PREFIX + "dest-renamed/" + TEST_PREFIX + "item%2"))
            .andReturn().getResponse().getContentAsString();
        assertThat(detailJson).doesNotContain("encryptedConfig", "objectKey");

        // 通配符 % 按字面量匹配；分页与倒序生效
        mockMvc.perform(get("/api/v1/snapshots").param("opType", "MOVE").param("status", "COMMITTED")
                .param("keyword", TEST_PREFIX + "item%2").param("page", "1").param("pageSize", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].batchId").value(moveBatch));

        // 还原目录后未新增子项可回滚，新建活跃子目录后拦截；彻底销毁后标记 PURGED 且拦截
        long dirId = mkdir(0L, TEST_PREFIX + "rst-dir");
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(dirId)));
        String restoreBatch = mutateBatch(post("/api/v1/recycle/restore"), Map.of("nodeIds", List.of(dirId)));
        mockMvc.perform(get("/api/v1/snapshots/" + restoreBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(true));
        mkdir(dirId, "new-child");
        mockMvc.perform(get("/api/v1/snapshots/" + restoreBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false));

        long purgeId = mkdir(0L, TEST_PREFIX + "purge-dir");
        String delBatch = mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(purgeId)));
        mockMvc.perform(post("/api/v1/recycle/purge").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(purgeId)))))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/snapshots/" + delBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false))
            .andExpect(jsonPath("$.data.items[0].currentState.status").value("PURGED"));
        mockMvc.perform(get("/api/v1/snapshots/non-existent-batch")).andExpect(status().isNotFound());
    }

    /**
     * 端到端验证重名冲突（含回退根目录）与 {@code MOVE} 成环在列表与详情接口中均预判为不可回滚
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldPredictNameConflictAndMoveCycleAsNonRollbackableInListAndDetail() throws Exception {
        // 1. RENAME 后原目录新建同名目录
        long renParent = mkdir(0L, TEST_PREFIX + "pred-ren-p");
        long renTarget = mkdir(renParent, TEST_PREFIX + "orig-name");
        String renBatch = mutateBatch(patch("/api/v1/vfs/rename"),
            Map.of("nodeId", renTarget, "newName", TEST_PREFIX + "new-name"));
        mkdir(renParent, TEST_PREFIX + "orig-name");

        mockMvc.perform(get("/api/v1/snapshots/" + renBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false))
            .andExpect(jsonPath("$.data.nonRollbackReason").value(org.hamcrest.Matchers.containsString("同名")));
        mockMvc.perform(get("/api/v1/snapshots").param("keyword", renBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].batchId").value(renBatch))
            .andExpect(jsonPath("$.data.items[0].rollbackable").value(false))
            .andExpect(jsonPath("$.data.items[0].nonRollbackReason").value(org.hamcrest.Matchers.containsString("同名")));

        // 2. SOFT_DELETE 原父目录失效回退根目录且根目录存在同名目录
        long delParent = mkdir(0L, TEST_PREFIX + "pred-del-p");
        long delTarget = mkdir(delParent, TEST_PREFIX + "fb-dup");
        String delBatch = mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(delTarget)));
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(delParent)));
        mkdir(0L, TEST_PREFIX + "fb-dup");

        mockMvc.perform(get("/api/v1/snapshots/" + delBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false))
            .andExpect(jsonPath("$.data.nonRollbackReason").value(org.hamcrest.Matchers.containsString("同名")));

        // 3. MOVE 回滚成环在列表与详情均预判为不可回滚
        long cycA = mkdir(0L, TEST_PREFIX + "pred-cyc-a");
        long cycB = mkdir(cycA, TEST_PREFIX + "pred-cyc-b");
        String moveB = mutateBatch(patch("/api/v1/vfs/move"),
            Map.of("nodeIds", List.of(cycB), "targetParentId", 0L));
        mutateBatch(patch("/api/v1/vfs/move"), Map.of("nodeIds", List.of(cycA), "targetParentId", cycB));

        mockMvc.perform(get("/api/v1/snapshots/" + moveB))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false))
            .andExpect(jsonPath("$.data.nonRollbackReason").value(org.hamcrest.Matchers.containsString("循环引用")));
        mockMvc.perform(get("/api/v1/snapshots").param("keyword", moveB))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].batchId").value(moveB))
            .andExpect(jsonPath("$.data.items[0].rollbackable").value(false))
            .andExpect(jsonPath("$.data.items[0].nonRollbackReason").value(org.hamcrest.Matchers.containsString("循环引用")));
    }

    private long mkdir(long parentId, String name) throws Exception {
        String body = mockMvc.perform(post("/api/v1/vfs/mkdir").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("parentId", parentId, "name", name))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("id").asLong();
    }

    private String mutateBatch(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, Map<String, Object> payload) throws Exception {
        String body = mockMvc.perform(req.contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("batchId").asText();
    }

    private VirtualNode insertNode(long parentId, VirtualNodeType type, String name, Instant time) {
        VirtualNode node = new VirtualNode();
        node.setParentId(parentId);
        node.setNodeType(type);
        node.setName(name);
        node.setLogicalPath(parentId == 0L ? "/" + name : "/" + TEST_PREFIX + "p/" + name);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(time);
        node.setUpdatedAt(time);
        virtualNodeMapper.insert(node);
        return node;
    }

    private OperationSnapshot insertSnapshot(
        String batchId, OperationType opType, Long nodeId, SnapshotStatus status,
        Instant createdAt, String beforeName, String afterName
    ) {
        OperationSnapshot snap = new OperationSnapshot();
        snap.setBatchId(batchId);
        snap.setOpType(opType);
        snap.setTargetNodeId(nodeId);
        snap.setBeforeState(new NodeStateSnapshot(VirtualNodeType.DIR, 0L, beforeName, "/" + beforeName, VirtualNodeStatus.ACTIVE, null, null));
        snap.setAfterState(new NodeStateSnapshot(VirtualNodeType.DIR, 0L, afterName, "/" + afterName, VirtualNodeStatus.ACTIVE, null, null));
        snap.setStatus(status);
        snap.setCreatedAt(createdAt);
        snap.setRolledBackAt(status == SnapshotStatus.ROLLED_BACK ? createdAt.plusSeconds(1) : null);
        operationSnapshotMapper.insert(snap);
        return snap;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update("DELETE FROM operation_snapshot WHERE batch_id LIKE ?", TEST_PREFIX + "%");
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
    }
}
