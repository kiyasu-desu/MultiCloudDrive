package com.multiclouddrive.storage;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.support.BoundedChannelInputStream;
import com.multiclouddrive.storage.support.StoragePathUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link StoragePathUtils} 与 {@link BoundedChannelInputStream} 单元测试
 */
class StoragePathUtilsTest {

    /**
     * 用于 Range 边界校验的测试文件总字节数
     */
    private static final long TEST_FILE_SIZE = 100L;

    /**
     * Range 测试起始偏移
     */
    private static final long RANGE_START = 10L;

    /**
     * Range 测试结束偏移（闭区间）
     */
    private static final long RANGE_END = 19L;

    /**
     * Range 测试预期字节长度
     */
    private static final long EXPECTED_RANGE_LENGTH = 10L;

    /**
     * 验证合法相对对象键的规范化行为（含中文、空格、#、反斜杠与单个前导斜杠）
     */
    @Test
    void shouldNormalizeValidRelativeKeys() {
        assertThat(StoragePathUtils.normalizeRelativeKey("docs/毕业设计 报告#1.pdf"))
                .isEqualTo("docs/毕业设计 报告#1.pdf");
        assertThat(StoragePathUtils.normalizeRelativeKey("/folder/sub/file.txt"))
                .isEqualTo("folder/sub/file.txt");
        assertThat(StoragePathUtils.normalizeRelativeKey("folder\\sub\\file.txt"))
                .isEqualTo("folder/sub/file.txt");
    }

    /**
     * 验证非法相对对象键均被拒绝并抛出 BAD_REQUEST 异常
     *
     * @param invalidKey 非法相对对象键输入
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ",
            "../secret.txt",
            "a/../../b",
            "./file.txt",
            "a/./b.txt",
            "a//b.txt",
            "folder/",
            "C:\\Windows\\win.ini",
            "d:/data/file.txt",
            "\\\\server\\share\\file.txt",
            "//server/share/file.txt",
            "bad\0name.txt",
            "bad\nname.txt"
    })
    void shouldRejectInvalidRelativeKeys(String invalidKey) {
        assertThatThrownBy(() -> StoragePathUtils.normalizeRelativeKey(invalidKey))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证基准前缀规范化支持空值、根斜杠及多级目录去首尾斜杠
     */
    @Test
    void shouldNormalizeValidPrefixes() {
        assertThat(StoragePathUtils.normalizePrefix(null)).isEmpty();
        assertThat(StoragePathUtils.normalizePrefix("")).isEmpty();
        assertThat(StoragePathUtils.normalizePrefix("   ")).isEmpty();
        assertThat(StoragePathUtils.normalizePrefix("/")).isEmpty();
        assertThat(StoragePathUtils.normalizePrefix("/bucket/prefix/")).isEqualTo("bucket/prefix");
        assertThat(StoragePathUtils.normalizePrefix("bucket\\prefix\\")).isEqualTo("bucket/prefix");
    }

