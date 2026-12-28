package com.multiclouddrive.vfs.support;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.vfs.dto.VfsDirectoryItem;
import com.multiclouddrive.vfs.dto.VfsNodeResponse;
import com.multiclouddrive.vfs.entity.VirtualNode;
import com.multiclouddrive.vfs.model.VfsNodeProjection;
import com.multiclouddrive.vfs.model.VirtualNodeStatus;
import com.multiclouddrive.vfs.model.VirtualNodeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link VfsPathSupport} 与 VFS 响应 DTO 映射单元测试
 */
class VfsPathSupportTest {

    /**
     * 测试用时间戳常量
     */
    private static final Instant SAMPLE_TIME = Instant.parse("2026-12-28T08:00:00Z");

    /**
     * 测试用文件大小常量（字节）
     */
    private static final long SAMPLE_FILE_SIZE = 4096L;

    /**
     * 验证合法节点名称保留内部特殊字符并裁剪首尾普通空白
     */
    @Test
    void shouldNormalizeValidNodeNames() {
        String maxLenName = "a".repeat(VfsPathSupport.MAX_NODE_NAME_LENGTH);

        assertThat(VfsPathSupport.normalizeAndValidateName("  毕业设计 报告.pdf  ")).isEqualTo("毕业设计 报告.pdf");
        assertThat(VfsPathSupport.normalizeAndValidateName("\u3000目录\u3000")).isEqualTo("目录");
        assertThat(VfsPathSupport.normalizeAndValidateName(".gitignore")).isEqualTo(".gitignore");
        assertThat(VfsPathSupport.normalizeAndValidateName("100%_backup")).isEqualTo("100%_backup");
        assertThat(VfsPathSupport.normalizeAndValidateName(maxLenName)).isEqualTo(maxLenName);
    }

