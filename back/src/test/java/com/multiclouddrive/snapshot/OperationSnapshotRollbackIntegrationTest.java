package com.multiclouddrive.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddrive.recycle.service.RecycleSoftDeleteService;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 操作快照回滚 Mapper 与 REST 接口 PostgreSQL 集成测试
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OperationSnapshotRollbackIntegrationTest {

    /**
     * 集成测试专用前缀
     */
    private static final String TEST_PREFIX = "snap-rb-it-";

    /**
     * 并发测试等待超时秒数
     */
    private static final long CONCURRENCY_TIMEOUT_SECONDS = 15L;

    /**
     * HTTP 200 状态码常量
     */
    private static final int HTTP_OK = 200;

    /**
     * HTTP 409 状态码常量
     */
    private static final int HTTP_CONFLICT = 409;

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
     * 软删除服务（用于构造 DEDUP_CLEAN 快照）
     */
    @Autowired
    private RecycleSoftDeleteService recycleSoftDeleteService;

    /**
     * 编程式事务模板
     */
    @Autowired
    private TransactionTemplate transactionTemplate;

    /**
     * PostgreSQL 清理工具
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
     * 测试后清理测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证批次锁行查询反序列化 JSONB 与回滚状态更新幂等防重入
     */
    @Test
    void shouldLockBatchWithJsonbAndMarkRolledBackIdempotently() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode n1 = insertNode(TEST_PREFIX + "d1", now);
        VirtualNode n2 = insertNode(TEST_PREFIX + "d2", now);
        String batchId = TEST_PREFIX + "batch-1";
        insertSnapshot(batchId, n1.getId(), "old-1", "new-1", now);
        insertSnapshot(batchId, n2.getId(), "old-2", "new-2", now);

        assertThat(operationSnapshotMapper.selectByBatchIdForUpdate("  ")).isEmpty();

        List<OperationSnapshot> locked = transactionTemplate.execute(
            status -> operationSnapshotMapper.selectByBatchIdForUpdate(batchId)
        );
        assertThat(locked).hasSize(2);
        assertThat(locked.get(0).getBeforeState().name()).isEqualTo("old-1");
        assertThat(locked.get(0).getAfterState().name()).isEqualTo("new-1");
        assertThat(locked.get(1).getBeforeState().name()).isEqualTo("old-2");

        Instant rolledBackAt = now.plusSeconds(5);
        assertThat(operationSnapshotMapper.markBatchRolledBack(batchId, rolledBackAt)).isEqualTo(2);
        assertThat(operationSnapshotMapper.markBatchRolledBack(batchId, rolledBackAt.plusSeconds(1))).isZero();

        List<OperationSnapshot> updated = operationSnapshotMapper.selectByBatchId(batchId);
        assertThat(updated).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(SnapshotStatus.ROLLED_BACK);
            assertThat(row.getRolledBackAt()).isEqualTo(rolledBackAt);
        });
    }

    /**
     * 端到端验证 RENAME/MOVE 级联回滚、失效父目录回退、防成环、重名事务回滚与乱序/类型/404 拦截
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRollbackRenameAndMoveEndToEndWithSafetyGuards() throws Exception {
        long p1 = mkdir(0L, TEST_PREFIX + "p1");
        long p2 = mkdir(0L, TEST_PREFIX + "p2");
        long dir = mkdir(p1, TEST_PREFIX + "old-dir");
        long child = mkdir(dir, "sub");

        // RENAME 后父目录再更名，回滚 RENAME 按父目录实时路径级联，且不可重复回滚
        String renBatch = mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", dir, "newName", TEST_PREFIX + "new-dir"));
        mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", p1, "newName", TEST_PREFIX + "p1-renamed"));
        String rbRen = mockMvc.perform(post("/api/v1/snapshots/" + renBatch + "/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.restoredCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1))
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(0))
            .andReturn().getResponse().getContentAsString();
        assertThat(rbRen).doesNotContain("encryptedConfig", "objectKey");
        assertThat(virtualNodeMapper.selectById(child).getLogicalPath())
            .isEqualTo("/" + TEST_PREFIX + "p1-renamed/" + TEST_PREFIX + "old-dir/sub");
        mockMvc.perform(get("/api/v1/snapshots/" + renBatch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("ROLLED_BACK"))
            .andExpect(jsonPath("$.data.rollbackable").value(false));
        mockMvc.perform(post("/api/v1/snapshots/" + renBatch + "/rollback")).andExpect(status().isConflict());

        // MOVE 后原父目录软删除失效 -> 回退根目录; 重名冲突事务回滚
        long mvParent = mkdir(0L, TEST_PREFIX + "mv-src");
        long mvDir = mkdir(mvParent, TEST_PREFIX + "mv-dir");
        long mvChild = mkdir(mvDir, "leaf");
        String mvBatch = mutateBatch(patch("/api/v1/vfs/move"), Map.of("nodeIds", List.of(mvDir), "targetParentId", p2));
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(mvParent)));
        long rootDup = mkdir(0L, TEST_PREFIX + "mv-dir");
        mockMvc.perform(post("/api/v1/snapshots/" + mvBatch + "/rollback")).andExpect(status().isConflict());
        assertThat(operationSnapshotMapper.selectByBatchId(mvBatch).get(0).getStatus()).isEqualTo(SnapshotStatus.COMMITTED);
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(rootDup)));
        mockMvc.perform(post("/api/v1/snapshots/" + mvBatch + "/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(1))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1));
        assertThat(virtualNodeMapper.selectById(mvChild).getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "mv-dir/leaf");

        // 防成环与乱序拦截、未知批次 404
        long a = mkdir(0L, TEST_PREFIX + "cyc-a");
        long b = mkdir(a, TEST_PREFIX + "cyc-b");
        String moveB = mutateBatch(patch("/api/v1/vfs/move"), Map.of("nodeIds", List.of(b), "targetParentId", 0L));
        mutateBatch(patch("/api/v1/vfs/move"), Map.of("nodeIds", List.of(a), "targetParentId", b));
        mockMvc.perform(post("/api/v1/snapshots/" + moveB + "/rollback")).andExpect(status().isConflict());
        long seq = mkdir(0L, TEST_PREFIX + "seq");
        String seqRen = mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", seq, "newName", TEST_PREFIX + "seq-2"));
        mutateBatch(patch("/api/v1/vfs/move"), Map.of("nodeIds", List.of(seq), "targetParentId", p2));
        mockMvc.perform(post("/api/v1/snapshots/" + seqRen + "/rollback")).andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/snapshots/unknown-batch/rollback")).andExpect(status().isNotFound());
    }

    /**
     * 端到端验证 SOFT_DELETE/DEDUP_CLEAN/RESTORE 链式回滚、历史隔离、重名/PURGED/新增子项拦截
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRollbackSoftDeleteDedupCleanAndRestoreChainEndToEnd() throws Exception {
        long work = mkdir(0L, TEST_PREFIX + "work");
        long archive = mkdir(0L, TEST_PREFIX + "archive");
        long docs = mkdir(work, "docs");
        long sub = mkdir(docs, "sub");
        long isolated = mkdir(docs, "old-iso");

        // 历史已删除隔离项 + 软删除 docs + 还原至 /archive -> 链式回滚 RESTORE -> 父改名 -> 回滚 SOFT_DELETE
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(isolated)));
        String delDocs = mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(docs)));
        String rstDocs = mutateBatch(post("/api/v1/recycle/restore"), Map.of("nodeIds", List.of(docs), "targetParentId", archive));
        mockMvc.perform(post("/api/v1/snapshots/" + delDocs + "/rollback")).andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/snapshots/" + rstDocs + "/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.opType").value("RESTORE"))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1));
        VirtualNode docsRecycled = virtualNodeMapper.selectById(docs);
        assertThat(docsRecycled.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(docsRecycled.getParentId()).isZero();
        assertThat(docsRecycled.getOriginalParentId()).isEqualTo(work);
        assertThat(docsRecycled.getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "work/docs");
        assertThat(virtualNodeMapper.selectById(sub).getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "work/docs/sub");

        mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", work, "newName", TEST_PREFIX + "work-v2"));
        mockMvc.perform(post("/api/v1/snapshots/" + delDocs + "/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.opType").value("SOFT_DELETE"))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1))
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(0));
        assertThat(virtualNodeMapper.selectById(sub).getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "work-v2/docs/sub");
        assertThat(virtualNodeMapper.selectById(isolated).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(virtualNodeMapper.selectById(isolated).getParentId()).isZero();

        // DEDUP_CLEAN 原父失效回退根目录；重名冲突事务回滚；PURGED 拦截
        long ddParent = mkdir(0L, TEST_PREFIX + "dd-p");
        long ddDir = mkdir(ddParent, TEST_PREFIX + "dd-item");
        String ddBatch = recycleSoftDeleteService.softDeleteNodes(List.of(ddDir), OperationType.DEDUP_CLEAN).batchId();
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(ddParent)));
        long dup = mkdir(0L, TEST_PREFIX + "dd-item");
        mockMvc.perform(post("/api/v1/snapshots/" + ddBatch + "/rollback")).andExpect(status().isConflict());
        assertThat(operationSnapshotMapper.selectByBatchId(ddBatch).get(0).getStatus()).isEqualTo(SnapshotStatus.COMMITTED);
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(dup)));
        mockMvc.perform(post("/api/v1/snapshots/" + ddBatch + "/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.opType").value("DEDUP_CLEAN"))
            .andExpect(jsonPath("$.data.fallbackToRootCount").value(1));

        long pg = mkdir(0L, TEST_PREFIX + "pg");
        String pgDel = mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(pg)));
        mockMvc.perform(post("/api/v1/recycle/purge").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nodeIds", List.of(pg)))))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/snapshots/" + pgDel + "/rollback")).andExpect(status().isConflict());

        // RESTORE 后父目录更名不误拦，新建子项或移入旧目录则拦截 409
        long rp = mkdir(0L, TEST_PREFIX + "rp");
        long rd = mkdir(rp, "rd");
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(rd)));
        String rdRst = mutateBatch(post("/api/v1/recycle/restore"), Map.of("nodeIds", List.of(rd)));
        mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", rp, "newName", TEST_PREFIX + "rp-v2"));
        mockMvc.perform(get("/api/v1/snapshots/" + rdRst))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(true));
        long newcomer = mkdir(rd, "fresh");
        mockMvc.perform(post("/api/v1/snapshots/" + rdRst + "/rollback")).andExpect(status().isConflict());
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(newcomer)));
        long oldMover = mkdir(0L, TEST_PREFIX + "old-mv");
        mutateBatch(patch("/api/v1/vfs/move"), Map.of("nodeIds", List.of(oldMover), "targetParentId", rd));
        mockMvc.perform(post("/api/v1/snapshots/" + rdRst + "/rollback")).andExpect(status().isConflict());
    }

    /**
     * 验证子节点变更回滚后父目录 {@code RESTORE} 批次恢复可回滚，
     * 且更早批次在本次还原后逆序回滚将老节点放回目录时仍准确拦截 {@code 409}
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldAllowRestoreRollbackAfterChildChangeRolledBackAndBlockOlderBatchReinsertion() throws Exception {
        long docs = mkdir(0L, TEST_PREFIX + "chain-docs");
        long sub = mkdir(docs, "sub");
        long oldIso = mkdir(docs, "old-iso");

        String b0 = mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(oldIso)));
        mutateBatch(post("/api/v1/recycle/soft-delete"), Map.of("nodeIds", List.of(docs)));
        String b1 = mutateBatch(post("/api/v1/recycle/restore"), Map.of("nodeIds", List.of(docs)));

        String b2 = mutateBatch(patch("/api/v1/vfs/rename"), Map.of("nodeId", sub, "newName", "sub-v2"));
        mockMvc.perform(get("/api/v1/snapshots/" + b1))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false));
        mockMvc.perform(post("/api/v1/snapshots/" + b1 + "/rollback")).andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/snapshots/" + b2 + "/rollback")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/snapshots/" + b1))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(true));
        mockMvc.perform(post("/api/v1/snapshots/" + b1 + "/rollback"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.opType").value("RESTORE"))
            .andExpect(jsonPath("$.data.cascadedDescendantCount").value(1));
        assertThat(virtualNodeMapper.selectById(docs).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(virtualNodeMapper.selectById(sub).getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);

        String b3 = mutateBatch(post("/api/v1/recycle/restore"), Map.of("nodeIds", List.of(docs)));
        mockMvc.perform(post("/api/v1/snapshots/" + b0 + "/rollback")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/snapshots/" + b3))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rollbackable").value(false));
        mockMvc.perform(post("/api/v1/snapshots/" + b3 + "/rollback")).andExpect(status().isConflict());
    }

    /**
     * 验证并发回滚同一批次串行化无死锁（仅一方成功），且 {@code MOVE} 回滚与原父目录并发移动时绝不误回退根目录
     *
     * @throws Exception MockMvc 或并发异常
     */
    @Test
    void shouldSerializeConcurrentRollbackAndPreventFalseFallbackDuringParentMove() throws Exception {
        long target = mkdir(0L, TEST_PREFIX + "conc-ren-old");
        String renBatch = mutateBatch(patch("/api/v1/vfs/rename"),
            Map.of("nodeId", target, "newName", TEST_PREFIX + "conc-ren-new"));

        CountDownLatch ready1 = new CountDownLatch(2);
        CountDownLatch start1 = new CountDownLatch(1);
        AtomicInteger statusA = new AtomicInteger();
        AtomicInteger statusB = new AtomicInteger();
        AtomicReference<Throwable> error1 = new AtomicReference<>();

        Thread rbA = new Thread(
            () -> runPostConcurrently("/api/v1/snapshots/" + renBatch + "/rollback", null, ready1, start1, statusA, error1),
            "snap-rb-race-a"
        );
        Thread rbB = new Thread(
            () -> runPostConcurrently("/api/v1/snapshots/" + renBatch + "/rollback", null, ready1, start1, statusB, error1),
            "snap-rb-race-b"
        );
        rbA.start();
        rbB.start();
        assertThat(ready1.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start1.countDown();
        rbA.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));
        rbB.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));

        assertThat(rbA.isAlive()).isFalse();
        assertThat(rbB.isAlive()).isFalse();
        assertThat(error1.get()).isNull();
        assertThat(List.of(statusA.get(), statusB.get())).containsExactlyInAnyOrder(HTTP_OK, HTTP_CONFLICT);
        assertThat(virtualNodeMapper.selectById(target).getName()).isEqualTo(TEST_PREFIX + "conc-ren-old");
        assertThat(operationSnapshotMapper.selectByBatchId(renBatch).get(0).getStatus())
            .isEqualTo(SnapshotStatus.ROLLED_BACK);

        long work = mkdir(0L, TEST_PREFIX + "conc-work");
        long archive = mkdir(0L, TEST_PREFIX + "conc-archive");
        String movingName = TEST_PREFIX + "conc-moving";
        long moving = mkdir(work, movingName);
        String mvBatch = mutateBatch(patch("/api/v1/vfs/move"),
            Map.of("nodeIds", List.of(moving), "targetParentId", 0L));
        String moveWorkBody = objectMapper.writeValueAsString(
            Map.of("nodeIds", List.of(work), "targetParentId", archive)
        );

        CountDownLatch ready2 = new CountDownLatch(2);
        CountDownLatch start2 = new CountDownLatch(1);
        AtomicInteger rollbackStatus = new AtomicInteger();
        AtomicInteger moveStatus = new AtomicInteger();
        AtomicReference<Throwable> error2 = new AtomicReference<>();

        Thread rbMove = new Thread(
            () -> runPostConcurrently("/api/v1/snapshots/" + mvBatch + "/rollback", null, ready2, start2, rollbackStatus, error2),
            "snap-rb-mv-race"
        );
        Thread moveWork = new Thread(
            () -> runPatchConcurrently("/api/v1/vfs/move", moveWorkBody, ready2, start2, moveStatus, error2),
            "snap-parent-mv-race"
        );
        rbMove.start();
        moveWork.start();
        assertThat(ready2.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        start2.countDown();
        rbMove.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));
        moveWork.join(TimeUnit.SECONDS.toMillis(CONCURRENCY_TIMEOUT_SECONDS));

        assertThat(rbMove.isAlive()).isFalse();
        assertThat(moveWork.isAlive()).isFalse();
        assertThat(error2.get()).isNull();
        assertThat(rollbackStatus.get()).isIn(HTTP_OK, HTTP_CONFLICT);
        assertThat(moveStatus.get()).isIn(HTTP_OK, HTTP_CONFLICT);
        assertThat(List.of(rollbackStatus.get(), moveStatus.get())).contains(HTTP_OK);

        VirtualNode finalWork = virtualNodeMapper.selectById(work);
        VirtualNode finalMoving = virtualNodeMapper.selectById(moving);
        if (rollbackStatus.get() == HTTP_OK) {
            assertThat(finalMoving.getParentId()).isEqualTo(work);
            assertThat(finalMoving.getLogicalPath()).isEqualTo(finalWork.getLogicalPath() + "/" + movingName);
            assertThat(operationSnapshotMapper.selectByBatchId(mvBatch).get(0).getStatus())
                .isEqualTo(SnapshotStatus.ROLLED_BACK);
        } else {
            assertThat(finalMoving.getParentId()).isZero();
            assertThat(finalMoving.getLogicalPath()).isEqualTo("/" + movingName);
            assertThat(operationSnapshotMapper.selectByBatchId(mvBatch).get(0).getStatus())
                .isEqualTo(SnapshotStatus.COMMITTED);
        }
    }

    private void runPostConcurrently(
        String url,
        String body,
        CountDownLatch ready,
        CountDownLatch start,
        AtomicInteger statusHolder,
        AtomicReference<Throwable> errorHolder
    ) {
        ready.countDown();
        try {
            if (!start.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                errorHolder.compareAndSet(null, new AssertionError("并发测试发令超时"));
                return;
            }
            MockHttpServletRequestBuilder req = post(url);
            if (body != null) {
                req.contentType(MediaType.APPLICATION_JSON).content(body);
            }
            statusHolder.set(mockMvc.perform(req).andReturn().getResponse().getStatus());
        } catch (Throwable ex) {
            errorHolder.compareAndSet(null, ex);
        }
    }

    private void runPatchConcurrently(
        String url,
        String body,
        CountDownLatch ready,
        CountDownLatch start,
        AtomicInteger statusHolder,
        AtomicReference<Throwable> errorHolder
    ) {
        ready.countDown();
        try {
            if (!start.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                errorHolder.compareAndSet(null, new AssertionError("并发测试发令超时"));
                return;
            }
            statusHolder.set(mockMvc.perform(patch(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                .andReturn().getResponse().getStatus());
        } catch (Throwable ex) {
            errorHolder.compareAndSet(null, ex);
        }
    }

    private long mkdir(long parentId, String name) throws Exception {
        String body = mockMvc.perform(post("/api/v1/vfs/mkdir").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("parentId", parentId, "name", name))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("id").asLong();
    }

    private String mutateBatch(MockHttpServletRequestBuilder req, Map<String, Object> payload) throws Exception {
        String body = mockMvc.perform(req.contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("batchId").asText();
    }

    private VirtualNode insertNode(String name, Instant now) {
        VirtualNode node = new VirtualNode();
        node.setParentId(0L);
        node.setNodeType(VirtualNodeType.DIR);
        node.setName(name);
        node.setLogicalPath("/" + name);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
        return node;
    }

    private void insertSnapshot(String batchId, Long nodeId, String beforeName, String afterName, Instant now) {
        OperationSnapshot snap = new OperationSnapshot();
        snap.setBatchId(batchId);
        snap.setOpType(OperationType.RENAME);
        snap.setTargetNodeId(nodeId);
        snap.setBeforeState(new NodeStateSnapshot(VirtualNodeType.DIR, 0L, beforeName, "/" + beforeName, VirtualNodeStatus.ACTIVE, null, null));
        snap.setAfterState(new NodeStateSnapshot(VirtualNodeType.DIR, 0L, afterName, "/" + afterName, VirtualNodeStatus.ACTIVE, null, null));
        snap.setStatus(SnapshotStatus.COMMITTED);
        snap.setCreatedAt(now);
        operationSnapshotMapper.insert(snap);
    }

    private void cleanUpTestData() {
        jdbcTemplate.update("DELETE FROM operation_snapshot WHERE batch_id LIKE ?", TEST_PREFIX + "%");
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
    }
}
