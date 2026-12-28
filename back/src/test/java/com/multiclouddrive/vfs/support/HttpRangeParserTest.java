package com.multiclouddrive.vfs.support;

import com.multiclouddrive.vfs.exception.RangeNotSatisfiableException;
import com.multiclouddrive.vfs.support.HttpRangeParser.ByteRange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link HttpRangeParser} 单元测试
 */
class HttpRangeParserTest {

    /**
     * 验证空头、空白头、未知单位与多区间请求按 RFC 9110 回退为空（全量 200 输出）
     */
    @Test
    void shouldReturnEmptyForMissingUnknownUnitOrMultipartRanges() {
        assertThat(HttpRangeParser.parse(null, 100L)).isEmpty();
        assertThat(HttpRangeParser.parse("   ", 100L)).isEmpty();
        assertThat(HttpRangeParser.parse("items=0-10", 100L)).isEmpty();
        assertThat(HttpRangeParser.parse("bytes=0-10, 20-30", 100L)).isEmpty();
        assertThat(HttpRangeParser.parse(null, 0L)).isEmpty();
    }

    /**
     * 验证头段、中段、尾截断、开放区间、后缀区间与超长后缀的精确解析
     */
    @Test
    void shouldParseValidSingleByteRangesAccurately() {
        ByteRange head = HttpRangeParser.parse("bytes=0-99", 1000L).orElseThrow();
        assertThat(head).isEqualTo(new ByteRange(0L, 99L, 100L, 1000L));
        assertThat(head.toContentRangeHeader()).isEqualTo("bytes 0-99/1000");

        ByteRange middle = HttpRangeParser.parse("BYTES=50-99", 1000L).orElseThrow();
        assertThat(middle).isEqualTo(new ByteRange(50L, 99L, 50L, 1000L));

        ByteRange clampedTail = HttpRangeParser.parse("bytes=50-524287", 200L).orElseThrow();
        assertThat(clampedTail).isEqualTo(new ByteRange(50L, 199L, 150L, 200L));
        assertThat(clampedTail.toContentRangeHeader()).isEqualTo("bytes 50-199/200");

        ByteRange openEnded = HttpRangeParser.parse("bytes=10-", 25L).orElseThrow();
        assertThat(openEnded).isEqualTo(new ByteRange(10L, 24L, 15L, 25L));

        ByteRange suffix = HttpRangeParser.parse("bytes=-10", 100L).orElseThrow();
        assertThat(suffix).isEqualTo(new ByteRange(90L, 99L, 10L, 100L));

        ByteRange oversizedSuffix = HttpRangeParser.parse("bytes=-99999999999999999999999", 100L).orElseThrow();
        assertThat(oversizedSuffix).isEqualTo(new ByteRange(0L, 99L, 100L, 100L));
    }

    /**
     * 验证越界、倒置、零后缀、格式非法、起点溢出等均抛出 416 异常并附带正确 Content-Range
     *
     * @param header 非法或不可满足的 Range 请求头
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "bytes=100-120",
        "bytes=100-",
        "bytes=20-10",
        "bytes=-0",
        "bytes=-",
        "bytes=abc",
        "bytes=0-1-2",
        "bytes= 0-10",
        "bytes=0- 10",
        "bytes=+0-10",
        "bytes=99999999999999999999999-99999999999999999999999"
    })
    void shouldThrow416ForInvalidOrUnsatisfiableRanges(String header) {
        assertThatThrownBy(() -> HttpRangeParser.parse(header, 100L))
            .isInstanceOf(RangeNotSatisfiableException.class)
            .satisfies(ex -> assertThat(((RangeNotSatisfiableException) ex).toContentRangeHeader())
                .isEqualTo("bytes */100"));
    }

    /**
     * 验证 0 字节文件收到任意 {@code bytes=} Range 头均抛出 416 且提示 {@code bytes *&#47;0}
     */
    @Test
    void shouldThrow416ForZeroByteFileWithAnyBytesRange() {
        assertThatThrownBy(() -> HttpRangeParser.parse("bytes=0-0", 0L))
            .isInstanceOf(RangeNotSatisfiableException.class)
            .satisfies(ex -> {
                RangeNotSatisfiableException rangeEx = (RangeNotSatisfiableException) ex;
                assertThat(rangeEx.getTotalSize()).isZero();
                assertThat(rangeEx.toContentRangeHeader()).isEqualTo("bytes */0");
            });

        assertThatThrownBy(() -> HttpRangeParser.parse("bytes=-1", 0L))
            .isInstanceOf(RangeNotSatisfiableException.class);
    }

    /**
     * 验证负文件长度抛出 {@link IllegalArgumentException}
     */
    @Test
    void shouldRejectNegativeFileSize() {
        assertThatThrownBy(() -> HttpRangeParser.parse(null, -1L))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
