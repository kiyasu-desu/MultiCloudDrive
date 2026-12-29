package com.multiclouddrive.snapshot;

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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 操作快照回滚 Mapper PostgreSQL 集成测试
 */
@SpringBootTest
@ActiveProfiles("test")
class OperationSnapshotRollbackIntegrationTest {

    /**
     * 集成测试专用前缀
     */
    private static final String TEST_PREFIX = "snap-rb-it-";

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