    /**
     * 验证非法节点名称均被拒绝并抛出 {@link ErrorCode#BAD_REQUEST}
     *
     * @param invalidName 非法节点名称输入
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
        "   ",
        "\u3000\u3000",
        ".",
        "..",
        "  ..  ",
        "a/b",
        "a\\b",
        "bad\0name",
        "bad\nname",
        "bad\tname",
        "\tleading-tab",
        "trailing-newline\n",
        "\0leading-nul",
        "del\u007fchar"
    })
    void shouldRejectInvalidNodeNames(String invalidName) {
        assertThatThrownBy(() -> VfsPathSupport.normalizeAndValidateName(invalidName))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证超过 255 字符上限的节点名称被拒绝
     */
    @Test
    void shouldRejectOverlongNodeName() {
        String overlongName = "a".repeat(VfsPathSupport.MAX_NODE_NAME_LENGTH + 1);

        assertThatThrownBy(() -> VfsPathSupport.normalizeAndValidateName(overlongName))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证逻辑路径拼接覆盖根目录、多级目录、尾斜杠规范化与 2048 字符精确边界
     */
    @Test
    void shouldJoinLogicalPathAndEnforceLengthBoundary() {
        assertThat(VfsPathSupport.joinLogicalPath("/", "docs")).isEqualTo("/docs");
        assertThat(VfsPathSupport.joinLogicalPath("/docs", "2026")).isEqualTo("/docs/2026");
        assertThat(VfsPathSupport.joinLogicalPath("/docs/", " 论文.pdf ")).isEqualTo("/docs/论文.pdf");

        int exactParentBodyLen = VfsPathSupport.MAX_LOGICAL_PATH_LENGTH - 2 - 10;
        String parentPath = "/" + "p".repeat(exactParentBodyLen);
        String exactChild = "c".repeat(10);
        String exactPath = VfsPathSupport.joinLogicalPath(parentPath, exactChild);
        assertThat(exactPath).hasSize(VfsPathSupport.MAX_LOGICAL_PATH_LENGTH);

        String overlongChild = "c".repeat(11);
        assertThatThrownBy(() -> VfsPathSupport.joinLogicalPath(parentPath, overlongChild))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证非法父目录逻辑路径被拒绝
     *
     * @param invalidParentPath 非法父路径输入
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "docs/2026", "//", "///", "/a//b", "/a\\b", "/a\nb", "/a\0b"})
    void shouldRejectInvalidParentPath(String invalidParentPath) {
        assertThatThrownBy(() -> VfsPathSupport.joinLogicalPath(invalidParentPath, "child"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证父目录 ID 与节点 ID 边界校验
     */
    @Test
    void shouldValidateParentIdAndNodeId() {
        VfsPathSupport.validateParentId(0L);
        VfsPathSupport.validateParentId(1L);
        VfsPathSupport.validateNodeId(1L);

        assertThatThrownBy(() -> VfsPathSupport.validateParentId(null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> VfsPathSupport.validateParentId(-1L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> VfsPathSupport.validateNodeId(null))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> VfsPathSupport.validateNodeId(0L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> VfsPathSupport.validateNodeId(-5L))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证 {@link VfsNodeResponse} 与 {@link VfsDirectoryItem} 工厂映射准确性
     */
    @Test
    void shouldMapProjectionAndDirectoryEntityToResponses() {
        VfsNodeProjection projection = new VfsNodeProjection();
        projection.setId(10L);
        projection.setParentId(2L);
        projection.setNodeType(VirtualNodeType.FILE);
        projection.setName("report.pdf");
        projection.setLogicalPath("/docs/report.pdf");
        projection.setFileObjectId(100L);
        projection.setStatus(VirtualNodeStatus.ACTIVE);
        projection.setFileSize(SAMPLE_FILE_SIZE);
        projection.setMimeType("application/pdf");
        projection.setStorageSourceId(3L);
        projection.setStorageSourceName("MinIO测试桶");
        projection.setStorageSourceType(StorageType.S3);
        projection.setStorageHealthStatus(HealthStatus.ONLINE);
        projection.setCreatedAt(SAMPLE_TIME);
        projection.setUpdatedAt(SAMPLE_TIME);

        VfsNodeResponse fileResponse = VfsNodeResponse.from(projection);
        assertThat(fileResponse.id()).isEqualTo(10L);
        assertThat(fileResponse.parentId()).isEqualTo(2L);
        assertThat(fileResponse.nodeType()).isEqualTo(VirtualNodeType.FILE);
        assertThat(fileResponse.name()).isEqualTo("report.pdf");
        assertThat(fileResponse.logicalPath()).isEqualTo("/docs/report.pdf");
        assertThat(fileResponse.fileSize()).isEqualTo(SAMPLE_FILE_SIZE);
        assertThat(fileResponse.mimeType()).isEqualTo("application/pdf");
        assertThat(fileResponse.storageSourceId()).isEqualTo(3L);
        assertThat(fileResponse.storageSourceName()).isEqualTo("MinIO测试桶");
        assertThat(fileResponse.storageSourceType()).isEqualTo(StorageType.S3);
        assertThat(fileResponse.storageHealthStatus()).isEqualTo(HealthStatus.ONLINE);
        assertThat(fileResponse.createdAt()).isEqualTo(SAMPLE_TIME);
        assertThat(fileResponse.updatedAt()).isEqualTo(SAMPLE_TIME);

        VirtualNode directory = new VirtualNode();
        directory.setId(2L);
        directory.setParentId(0L);
        directory.setNodeType(VirtualNodeType.DIR);
        directory.setName("docs");
        directory.setLogicalPath("/docs");
        directory.setStatus(VirtualNodeStatus.ACTIVE);
        directory.setCreatedAt(SAMPLE_TIME);
        directory.setUpdatedAt(SAMPLE_TIME);

        VfsNodeResponse dirResponse = VfsNodeResponse.fromDirectory(directory);
        assertThat(dirResponse.id()).isEqualTo(2L);
        assertThat(dirResponse.parentId()).isEqualTo(0L);
        assertThat(dirResponse.nodeType()).isEqualTo(VirtualNodeType.DIR);
        assertThat(dirResponse.name()).isEqualTo("docs");
        assertThat(dirResponse.logicalPath()).isEqualTo("/docs");
        assertThat(dirResponse.fileSize()).isNull();
        assertThat(dirResponse.mimeType()).isNull();
        assertThat(dirResponse.storageSourceId()).isNull();
        assertThat(dirResponse.storageSourceName()).isNull();
        assertThat(dirResponse.storageSourceType()).isNull();
        assertThat(dirResponse.storageHealthStatus()).isNull();

        VfsDirectoryItem dirItem = VfsDirectoryItem.from(directory);
        assertThat(dirItem).isEqualTo(new VfsDirectoryItem(2L, 0L, "docs", "/docs"));

        assertThatThrownBy(() -> VfsNodeResponse.from(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> VfsNodeResponse.fromDirectory(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> VfsDirectoryItem.from(null)).isInstanceOf(NullPointerException.class);
    }
}
