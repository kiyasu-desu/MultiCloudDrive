package com.multiclouddrive.dedup;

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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 查重三表基础 Mapper（{@link DedupTaskMapper}、{@link DedupGroupMapper}、{@link DedupGroupItemMapper}）
 * 与 PostgreSQL 约束及级联行为集成测试
 */
@SpringBootTest
@ActiveProfiles("test")
class DedupMapperIntegrationTest {

    /**
     * 集成测试专用命名前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "dedup-mapper-it-";

    /**
     * 测试用密文占位符（非真实凭据）
     */
    private static final String PLACEHOLDER_CIPHER = "test-placeholder-cipher";

    /**
     * 测试用基准目录路径
     */
    private static final String TEST_BASE_PATH = "/mock-root";

    /**
     * 测试用文件大小（字节）
     */
    private static final long TEST_FILE_SIZE = 2048L;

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
     * 用例执行后按外键安全顺序清理测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证查重三表 CRUD、{@code l1_candidates}/{@code l2_candidates}/{@code is_recommended} 列映射及空参数兜底
     */
    @Test
    void shouldPersistUpdateAndQueryDedupTablesWithAccurateColumnMapping() {
        StorageSource source = insertStorageSource(TEST_PREFIX + "src-main");
        FileObject fo1 = insertFileObject(source.getId(), TEST_PREFIX + "obj-1");
        FileObject fo2 = insertFileObject(source.getId(), TEST_PREFIX + "obj-2");
        VirtualNode node1 = insertFileNode(TEST_PREFIX + "file-1.bin", fo1.getId());
        VirtualNode node2 = insertFileNode(TEST_PREFIX + "file-2.bin", fo2.getId());

        Instant startedAt = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(10);
        Instant finishedAt = startedAt.plusSeconds(5);

        DedupTask task = new DedupTask();
        task.setScopeSourceId(source.getId());
        task.setStatus(DedupTaskStatus.RUNNING);
        task.setScannedFiles(12);
        task.setL1Candidates(6);
        task.setL2Candidates(4);
        task.setDuplicateGroups(0);
        task.setReclaimableBytes(0L);
        task.setErrorMessage(TEST_PREFIX + "running");
        task.setStartedAt(startedAt);
        dedupTaskMapper.insert(task);

        DedupTask loadedRunning = dedupTaskMapper.selectById(task.getId());
        assertThat(loadedRunning).isNotNull();
        assertThat(loadedRunning.getScopeSourceId()).isEqualTo(source.getId());
        assertThat(loadedRunning.getStatus()).isEqualTo(DedupTaskStatus.RUNNING);
        assertThat(loadedRunning.getScannedFiles()).isEqualTo(12);
        assertThat(loadedRunning.getL1Candidates()).isEqualTo(6);
        assertThat(loadedRunning.getL2Candidates()).isEqualTo(4);
        assertThat(loadedRunning.getStartedAt()).isEqualTo(startedAt);
        assertThat(loadedRunning.getFinishedAt()).isNull();

        task.setStatus(DedupTaskStatus.COMPLETED);
        task.setDuplicateGroups(1);
        task.setReclaimableBytes(TEST_FILE_SIZE);
        task.setErrorMessage(TEST_PREFIX + "done");
        task.setFinishedAt(finishedAt);
        dedupTaskMapper.updateById(task);

        DedupTask loadedCompleted = dedupTaskMapper.selectById(task.getId());
        assertThat(loadedCompleted.getStatus()).isEqualTo(DedupTaskStatus.COMPLETED);
        assertThat(loadedCompleted.getDuplicateGroups()).isEqualTo(1);
        assertThat(loadedCompleted.getReclaimableBytes()).isEqualTo(TEST_FILE_SIZE);
        assertThat(loadedCompleted.getFinishedAt()).isEqualTo(finishedAt);

        assertThat(dedupTaskMapper.selectRecentTasks(5))
            .extracting(DedupTask::getId)
            .contains(task.getId());
        assertThat(dedupTaskMapper.selectRecentTasks(0)).isEmpty();
        assertThat(dedupTaskMapper.selectRecentTasks(-1)).isEmpty();
        assertThat(dedupTaskMapper.selectByStatus(DedupTaskStatus.COMPLETED))
            .extracting(DedupTask::getId)
            .contains(task.getId());
        assertThat(dedupTaskMapper.selectLatestByStatus(DedupTaskStatus.COMPLETED).getId())
            .isEqualTo(task.getId());
        assertThat(dedupTaskMapper.selectByStatus(null)).isEmpty();
        assertThat(dedupTaskMapper.selectLatestByStatus(null)).isNull();

        DedupGroup group = new DedupGroup();
        group.setTaskId(task.getId());
        group.setMatchType(DedupMatchType.EXACT_SHA256);
        group.setFingerprint(TEST_PREFIX + "fp-exact");
        group.setFileSize(TEST_FILE_SIZE);
        group.setFileCount(2);
        group.setReclaimableBytes(TEST_FILE_SIZE);
        dedupGroupMapper.insert(group);

        DedupGroup loadedGroup = dedupGroupMapper.selectById(group.getId());
        assertThat(loadedGroup).isNotNull();
        assertThat(loadedGroup.getTaskId()).isEqualTo(task.getId());
        assertThat(loadedGroup.getMatchType()).isEqualTo(DedupMatchType.EXACT_SHA256);
        assertThat(loadedGroup.getFingerprint()).isEqualTo(TEST_PREFIX + "fp-exact");
        assertThat(loadedGroup.getFileSize()).isEqualTo(TEST_FILE_SIZE);
        assertThat(loadedGroup.getFileCount()).isEqualTo(2);
        assertThat(loadedGroup.getReclaimableBytes()).isEqualTo(TEST_FILE_SIZE);

        assertThat(dedupGroupMapper.selectByTaskId(task.getId()))
            .extracting(DedupGroup::getId)
            .containsExactly(group.getId());
        assertThat(dedupGroupMapper.countByTaskId(task.getId())).isEqualTo(1L);
        assertThat(dedupGroupMapper.selectByTaskId(null)).isEmpty();
        assertThat(dedupGroupMapper.countByTaskId(null)).isZero();

        // 先插入非推荐项，再插入推荐项，验证排序将推荐项置顶且 Boolean 字段映射正确
        DedupGroupItem normalItem = new DedupGroupItem();
        normalItem.setGroupId(group.getId());
        normalItem.setVirtualNodeId(node1.getId());
        normalItem.setRecommended(Boolean.FALSE);
        normalItem.setActionStatus(DedupItemActionStatus.PENDING);
        dedupGroupItemMapper.insert(normalItem);

        DedupGroupItem recommendedItem = new DedupGroupItem();
        recommendedItem.setGroupId(group.getId());
        recommendedItem.setVirtualNodeId(node2.getId());
        recommendedItem.setRecommended(Boolean.TRUE);
        recommendedItem.setActionStatus(DedupItemActionStatus.PENDING);
        dedupGroupItemMapper.insert(recommendedItem);

        List<DedupGroupItem> groupItems = dedupGroupItemMapper.selectByGroupId(group.getId());
        assertThat(groupItems).hasSize(2);
        assertThat(groupItems.getFirst().getId()).isEqualTo(recommendedItem.getId());
        assertThat(groupItems.getFirst().getRecommended()).isTrue();
        assertThat(groupItems.getFirst().getActionStatus()).isEqualTo(DedupItemActionStatus.PENDING);
        assertThat(groupItems.get(1).getId()).isEqualTo(normalItem.getId());
        assertThat(groupItems.get(1).getRecommended()).isFalse();

        normalItem.setActionStatus(DedupItemActionStatus.CLEANED);
        recommendedItem.setActionStatus(DedupItemActionStatus.KEPT);
        dedupGroupItemMapper.updateById(normalItem);
        dedupGroupItemMapper.updateById(recommendedItem);

        assertThat(dedupGroupItemMapper.selectById(normalItem.getId()).getActionStatus())
            .isEqualTo(DedupItemActionStatus.CLEANED);
        assertThat(dedupGroupItemMapper.selectById(recommendedItem.getId()).getActionStatus())
            .isEqualTo(DedupItemActionStatus.KEPT);
        assertThat(dedupGroupItemMapper.selectByGroupIds(List.of(group.getId()))).hasSize(2);
        assertThat(dedupGroupItemMapper.selectByVirtualNodeId(node2.getId()))
            .extracting(DedupGroupItem::getId)
            .containsExactly(recommendedItem.getId());

        assertThat(dedupGroupItemMapper.selectByGroupId(null)).isEmpty();
        assertThat(dedupGroupItemMapper.selectByGroupIds(null)).isEmpty();
        assertThat(dedupGroupItemMapper.selectByGroupIds(List.of())).isEmpty();
        assertThat(dedupGroupItemMapper.selectByVirtualNodeId(null)).isEmpty();
    }

