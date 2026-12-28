package com.multiclouddrive.vfs.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse;
import com.multiclouddrive.vfs.dto.VfsChildrenResponse.BreadcrumbItem;
import com.multiclouddrive.vfs.dto.VfsDirectoryItem;
import com.multiclouddrive.vfs.dto.VfsMkdirRequest;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.mapper.VirtualNodeMapper;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import com.multiclouddrive.vfs.support.VfsPathSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link VfsTreeServiceImpl} 单元测试
 */
@ExtendWith(MockitoExtension.class)
class VfsTreeServiceImplTest {

    /**
     * 测试基准时间戳
     */
    private static final Instant BASE_TIME = Instant.parse("2026-12-28T08:00:00Z");

    /**
     * 虚拟节点 Mapper 模拟对象
     */
    @Mock
    private VirtualNodeMapper virtualNodeMapper;

    /**
     * 被测目录树服务实现
     */
    @InjectMocks
    private VfsTreeServiceImpl vfsTreeService;

    /**
     * 验证父节点为空时默认查询根目录并返回根目录面包屑
     */
    @Test
    void shouldListRootChildrenWithDefaultRootBreadcrumb() {
        VfsNodeProjection dir = dirProjection(1L, 0L, "docs", "/docs", BASE_TIME);
        VfsNodeProjection file = fileProjection(2L, 0L, "a.txt", "/a.txt", 100L, BASE_TIME);
        when(virtualNodeMapper.selectActiveChildrenWithMeta(0L)).thenReturn(List.of(dir, file));

        VfsChildrenResponse response = vfsTreeService.listChildren(null, null, null, null, null);

        assertThat(response.parentId()).isEqualTo(0L);
        assertThat(response.currentPath()).isEqualTo("/");
        assertThat(response.breadcrumbs()).containsExactly(new BreadcrumbItem(0L, "根目录", "/"));
        assertThat(response.items()).extracting(VfsNodeResponse::name).containsExactly("docs", "a.txt");
    }

    /**
     * 验证嵌套目录面包屑构建、关键词与类型过滤及多字段排序
     */
    @Test
    void shouldBuildNestedBreadcrumbsAndApplyFiltersAndSorting() {
        VirtualNode docsDir = dirEntity(10L, 0L, "docs", "/docs", VirtualNodeStatus.ACTIVE);
        VirtualNode yearDir = dirEntity(20L, 10L, "2026", "/docs/2026", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestors(20L)).thenReturn(List.of(docsDir, yearDir));

        VfsNodeProjection dirA = dirProjection(21L, 20L, "alpha", "/docs/2026/alpha", BASE_TIME);
        VfsNodeProjection dirB = dirProjection(22L, 20L, "beta", "/docs/2026/beta", BASE_TIME.plusSeconds(60));
        VfsNodeProjection fileSmall = fileProjection(23L, 20L, "notes.md", "/docs/2026/notes.md", 50L, BASE_TIME.plusSeconds(30));
        VfsNodeProjection fileLarge = fileProjection(24L, 20L, "Report.pdf", "/docs/2026/Report.pdf", 5000L, BASE_TIME.plusSeconds(120));
        VfsNodeProjection fileNoTime = fileProjection(25L, 20L, "legacy.txt", "/docs/2026/legacy.txt", 200L, null);
        when(virtualNodeMapper.selectActiveChildrenWithMeta(20L))
            .thenReturn(Arrays.asList(dirA, dirB, fileSmall, fileLarge, fileNoTime));

        VfsChildrenResponse byNameDesc = vfsTreeService.listChildren(20L, null, null, "name", "desc");
        assertThat(byNameDesc.currentPath()).isEqualTo("/docs/2026");
        assertThat(byNameDesc.breadcrumbs()).containsExactly(
            new BreadcrumbItem(0L, "根目录", "/"),
            new BreadcrumbItem(10L, "docs", "/docs"),
            new BreadcrumbItem(20L, "2026", "/docs/2026")
        );
        assertThat(byNameDesc.items()).extracting(VfsNodeResponse::name)
            .containsExactly("beta", "alpha", "Report.pdf", "notes.md", "legacy.txt");

        VfsChildrenResponse bySizeDesc = vfsTreeService.listChildren(20L, null, null, "size", "desc");
        assertThat(bySizeDesc.items()).extracting(VfsNodeResponse::name)
            .containsExactly("alpha", "beta", "Report.pdf", "legacy.txt", "notes.md");

        VfsChildrenResponse byUpdatedDesc = vfsTreeService.listChildren(20L, null, null, "updatedAt", "desc");
        assertThat(byUpdatedDesc.items()).extracting(VfsNodeResponse::name)
            .containsExactly("beta", "alpha", "Report.pdf", "notes.md", "legacy.txt");

        VfsChildrenResponse filtered = vfsTreeService.listChildren(20L, "  REP  ", VirtualNodeType.FILE, "name", "asc");
        assertThat(filtered.items()).extracting(VfsNodeResponse::name).containsExactly("Report.pdf");
    }

