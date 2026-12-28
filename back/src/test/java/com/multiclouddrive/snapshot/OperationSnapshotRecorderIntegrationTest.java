package com.multiclouddrive.snapshot;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.snapshot.entity.OperationSnapshot;
import com.multiclouddrive.snapshot.mapper.OperationSnapshotMapper;
import com.multiclouddrive.snapshot.model.NodeStateSnapshot;
import com.multiclouddrive.snapshot.model.OperationType;
import com.multiclouddrive.snapshot.model.SnapshotStatus;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder;
import com.multiclouddrive.snapshot.service.OperationSnapshotRecorder.NodeChange;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link OperationSnapshotRecorder} 与 PostgreSQL {@code jsonb} 往返及事务原子性集成测试
 */
@SpringBootTest
@ActiveProfiles("test")
class OperationSnapshotRecorderIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "snap-it-";

    /**
     * 测试用不存在的虚拟节点主键 ID
     */
    private static final long NON_EXISTENT_NODE_ID = 9_999_999_999L;

    /**
     * 操作快照记录服务
     */
    @Autowired
    private OperationSnapshotRecorder snapshotRecorder;

    /**
     * 操作快照表 Mapper
     */
    @Autowired
    private OperationSnapshotMapper snapshotMapper;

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
     * PostgreSQL 查询与清理工具
     */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 用例执行前清理残留测试数据
     */
    @BeforeEach
    void setUp() {
        cleanUpTestData();
    }

    /**
     * 用例执行后按测试前缀清理虚拟节点（外键 {@code ON DELETE CASCADE} 自动清理关联快照）
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证批量快照写入真实 PostgreSQL {@code jsonb} 列、SQL 原生操作符提取及 MyBatis-Plus 回读映射
     */
    @Test
    void shouldPersistAndReadBackBatchSnapshotsAsRealPostgresJsonb() {
        VirtualNode node1 = insertActiveDirectory(TEST_PREFIX + "dir-1");
        VirtualNode node2 = insertActiveDirectory(TEST_PREFIX + "dir-2");
        Instant deletedAt = Instant.parse("2026-12-28T11:45:30.123456Z");

        NodeStateSnapshot before1 = NodeStateSnapshot.from(node1);
        NodeStateSnapshot after1 = new NodeStateSnapshot(
            VirtualNodeType.DIR, 0L, TEST_PREFIX + "dir-1-moved",
            "/" + TEST_PREFIX + "dir-1-moved", VirtualNodeStatus.RECYCLED, 0L, deletedAt
        );
        NodeStateSnapshot before2 = NodeStateSnapshot.from(node2);
        NodeStateSnapshot after2 = new NodeStateSnapshot(
            VirtualNodeType.DIR, 0L, TEST_PREFIX + "dir-2-moved",
            "/" + TEST_PREFIX + "dir-2-moved", VirtualNodeStatus.ACTIVE, null, null
        );

        String batchId = snapshotRecorder.recordBatch(OperationType.MOVE, List.of(
            new NodeChange(node1.getId(), before1, after1),
            new NodeChange(node2.getId(), before2, after2)
        ));

        assertThat(batchId).isNotBlank();
        List<OperationSnapshot> loaded = snapshotMapper.selectByBatchId(batchId);
        assertThat(loaded).hasSize(2);
        assertThat(loaded.get(0).getBatchId()).isEqualTo(batchId);
        assertThat(loaded.get(1).getBatchId()).isEqualTo(batchId);
        assertThat(loaded.get(0).getOpType()).isEqualTo(OperationType.MOVE);
        assertThat(loaded.get(0).getStatus()).isEqualTo(SnapshotStatus.COMMITTED);
        assertThat(loaded.getFirst().getRolledBackAt()).isNull();
        assertThat(loaded.get(0).getBeforeState()).isEqualTo(before1);
        assertThat(loaded.get(0).getAfterState()).isEqualTo(after1);
        assertThat(loaded.get(1).getBeforeState()).isEqualTo(before2);
        assertThat(loaded.get(1).getAfterState()).isEqualTo(after2);

        List<OperationSnapshot> byNode = snapshotMapper.selectByTargetNodeId(node1.getId());
        assertThat(byNode).hasSize(1);
        assertThat(byNode.getFirst().getBatchId()).isEqualTo(batchId);

        List<Map<String, Object>> rawRows = jdbcTemplate.queryForList(
            "SELECT pg_typeof(before_state)::text AS col_type, "
                + "before_state->>'logicalPath' AS before_path, "
                + "after_state->>'name' AS after_name, "
                + "after_state->>'deletedAt' AS after_deleted_at "
                + "FROM operation_snapshot WHERE batch_id = ? ORDER BY id ",
            batchId
        );
        assertThat(rawRows).hasSize(2);
        assertThat(rawRows.getFirst().get("col_type")).isEqualTo("jsonb");
        assertThat(rawRows.getFirst().get("before_path")).isEqualTo("/" + TEST_PREFIX + "dir-1");
        assertThat(rawRows.get(0).get("after_name")).isEqualTo(TEST_PREFIX + "dir-1-moved");
        assertThat(rawRows.get(0).get("after_deleted_at")).isEqualTo("2026-12-28T11:45:30.123456Z");
        assertThat(rawRows.get(1).get("col_type")).isEqualTo("jsonb");
        assertThat(rawRows.get(1).get("after_deleted_at")).isNull();
    }

    /**
     * 验证单条快照便捷方法 {@code recordSingle} 正常落库并回读
     */
    @Test
    void shouldPersistSingleSnapshotViaConvenienceMethod() {
        VirtualNode node = insertActiveDirectory(TEST_PREFIX + "single");
        NodeStateSnapshot before = NodeStateSnapshot.from(node);
        NodeStateSnapshot after = new NodeStateSnapshot(
            VirtualNodeType.DIR, 0L, TEST_PREFIX + "renamed",
            "/" + TEST_PREFIX + "renamed", VirtualNodeStatus.ACTIVE, null, null
        );

        String batchId = snapshotRecorder.recordSingle(OperationType.RENAME, node.getId(), before, after);
        List<OperationSnapshot> loaded = snapshotMapper.selectByBatchId(batchId);
        assertThat(loaded).hasSize(1);
        assertThat(loaded.getFirst().getOpType()).isEqualTo(OperationType.RENAME);
        assertThat(loaded.getFirst().getTargetNodeId()).isEqualTo(node.getId());
        assertThat(loaded.getFirst().getAfterState()).isEqualTo(after);
    }

    /**
     * 验证快照记录加入外层事务并在外层回滚时同步回滚（无脏快照残留）
     */
    @Test
    void shouldRollbackSnapshotsWhenOuterTransactionRollsBack() {
        VirtualNode node = insertActiveDirectory(TEST_PREFIX + "tx-rollback");
        NodeStateSnapshot state = NodeStateSnapshot.from(node);

        String batchId = transactionTemplate.execute(status -> {
            String generated = snapshotRecorder.recordSingle(OperationType.SOFT_DELETE, node.getId(), state, state);
            assertThat(snapshotMapper.selectByBatchId(generated)).hasSize(1);
            status.setRollbackOnly();
            return generated;
        });

        assertThat(snapshotMapper.selectByBatchId(batchId)).isEmpty();
    }

    /**
     * 验证批次内部分记录触发外键约束异常时，整批记录原子回滚
     */
    @Test
    void shouldRollbackEntireBatchWhenAnyInsertViolatesForeignKey() {
        VirtualNode validNode = insertActiveDirectory(TEST_PREFIX + "atomic");
        NodeStateSnapshot state = NodeStateSnapshot.from(validNode);

        assertThatThrownBy(() -> snapshotRecorder.recordBatch(OperationType.MOVE, List.of(
            new NodeChange(validNode.getId(), state, state),
            new NodeChange(NON_EXISTENT_NODE_ID, state, state)
        ))).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(snapshotMapper.selectByTargetNodeId(validNode.getId())).isEmpty();
    }

    /**
     * 验证非法输入校验与 Mapper 空值查询安全兜底
     */
    @Test
    void shouldValidateArgumentsAndHandleNullMapperQueries() {
        VirtualNode node = insertActiveDirectory(TEST_PREFIX + "validation");
        NodeStateSnapshot state = NodeStateSnapshot.from(node);

        assertThatThrownBy(() -> snapshotRecorder.recordBatch(null, List.of(new NodeChange(node.getId(), state, state))))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> snapshotRecorder.recordBatch(OperationType.MOVE, List.of()))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> snapshotRecorder.recordBatch(OperationType.MOVE, Arrays.asList((NodeChange) null)))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> snapshotRecorder.recordSingle(OperationType.MOVE, 0L, state, state))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> snapshotRecorder.recordSingle(OperationType.MOVE, node.getId(), null, state))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> snapshotRecorder.recordSingle(OperationType.MOVE, node.getId(), state, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThat(snapshotMapper.selectByBatchId(null)).isEmpty();
        assertThat(snapshotMapper.selectByBatchId("   ")).isEmpty();
        assertThat(snapshotMapper.selectByTargetNodeId(null)).isEmpty();
    }

    private VirtualNode insertActiveDirectory(String name) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode node = new VirtualNode();
        node.setParentId(0L);
        node.setNodeType(VirtualNodeType.DIR);
        node.setName(name);
        node.setLogicalPath("/" + name);
        node.setFileObjectId(null);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
        return node;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
    }
}
