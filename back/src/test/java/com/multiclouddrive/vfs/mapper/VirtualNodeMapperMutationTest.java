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

    private VirtualNode insertNode(
        long parentId,
        VirtualNodeType nodeType,
        String name,
        String logicalPath,
        VirtualNodeStatus status
    ) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        VirtualNode node = new VirtualNode();
        node.setParentId(parentId);
        node.setNodeType(nodeType);
        node.setName(name);
        node.setLogicalPath(logicalPath);
        node.setFileObjectId(null);
        node.setStatus(status);
        node.setCreatedAt(now);
        node.setUpdatedAt(now);
        virtualNodeMapper.insert(node);
        return node;
    }

    private void cleanUpTestData() {
        jdbcTemplate.update("DELETE FROM virtual_node WHERE logical_path LIKE ?", "/" + TEST_PREFIX + "%");
    }
}