    /**
     * 验证大小写同序节点稳定排序以及含 SQL 通配符关键词的字面量包含匹配
     */
    @Test
    void shouldSortCaseInsensitiveTiesStablyAndMatchKeywordLiterally() {
        VfsNodeProjection upper = fileProjection(1L, 0L, "Alpha", "/Alpha", 10L, BASE_TIME);
        VfsNodeProjection lower = fileProjection(2L, 0L, "alpha", "/alpha", 10L, BASE_TIME);
        VfsNodeProjection percentLiteral = fileProjection(3L, 0L, "100%_backup", "/100%_backup", 10L, BASE_TIME);
        VfsNodeProjection wildcardLookalike = fileProjection(4L, 0L, "1000Xbackup", "/1000Xbackup", 10L, BASE_TIME);
        when(virtualNodeMapper.selectActiveChildrenWithMeta(0L))
            .thenReturn(Arrays.asList(lower, upper, wildcardLookalike, percentLiteral));

        VfsChildrenResponse asc = vfsTreeService.listChildren(0L, "alpha", null, "name", "asc");
        assertThat(asc.items()).extracting(VfsNodeResponse::name).containsExactly("Alpha", "alpha");

        VfsChildrenResponse desc = vfsTreeService.listChildren(0L, "alpha", null, "name", "desc");
        assertThat(desc.items()).extracting(VfsNodeResponse::name).containsExactly("alpha", "Alpha");

        VfsChildrenResponse literalMatch = vfsTreeService.listChildren(0L, "100%_", null, "name", "asc");
        assertThat(literalMatch.items()).extracting(VfsNodeResponse::name).containsExactly("100%_backup");
    }

