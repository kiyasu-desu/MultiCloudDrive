package com.multiclouddrive.vfs.mapper;

import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link VirtualNodeMapper} 锁行递归查询与路径更新方法 PostgreSQL 集成测试
 */
@SpringBootTest
@ActiveProfiles("test")
class VirtualNodeMapperMutationTest {

    /**
     * 测试专用目录前缀（不含 SQL 通配符）
     */
    private static final String TEST_PREFIX = "vfs-mut-mapper-";

    /**
     * 虚拟节点表 Mapper
     */
    @Autowired
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * PostgreSQL 清理与校验工具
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
     * 用例执行后清理测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUpTestData();
    }

    /**
     * 验证锁行递归查询在含 {@code %}/{@code _} 特殊字符目录名场景下精准锁定目标子树且不误含兄弟目录
     */
    @Test
    void shouldLockExactAncestorsAndSubtreeWithoutMatchingWildcardSiblings() {
        VirtualNode top = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "root", "/" + TEST_PREFIX + "root", VirtualNodeStatus.ACTIVE);
        VirtualNode special = insertNode(
            top.getId(), VirtualNodeType.DIR, "100%_a", top.getLogicalPath() + "/100%_a", VirtualNodeStatus.ACTIVE
        );
        VirtualNode specialChild = insertNode(
            special.getId(), VirtualNodeType.DIR, "child", special.getLogicalPath() + "/child", VirtualNodeStatus.ACTIVE
        );
        VirtualNode sibling = insertNode(
            top.getId(), VirtualNodeType.DIR, "100XYa", top.getLogicalPath() + "/100XYa", VirtualNodeStatus.ACTIVE
        );
        VirtualNode recycledChild = insertNode(
            special.getId(), VirtualNodeType.DIR, "deleted", special.getLogicalPath() + "/deleted", VirtualNodeStatus.RECYCLED
        );

        List<VirtualNode> lockedWithSubtree = virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(
            List.of(special.getId()), List.of(special.getId())
        );
        assertThat(lockedWithSubtree)
            .extracting(VirtualNode::getId)
            .isSorted()
            .containsExactlyInAnyOrder(top.getId(), special.getId(), specialChild.getId())
            .doesNotContain(sibling.getId(), recycledChild.getId());

        List<VirtualNode> lockedAncestorsOnlyNull = virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(
            List.of(special.getId()), null
        );
        assertThat(lockedAncestorsOnlyNull)
            .extracting(VirtualNode::getId)
            .isSorted()
            .containsExactlyInAnyOrder(top.getId(), special.getId());

        List<VirtualNode> lockedAncestorsOnlyEmpty = virtualNodeMapper.selectSubtreeAndAncestorsForUpdate(
            List.of(special.getId()), List.of()
        );
        assertThat(lockedAncestorsOnlyEmpty)
            .extracting(VirtualNode::getId)
            .containsExactlyInAnyOrder(top.getId(), special.getId());
    }

    /**
     * 验证活跃后代 ID 递归查询排除根节点自身与回收站后代
     */
    @Test
    void shouldSelectOnlyActiveDescendantIds() {
        VirtualNode root = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "tree", "/" + TEST_PREFIX + "tree", VirtualNodeStatus.ACTIVE);
        VirtualNode sub = insertNode(root.getId(), VirtualNodeType.DIR, "sub", root.getLogicalPath() + "/sub", VirtualNodeStatus.ACTIVE);
        VirtualNode leaf = insertNode(sub.getId(), VirtualNodeType.DIR, "leaf", sub.getLogicalPath() + "/leaf", VirtualNodeStatus.ACTIVE);
        VirtualNode recycled = insertNode(sub.getId(), VirtualNodeType.DIR, "old", sub.getLogicalPath() + "/old", VirtualNodeStatus.RECYCLED);

        List<Long> descendants = virtualNodeMapper.selectActiveDescendantIds(List.of(root.getId()));
        assertThat(descendants)
            .isSorted()
            .containsExactly(sub.getId(), leaf.getId())
            .doesNotContain(root.getId(), recycled.getId());
    }

    /**
     * 验证路径与位置更新仅作用于 {@code ACTIVE} 节点，不修改回收站节点
     */
    @Test
    void shouldUpdateLocationAndLogicalPathOnlyForActiveNodes() {
        VirtualNode active = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "act", "/" + TEST_PREFIX + "act", VirtualNodeStatus.ACTIVE);
        VirtualNode recycled = insertNode(0L, VirtualNodeType.DIR, TEST_PREFIX + "rec", "/" + TEST_PREFIX + "rec", VirtualNodeStatus.RECYCLED);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        int movedActive = virtualNodeMapper.updateLocationAndPath(
            active.getId(), 0L, TEST_PREFIX + "act2", "/" + TEST_PREFIX + "act2", now
        );
        int movedRecycled = virtualNodeMapper.updateLocationAndPath(
            recycled.getId(), 0L, TEST_PREFIX + "rec2", "/" + TEST_PREFIX + "rec2", now
        );
        assertThat(movedActive).isEqualTo(1);
        assertThat(movedRecycled).isZero();

        int pathActive = virtualNodeMapper.updateLogicalPath(active.getId(), "/" + TEST_PREFIX + "act3", now);
        int pathRecycled = virtualNodeMapper.updateLogicalPath(recycled.getId(), "/" + TEST_PREFIX + "rec3", now);
        assertThat(pathActive).isEqualTo(1);
        assertThat(pathRecycled).isZero();

        assertThat(virtualNodeMapper.selectById(active.getId()).getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "act3");
        assertThat(virtualNodeMapper.selectById(recycled.getId()).getLogicalPath()).isEqualTo("/" + TEST_PREFIX + "rec");
    }

    /**
     * 验证软删除标记仅作用于 {@code ACTIVE} 节点，顶层节点挂入回收站根目录且后代保留原父节点 ID
     */
    @Test
    void shouldMarkOnlyActiveNodesRecycledAndPreserveOriginalParent() {
        Instant oldDeletedAt = Instant.parse("2026-12-28T08:00:00Z");
        Instant deleteTime = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode parent = insertNode(
            0L, VirtualNodeType.DIR, TEST_PREFIX + "rec-parent", "/" + TEST_PREFIX + "rec-parent",
            VirtualNodeStatus.ACTIVE
        );
        VirtualNode topDir = insertNode(
            parent.getId(), VirtualNodeType.DIR, "docs", parent.getLogicalPath() + "/docs",
            VirtualNodeStatus.ACTIVE
        );
        VirtualNode subDir = insertNode(
            topDir.getId(), VirtualNodeType.DIR, "sub", topDir.getLogicalPath() + "/sub",
            VirtualNodeStatus.ACTIVE
        );
        VirtualNode alreadyRecycled = insertNode(
            0L, VirtualNodeType.DIR, "old-rec", parent.getLogicalPath() + "/old-rec",
            VirtualNodeStatus.RECYCLED, parent.getId(), oldDeletedAt
        );
        VirtualNode alreadyPurged = insertNode(
            0L, VirtualNodeType.DIR, "old-purged", parent.getLogicalPath() + "/old-purged",
            VirtualNodeStatus.PURGED, parent.getId(), oldDeletedAt
        );

        int topAffected = virtualNodeMapper.markRecycled(topDir.getId(), 0L, parent.getId(), deleteTime, deleteTime);
        assertThat(topAffected).isEqualTo(1);
        VirtualNode reloadedTop = virtualNodeMapper.selectById(topDir.getId());
        assertThat(reloadedTop.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(reloadedTop.getParentId()).isZero();
        assertThat(reloadedTop.getOriginalParentId()).isEqualTo(parent.getId());
        assertThat(reloadedTop.getDeletedAt()).isEqualTo(deleteTime);
        assertThat(reloadedTop.getUpdatedAt()).isEqualTo(deleteTime);
        assertThat(reloadedTop.getLogicalPath()).isEqualTo(parent.getLogicalPath() + "/docs");

        int subAffected = virtualNodeMapper.markRecycled(
            subDir.getId(), topDir.getId(), topDir.getId(), deleteTime, deleteTime
        );
        assertThat(subAffected).isEqualTo(1);
        VirtualNode reloadedSub = virtualNodeMapper.selectById(subDir.getId());
        assertThat(reloadedSub.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(reloadedSub.getParentId()).isEqualTo(topDir.getId());
        assertThat(reloadedSub.getOriginalParentId()).isEqualTo(topDir.getId());
        assertThat(reloadedSub.getDeletedAt()).isEqualTo(deleteTime);
        assertThat(reloadedSub.getUpdatedAt()).isEqualTo(deleteTime);
        assertThat(reloadedSub.getLogicalPath()).isEqualTo(topDir.getLogicalPath() + "/sub");

        assertThat(virtualNodeMapper.markRecycled(alreadyRecycled.getId(), 0L, 999L, deleteTime, deleteTime)).isZero();
        VirtualNode reloadedRecycled = virtualNodeMapper.selectById(alreadyRecycled.getId());
        assertThat(reloadedRecycled.getStatus()).isEqualTo(VirtualNodeStatus.RECYCLED);
        assertThat(reloadedRecycled.getOriginalParentId()).isEqualTo(parent.getId());
        assertThat(reloadedRecycled.getDeletedAt()).isEqualTo(oldDeletedAt);

        assertThat(virtualNodeMapper.markRecycled(alreadyPurged.getId(), 0L, 999L, deleteTime, deleteTime)).isZero();
        VirtualNode reloadedPurged = virtualNodeMapper.selectById(alreadyPurged.getId());
        assertThat(reloadedPurged.getStatus()).isEqualTo(VirtualNodeStatus.PURGED);
        assertThat(reloadedPurged.getOriginalParentId()).isEqualTo(parent.getId());
        assertThat(reloadedPurged.getDeletedAt()).isEqualTo(oldDeletedAt);
    }

    private VirtualNode insertNode(
        long parentId,
        VirtualNodeType nodeType,
        String name,
        String logicalPath,
        VirtualNodeStatus status
    ) {
        return insertNode(parentId, nodeType, name, logicalPath, status, null, null);
    }

    private VirtualNode insertNode(
        long parentId,
        VirtualNodeType nodeType,
        String name,
        String logicalPath,
        VirtualNodeStatus status,
        Long originalParentId,
        Instant deletedAt
    ) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode node = new VirtualNode();
        node.setParentId(parentId);
        node.setNodeType(nodeType);
        node.setName(name);
        node.setLogicalPath(logicalPath);
        node.setFileObjectId(null);
        node.setStatus(status);
        node.setOriginalParentId(originalParentId);
        node.setDeletedAt(deletedAt);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
        return node;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
    }
}