    /**
     * 验证 {@code uk_dedup_item_group_node} 唯一约束与 {@code file_count >= 2} 检查约束生效
     */
    @Test
    void shouldEnforceUniqueConstraintAndCheckConstraints() {
        StorageSource source = insertStorageSource(TEST_PREFIX + "src-constraint");
        FileObject fo = insertFileObject(source.getId(), TEST_PREFIX + "obj-c");
        VirtualNode node = insertFileNode(TEST_PREFIX + "file-c.bin", fo.getId());

        DedupTask task = insertRunningTask(source.getId(), TEST_PREFIX + "task-constraint");
        DedupGroup group = insertExactGroup(task.getId(), TEST_PREFIX + "fp-constraint");

        DedupGroupItem firstItem = new DedupGroupItem();
        firstItem.setGroupId(group.getId());
        firstItem.setVirtualNodeId(node.getId());
        firstItem.setRecommended(Boolean.TRUE);
        firstItem.setActionStatus(DedupItemActionStatus.PENDING);
        dedupGroupItemMapper.insert(firstItem);

        DedupGroupItem duplicateItem = new DedupGroupItem();
        duplicateItem.setGroupId(group.getId());
        duplicateItem.setVirtualNodeId(node.getId());
        duplicateItem.setRecommended(Boolean.FALSE);
        duplicateItem.setActionStatus(DedupItemActionStatus.PENDING);
        assertThatThrownBy(() -> dedupGroupItemMapper.insert(duplicateItem))
            .isInstanceOf(DataIntegrityViolationException.class);

        DedupGroup invalidGroup = new DedupGroup();
        invalidGroup.setTaskId(task.getId());
        invalidGroup.setMatchType(DedupMatchType.EXACT_SHA256);
        invalidGroup.setFingerprint(TEST_PREFIX + "fp-invalid");
        invalidGroup.setFileSize(TEST_FILE_SIZE);
        invalidGroup.setFileCount(1);
        invalidGroup.setReclaimableBytes(0L);
        assertThatThrownBy(() -> dedupGroupMapper.insert(invalidGroup))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * 验证外键级联删除（节点/任务）及删除范围存储源时 {@code scope_source_id} 自动置空语义
     */
    @Test
    void shouldCascadeDeleteItemsGroupsAndSetNullScopeSource() {
        StorageSource dataSource = insertStorageSource(TEST_PREFIX + "src-data");
        StorageSource scopeOnlySource = insertStorageSource(TEST_PREFIX + "src-scope");
        FileObject fo1 = insertFileObject(dataSource.getId(), TEST_PREFIX + "obj-k1");
        FileObject fo2 = insertFileObject(dataSource.getId(), TEST_PREFIX + "obj-k2");
        VirtualNode node1 = insertFileNode(TEST_PREFIX + "file-k1.bin", fo1.getId());
        VirtualNode node2 = insertFileNode(TEST_PREFIX + "file-k2.bin", fo2.getId());

        DedupTask task = insertRunningTask(scopeOnlySource.getId(), TEST_PREFIX + "task-cascade");
        DedupGroup group = insertExactGroup(task.getId(), TEST_PREFIX + "fp-cascade");
        DedupGroupItem item1 = insertItem(group.getId(), node1.getId(), Boolean.TRUE);
        DedupGroupItem item2 = insertItem(group.getId(), node2.getId(), Boolean.FALSE);

        // 1. 删除单个虚拟节点，仅级联移除其对应成员行，同组兄弟与冗余簇不受影响
        virtualNodeMapper.deleteById(node1.getId());
        assertThat(dedupGroupItemMapper.selectById(item1.getId())).isNull();
        assertThat(dedupGroupItemMapper.selectById(item2.getId())).isNotNull();
        assertThat(dedupGroupMapper.selectById(group.getId())).isNotNull();

        // 2. 删除仅被 scope_source_id 引用的存储源，任务保留且 scope_source_id 自动置空
        storageSourceMapper.deleteById(scopeOnlySource.getId());
        DedupTask afterScopeDelete = dedupTaskMapper.selectById(task.getId());
        assertThat(afterScopeDelete).isNotNull();
        assertThat(afterScopeDelete.getScopeSourceId()).isNull();

        // 3. 删除查重任务，级联移除下属冗余簇及全部剩余成员明细
        dedupTaskMapper.deleteById(task.getId());
        assertThat(dedupGroupMapper.selectById(group.getId())).isNull();
        assertThat(dedupGroupItemMapper.selectById(item2.getId())).isNull();
    }

    private StorageSource insertStorageSource(String name) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        StorageSource source = new StorageSource();
        source.setName(name);
        source.setSourceType(StorageType.LOCAL);
        source.setBasePath(TEST_BASE_PATH);
        source.setEncryptedConfig(PLACEHOLDER_CIPHER);
        source.setTotalBytes(1024L * 1024L);
        source.setUsedBytes(0L);
        source.setPriorityWeight(50);
        source.setHealthStatus(HealthStatus.ONLINE);
        source.setCreatedAt(now);
        source.setUpdatedAt(now);
        storageSourceMapper.insert(source);
        return source;
    }