    /**
     * 验证非法查询参数、无效父节点及断裂祖先链均被准确拦截
     */
    @Test
    void shouldRejectInvalidListChildrenArgumentsAndParentStates() {
        assertThatThrownBy(() -> vfsTreeService.listChildren(-1L, null, null, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> vfsTreeService.listChildren(0L, null, null, "unknown", "asc"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> vfsTreeService.listChildren(0L, null, null, "name", "up"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        when(virtualNodeMapper.selectActiveAncestors(99L)).thenReturn(List.of());
        assertThatThrownBy(() -> vfsTreeService.listChildren(99L, null, null, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode recycled = dirEntity(100L, 0L, "old", "/old", VirtualNodeStatus.RECYCLED);
        when(virtualNodeMapper.selectActiveAncestors(100L)).thenReturn(List.of(recycled));
        assertThatThrownBy(() -> vfsTreeService.listChildren(100L, null, null, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode fileNode = new VirtualNode();
        fileNode.setId(101L);
        fileNode.setParentId(0L);
        fileNode.setNodeType(VirtualNodeType.FILE);
        fileNode.setName("file.txt");
        fileNode.setLogicalPath("/file.txt");
        fileNode.setStatus(VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestors(101L)).thenReturn(List.of(fileNode));
        assertThatThrownBy(() -> vfsTreeService.listChildren(101L, null, null, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        VirtualNode orphanChild = dirEntity(102L, 50L, "sub", "/parent/sub", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestors(102L)).thenReturn(List.of(orphanChild));
        assertThatThrownBy(() -> vfsTreeService.listChildren(102L, null, null, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode childUnderFile = dirEntity(103L, 101L, "sub", "/file.txt/sub", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestors(103L)).thenReturn(List.of(fileNode, childUnderFile));
        assertThatThrownBy(() -> vfsTreeService.listChildren(103L, null, null, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);
    }

    /**
     * 验证轻量目录树列表映射与空列表兜底
     */
    @Test
    void shouldListAllActiveDirectoriesAndHandleEmptyResult() {
        when(virtualNodeMapper.selectAllActiveDirectories()).thenReturn(List.of());
        assertThat(vfsTreeService.listDirectories()).isEmpty();

        VirtualNode dir = dirEntity(5L, 0L, "archive", "/archive", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectAllActiveDirectories()).thenReturn(List.of(dir));
        assertThat(vfsTreeService.listDirectories())
            .containsExactly(new VfsDirectoryItem(5L, 0L, "archive", "/archive"));
    }

    /**
     * 验证单节点详情查询正常返回及非法/缺失节点异常处理
     */
    @Test
    void shouldGetNodeDetailAndValidateExistence() {
        assertThatThrownBy(() -> vfsTreeService.getNodeDetail(0L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        when(virtualNodeMapper.selectActiveNodeWithMetaById(77L)).thenReturn(null);
        assertThatThrownBy(() -> vfsTreeService.getNodeDetail(77L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VfsNodeProjection projection = fileProjection(7L, 0L, "spec.pdf", "/spec.pdf", 2048L, BASE_TIME);
        when(virtualNodeMapper.selectActiveNodeWithMetaById(7L)).thenReturn(projection);
        VfsNodeResponse detail = vfsTreeService.getNodeDetail(7L);
        assertThat(detail.id()).isEqualTo(7L);
        assertThat(detail.name()).isEqualTo("spec.pdf");
        assertThat(detail.fileSize()).isEqualTo(2048L);

        VirtualNode docsDir = dirEntity(10L, 0L, "docs", "/docs", VirtualNodeStatus.ACTIVE);
        VfsNodeProjection nestedFile = fileProjection(8L, 10L, "nested.pdf", "/docs/nested.pdf", 1024L, BASE_TIME);
        when(virtualNodeMapper.selectActiveNodeWithMetaById(8L)).thenReturn(nestedFile);
        when(virtualNodeMapper.selectActiveAncestors(10L)).thenReturn(List.of(docsDir));
        assertThat(vfsTreeService.getNodeDetail(8L).id()).isEqualTo(8L);

        VfsNodeProjection orphanFile = fileProjection(9L, 20L, "orphan.pdf", "/gone/sub/orphan.pdf", 512L, BASE_TIME);
        VirtualNode orphanParent = dirEntity(20L, 19L, "sub", "/gone/sub", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveNodeWithMetaById(9L)).thenReturn(orphanFile);
        when(virtualNodeMapper.selectActiveAncestors(20L)).thenReturn(List.of(orphanParent));
        assertThatThrownBy(() -> vfsTreeService.getNodeDetail(9L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);
    }

    /**
     * 验证根目录与嵌套目录创建成功，且嵌套目录创建时按主键升序加锁复核非单调 ID 祖先链
     */
    @Test
    void shouldCreateRootAndNestedDirectoriesWithParentShareLock() {
        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "docs")).thenReturn(null);
        doAnswer(invocation -> {
            VirtualNode inserted = invocation.getArgument(0);
            inserted.setId(10L);
            return 1;
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));

        VfsNodeResponse rootCreated = vfsTreeService.createDirectory(new VfsMkdirRequest(null, "  docs  "));
        assertThat(rootCreated.id()).isEqualTo(10L);
        assertThat(rootCreated.parentId()).isEqualTo(0L);
        assertThat(rootCreated.nodeType()).isEqualTo(VirtualNodeType.DIR);
        assertThat(rootCreated.name()).isEqualTo("docs");
        assertThat(rootCreated.logicalPath()).isEqualTo("/docs");
        assertThat(rootCreated.fileSize()).isNull();

        VirtualNode grandParent = dirEntity(10L, 0L, "docs", "/docs", VirtualNodeStatus.ACTIVE);
        VirtualNode parent = dirEntity(5L, 10L, "2026", "/docs/2026", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestorsForShare(5L)).thenReturn(List.of(parent, grandParent));
        when(virtualNodeMapper.selectActiveByParentIdAndName(5L, "q1")).thenReturn(null);
        doAnswer(invocation -> {
            VirtualNode inserted = invocation.getArgument(0);
            inserted.setId(11L);
            return 1;
        }).when(virtualNodeMapper).insert(any(VirtualNode.class));

        VfsNodeResponse nestedCreated = vfsTreeService.createDirectory(new VfsMkdirRequest(5L, "q1"));
        verify(virtualNodeMapper).selectActiveAncestorsForShare(5L);
        assertThat(nestedCreated.id()).isEqualTo(11L);
        assertThat(nestedCreated.parentId()).isEqualTo(5L);
        assertThat(nestedCreated.logicalPath()).isEqualTo("/docs/2026/q1");
    }

    /**
     * 验证新建目录的空请求、父节点与祖先链异常、超长路径、预检重名与并发唯一索引冲突语义
     */
    @Test
    void shouldHandleCreateDirectoryValidationAndConflictErrors() {
        assertThatThrownBy(() -> vfsTreeService.createDirectory(null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        when(virtualNodeMapper.selectActiveAncestorsForShare(88L)).thenReturn(List.of());
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(88L, "sub")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode fileParent = new VirtualNode();
        fileParent.setId(89L);
        fileParent.setParentId(0L);
        fileParent.setNodeType(VirtualNodeType.FILE);
        fileParent.setName("a.txt");
        fileParent.setLogicalPath("/a.txt");
        fileParent.setStatus(VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestorsForShare(89L)).thenReturn(List.of(fileParent));
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(89L, "sub")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        VirtualNode deepParent = dirEntity(
            90L, 0L, "deep", "/" + "p".repeat(VfsPathSupport.MAX_LOGICAL_PATH_LENGTH - 5), VirtualNodeStatus.ACTIVE
        );
        when(virtualNodeMapper.selectActiveAncestorsForShare(90L)).thenReturn(List.of(deepParent));
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(90L, "abcdef")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        VirtualNode orphanParent = dirEntity(91L, 900L, "orphan", "/missing/orphan", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestorsForShare(91L)).thenReturn(List.of(orphanParent));
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(91L, "sub")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode recycledAncestor = dirEntity(920L, 0L, "old", "/old", VirtualNodeStatus.RECYCLED);
        VirtualNode parentUnderRecycled = dirEntity(92L, 920L, "sub", "/old/sub", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestorsForShare(92L))
            .thenReturn(List.of(parentUnderRecycled, recycledAncestor));
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(92L, "leaf")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode parentUnderFile = dirEntity(93L, 89L, "sub", "/a.txt/sub", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveAncestorsForShare(93L)).thenReturn(List.of(fileParent, parentUnderFile));
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(93L, "leaf")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);

        VirtualNode existing = dirEntity(12L, 0L, "dup", "/dup", VirtualNodeStatus.ACTIVE);
        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "dup")).thenReturn(existing);
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(0L, "dup")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);
        verify(virtualNodeMapper, never()).insert(any(VirtualNode.class));

        when(virtualNodeMapper.selectActiveByParentIdAndName(0L, "race")).thenReturn(null);
        when(virtualNodeMapper.insert(any(VirtualNode.class)))
            .thenThrow(new DuplicateKeyException("uk_vnode_active_parent_name"));
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(0L, "race")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        DataIntegrityViolationException unique23505 = new DataIntegrityViolationException(
            "unique violation", new SQLException("duplicate key", "23505")
        );
        when(virtualNodeMapper.insert(any(VirtualNode.class))).thenThrow(unique23505);
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(0L, "race")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.CONFLICT);

        DataIntegrityViolationException otherConstraint = new DataIntegrityViolationException(
            "check violation", new SQLException("check failed", "23514")
        );
        when(virtualNodeMapper.insert(any(VirtualNode.class))).thenThrow(otherConstraint);
        assertThatThrownBy(() -> vfsTreeService.createDirectory(new VfsMkdirRequest(0L, "race")))
            .isSameAs(otherConstraint);
    }

    private VirtualNode dirEntity(Long id, Long parentId, String name, String path, VirtualNodeStatus status) {
        VirtualNode node = new VirtualNode();
        node.setId(id);
        node.setParentId(parentId);
        node.setNodeType(VirtualNodeType.DIR);
        node.setName(name);
        node.setLogicalPath(path);
        node.setStatus(status);
        node.setCreatedAt(BASE_TIME);
        node.setUpdatedAt(BASE_TIME);
        return node;
    }

    private VfsNodeProjection dirProjection(Long id, Long parentId, String name, String path, Instant updatedAt) {
        VfsNodeProjection projection = new VfsNodeProjection();
        projection.setId(id);
        projection.setParentId(parentId);
        projection.setNodeType(VirtualNodeType.DIR);
        projection.setName(name);
        projection.setLogicalPath(path);
        projection.setStatus(VirtualNodeStatus.ACTIVE);
        projection.setCreatedAt(BASE_TIME);
        projection.setUpdatedAt(updatedAt);
        return projection;
    }

    private VfsNodeProjection fileProjection(
        Long id,
        Long parentId,
        String name,
        String path,
        long size,
        Instant updatedAt
    ) {
        VfsNodeProjection projection = new VfsNodeProjection();
        projection.setId(id);
        projection.setParentId(parentId);
        projection.setNodeType(VirtualNodeType.FILE);
        projection.setName(name);
        projection.setLogicalPath(path);
        projection.setFileObjectId(id + 100L);
        projection.setStatus(VirtualNodeStatus.ACTIVE);
        projection.setFileSize(size);
        projection.setMimeType("application/octet-stream");
        projection.setCreatedAt(BASE_TIME);
        projection.setUpdatedAt(updatedAt);
        return projection;
    }
}