    /**
     * 验证非法基准前缀（穿越、盘符、UNC、空段、控制字符）均被拒绝
     *
     * @param invalidPrefix 非法基准前缀
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "../escape",
            "a/../../b",
            "a/./b",
            "a//b",
            "C:\\data",
            "//server/share",
            "bad\0prefix"
    })
    void shouldRejectInvalidPrefixes(String invalidPrefix) {
        assertThatThrownBy(() -> StoragePathUtils.normalizePrefix(invalidPrefix))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证对象键拼接与基准前缀剥离逻辑
     */
    @Test
    void shouldJoinAndStripObjectKeyPrefixes() {
        assertThat(StoragePathUtils.joinObjectKey("", "a/b.txt")).isEqualTo("a/b.txt");
        assertThat(StoragePathUtils.joinObjectKey("/base/dir/", "/a/b.txt")).isEqualTo("base/dir/a/b.txt");

        assertThat(StoragePathUtils.stripBasePrefix("", "a/b.txt")).isEqualTo("a/b.txt");
        assertThat(StoragePathUtils.stripBasePrefix("base/dir", "base/dir/a/b.txt")).isEqualTo("a/b.txt");

        assertThatThrownBy(() -> StoragePathUtils.stripBasePrefix("base/dir", "other/dir/a/b.txt"))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证 Range 区间合法性校验与越过文件尾时的截断计算
     */
    @Test
    void shouldValidateAndBoundRangeCorrectly() {
        StoragePathUtils.validateRange(RANGE_START, RANGE_END);
        assertThat(StoragePathUtils.calculateBoundedRangeLength(RANGE_START, RANGE_END, TEST_FILE_SIZE))
                .isEqualTo(EXPECTED_RANGE_LENGTH);
        assertThat(StoragePathUtils.calculateBoundedRangeLength(90L, 500L, TEST_FILE_SIZE))
                .isEqualTo(10L);

        assertThatThrownBy(() -> StoragePathUtils.validateRange(-1L, 10L))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> StoragePathUtils.validateRange(20L, 10L))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> StoragePathUtils.calculateBoundedRangeLength(0L, 10L, 0L))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> StoragePathUtils.calculateBoundedRangeLength(TEST_FILE_SIZE, 120L, TEST_FILE_SIZE))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证定长通道输入流按偏移精确读取分片并在关闭后释放底层通道
     *
     * @param tempDir JUnit 临时目录
     * @throws IOException 文件读写失败时抛出
     */
    @Test
    void shouldReadExactBoundedRangeAndCloseUnderlyingChannel(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("range-sample.txt");
        Files.writeString(file, "0123456789abcdefghijklmnopqrstuvwxyz", StandardCharsets.UTF_8);

        SeekableByteChannel channel = Files.newByteChannel(file);
        try (BoundedChannelInputStream in = new BoundedChannelInputStream(channel, 5L, 6L)) {
            int firstByte = in.read();
            assertThat((char) firstByte).isEqualTo('5');

            byte[] buffer = new byte[10];
            int count = in.read(buffer, 1, 8);
            assertThat(count).isEqualTo(5);
            assertThat(new String(buffer, 1, count, StandardCharsets.UTF_8)).isEqualTo("6789a");
            assertThat(in.read()).isEqualTo(-1);
            assertThat(in.read(buffer, 0, buffer.length)).isEqualTo(-1);
        }

        assertThat(channel.isOpen()).isFalse();
    }

    /**
     * 验证闭区间最大字节数计算正确处理常规区间与 Long.MAX_VALUE 边界防溢出
     */
    @Test
    void shouldComputeMaxRangeBytesWithoutOverflow() {
        assertThat(StoragePathUtils.computeMaxRangeBytes(0L, 0L)).isEqualTo(1L);
        assertThat(StoragePathUtils.computeMaxRangeBytes(10L, 19L)).isEqualTo(10L);
        assertThat(StoragePathUtils.computeMaxRangeBytes(0L, Long.MAX_VALUE)).isEqualTo(Long.MAX_VALUE);
        assertThatThrownBy(() -> StoragePathUtils.computeMaxRangeBytes(10L, 5L))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证 Content-Range 响应头校验覆盖合法格式（精确总长与通配符）及异常边界
     */
    @Test
    void shouldValidateContentRangeHeaderStrictly() {
        StoragePathUtils.validateContentRangeHeader("bytes 10-19/100", 10L, "S3");
        StoragePathUtils.validateContentRangeHeader("bytes 10-19/*", 10L, "WebDAV");

        assertThatThrownBy(() -> StoragePathUtils.validateContentRangeHeader(null, 10L, "S3"))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
        assertThatThrownBy(() -> StoragePathUtils.validateContentRangeHeader("items 10-19/100", 10L, "WebDAV"))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
        assertThatThrownBy(() -> StoragePathUtils.validateContentRangeHeader("bytes 0-19/100", 10L, "WebDAV"))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
        assertThatThrownBy(() -> StoragePathUtils.validateContentRangeHeader("bytes 10-100/100", 10L, "S3"))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
    }
}
