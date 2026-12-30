package com.multiclouddrive.dashboard.service.impl;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.common.exception.BusinessException;
import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse;
import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse.CategoryStat;
import com.multiclouddrive.dashboard.dto.DashboardTypeDistributionResponse.ExtensionStat;
import com.multiclouddrive.dashboard.mapper.DashboardTypeDistributionMapper;
import com.multiclouddrive.dashboard.mapper.DashboardTypeDistributionMapper.MimeExtensionAggregateRow;
import com.multiclouddrive.dashboard.model.FileCategory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link DashboardTypeDistributionServiceImpl} 纯单元测试 */
@ExtendWith(MockitoExtension.class)
class DashboardTypeDistributionServiceImplTest {

    /** 模拟文件类型分布聚合 Mapper */
    @Mock
    private DashboardTypeDistributionMapper dashboardTypeDistributionMapper;

    /** 待测文件类型分布服务 */
    @InjectMocks
    private DashboardTypeDistributionServiceImpl service;

    /** 验证空文件库返回零总量、7 个零值分类且不查询存储源名称 */
    @Test
    void shouldReturnSevenZeroCategoriesWhenFileRepositoryIsEmpty() {
        when(dashboardTypeDistributionMapper.selectActiveFileAggregates(null)).thenReturn(List.of());
        DashboardTypeDistributionResponse resp = service.getTypeDistribution(null);
        assertThat(resp.storageSourceId()).isNull();
        assertThat(resp.storageSourceName()).isNull();
        assertThat(resp.totalFiles()).isZero();
        assertThat(resp.totalBytes()).isZero();
        assertThat(resp.categories()).hasSize(FileCategory.values().length);
        for (int i = 0; i < FileCategory.values().length; i++) {
            CategoryStat stat = resp.categories().get(i);
            assertThat(stat.category()).isEqualTo(FileCategory.values()[i]);
            assertThat(stat.label()).isEqualTo(FileCategory.values()[i].getLabel());
            assertThat(stat.fileCount()).isZero();
            assertThat(stat.totalBytes()).isZero();
            assertThat(stat.countPercent()).isZero();
            assertThat(stat.sizePercent()).isZero();
        }
        assertThat(resp.topExtensions()).isEmpty();
        verify(dashboardTypeDistributionMapper, never()).selectSourceNameById(any());
    }

    /** 验证全 0 字节文件防除零、双占比计算与单存储源筛选回显 */
    @Test
    void shouldHandleZeroByteFilesAndSingleSourceFilter() {
        when(dashboardTypeDistributionMapper.selectSourceNameById(5L)).thenReturn("主仓");
        when(dashboardTypeDistributionMapper.selectActiveFileAggregates(5L)).thenReturn(List.of(
            row("text/plain", "txt", 2L, 0L),
            row("image/png", "png", 1L, 0L)
        ));
        DashboardTypeDistributionResponse resp = service.getTypeDistribution(5L);
        assertThat(resp.storageSourceId()).isEqualTo(5L);
        assertThat(resp.storageSourceName()).isEqualTo("主仓");
        assertThat(resp.totalFiles()).isEqualTo(3L);
        assertThat(resp.totalBytes()).isZero();
        assertThat(resp.categories().get(0)).isEqualTo(
            new CategoryStat(FileCategory.DOCUMENT, "文档", 2L, 0L, 66.7D, 0.0D)
        );
        assertThat(resp.categories().get(1)).isEqualTo(
            new CategoryStat(FileCategory.IMAGE, "图片", 1L, 0L, 33.3D, 0.0D)
        );
        assertThat(resp.categories().get(6).fileCount()).isZero();
        assertThat(resp.topExtensions()).containsExactly(
            new ExtensionStat("txt", 2L, 0L, 66.7D, 0.0D),
            new ExtensionStat("png", 1L, 0L, 33.3D, 0.0D)
        );
    }

    /** 验证 7 大分类聚合排序（固定枚举顺序）、跨 MIME 扩展名合并与 Top 8 截断 */
    @Test
    void shouldAggregateSevenCategoriesAndTopEightExtensions() {
        when(dashboardTypeDistributionMapper.selectActiveFileAggregates(null)).thenReturn(List.of(
            row("application/pdf", "pdf", 2L, 3000L),
            row("application/octet-stream", ".PDF", 1L, 1000L),
            row("image/png", "png", 4L, 2000L),
            row("video/mp4", "mp4", 1L, 5000L),
            row("audio/mpeg", "mp3", 3L, 1500L),
            row("application/octet-stream", "zip", 2L, 700L),
            row("application/octet-stream", "java", 5L, 1000L),
            row("text/x-python", "py", 1L, 300L),
            row("application/octet-stream", "", 2L, 100L),
            row("application/x-weird", "weird", 1L, 50L)
        ));
        DashboardTypeDistributionResponse resp = service.getTypeDistribution(null);
        assertThat(resp.totalFiles()).isEqualTo(22L);
        assertThat(resp.totalBytes()).isEqualTo(14_650L);
        assertThat(resp.categories()).containsExactly(
            new CategoryStat(FileCategory.DOCUMENT, "文档", 3L, 4000L, 13.6D, 27.3D),
            new CategoryStat(FileCategory.IMAGE, "图片", 4L, 2000L, 18.2D, 13.7D),
            new CategoryStat(FileCategory.VIDEO, "视频", 1L, 5000L, 4.5D, 34.1D),
            new CategoryStat(FileCategory.AUDIO, "音频", 3L, 1500L, 13.6D, 10.2D),
            new CategoryStat(FileCategory.ARCHIVE, "压缩包", 2L, 700L, 9.1D, 4.8D),
            new CategoryStat(FileCategory.CODE, "代码", 6L, 1300L, 27.3D, 8.9D),
            new CategoryStat(FileCategory.OTHER, "其他", 3L, 150L, 13.6D, 1.0D)
        );
        assertThat(resp.topExtensions()).containsExactly(
            new ExtensionStat("mp4", 1L, 5000L, 4.5D, 34.1D),
            new ExtensionStat("pdf", 3L, 4000L, 13.6D, 27.3D),
            new ExtensionStat("png", 4L, 2000L, 18.2D, 13.7D),
            new ExtensionStat("mp3", 3L, 1500L, 13.6D, 10.2D),
            new ExtensionStat("java", 5L, 1000L, 22.7D, 6.8D),
            new ExtensionStat("zip", 2L, 700L, 9.1D, 4.8D),
            new ExtensionStat("py", 1L, 300L, 4.5D, 2.0D),
            new ExtensionStat("", 2L, 100L, 9.1D, 0.7D)
        );
    }

    /** 验证非法存储源 ID 返回 400、不存在的存储源返回 404 且不执行文件聚合查询 */
    @Test
    void shouldRejectInvalidAndMissingStorageSourceId() {
        assertError(0L, ErrorCode.BAD_REQUEST);
        assertError(-1L, ErrorCode.BAD_REQUEST);
        when(dashboardTypeDistributionMapper.selectSourceNameById(99L)).thenReturn(null);
        assertError(99L, ErrorCode.NOT_FOUND);
        verify(dashboardTypeDistributionMapper, never()).selectActiveFileAggregates(any());
    }

    private void assertError(Long storageSourceId, ErrorCode errorCode) {
        assertThatThrownBy(() -> service.getTypeDistribution(storageSourceId))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(errorCode);
    }

    private MimeExtensionAggregateRow row(String mimeType, String extension, Long fileCount, Long totalBytes) {
        return new MimeExtensionAggregateRow(mimeType, extension, fileCount, totalBytes);
    }

}