    private FileObject insertFileObject(Long sourceId, String objectKey) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        FileObject fileObject = new FileObject();
        fileObject.setStorageSourceId(sourceId);
        fileObject.setObjectKey(objectKey);
        fileObject.setFileSize(TEST_FILE_SIZE);
        fileObject.setMimeType("application/octet-stream");
        fileObject.setRefCount(1);
        fileObject.setCreatedAt(now);
        fileObject.setUpdatedAt(now);
        fileObjectMapper.insert(fileObject);
        return fileObject;
    }

    private VirtualNode insertFileNode(String name, Long fileObjectId) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode node = new VirtualNode();
        node.setParentId(0L);
        node.setNodeType(VirtualNodeType.FILE);
        node.setName(name);
        node.setLogicalPath("/" + name);
        node.setFileObjectId(fileObjectId);
        node.setStatus(VirtualNodeStatus.ACTIVE);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
        return node;
    }

    private DedupTask insertRunningTask(Long scopeSourceId, String errorMessage) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        DedupTask task = new DedupTask();
        task.setScopeSourceId(scopeSourceId);
        task.setStatus(DedupTaskStatus.RUNNING);
        task.setScannedFiles(2);
        task.setL1Candidates(2);
        task.setL2Candidates(2);
        task.setDuplicateGroups(0);
        task.setReclaimableBytes(0L);
        task.setErrorMessage(errorMessage);
        task.setStartedAt(now);
        dedupTaskMapper.insert(task);
        return task;
    }

    private DedupGroup insertExactGroup(Long taskId, String fingerprint) {
        DedupGroup group = new DedupGroup();
        group.setTaskId(taskId);
        group.setMatchType(DedupMatchType.EXACT_SHA256);
        group.setFingerprint(fingerprint);
        group.setFileSize(TEST_FILE_SIZE);
        group.setFileCount(2);
        group.setReclaimableBytes(TEST_FILE_SIZE);
        dedupGroupMapper.insert(group);
        return group;
    }

    private DedupGroupItem insertItem(Long groupId, Long virtualNodeId, Boolean recommended) {
        DedupGroupItem item = new DedupGroupItem();
        item.setGroupId(groupId);
        item.setVirtualNodeId(virtualNodeId);
        item.setRecommended(recommended);
        item.setActionStatus(DedupItemActionStatus.PENDING);
        dedupGroupItemMapper.insert(item);
        return item;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update(
            "DELETE FROM dedup_task WHERE error_message LIKE ? "
                + "OR scope_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?) "
                + "OR id IN (SELECT task_id FROM dedup_group WHERE fingerprint LIKE ?)",
            TEST_PREFIX + "%",
            TEST_PREFIX + "%",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
        jdbcTemplate.update(
            "DELETE FROM file_object WHERE storage_source_id IN (SELECT id FROM storage_source WHERE name LIKE ?)",
            TEST_PREFIX + "%"
        );
        jdbcTemplate.update("DELETE FROM storage_source WHERE name LIKE ?", TEST_PREFIX + "%");
    }
}
