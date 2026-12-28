package com.multiclouddrive.vfs.support;

import com.multiclouddrive.vfs.exception.RangeNotSatisfiableException;

import java.util.Locale;
import java.util.Optional;

/**
 * RFC 9110 单区间 HTTP {@code Range} 请求头解析器
 *
 * <p>空头、未知单位或多区间请求按规范忽略并返回 {@link Optional#empty()}（由调用方回退 {@code 200 OK} 全量输出）；
 * 非法或越界的单区间请求抛出 {@link RangeNotSatisfiableException}（对应 HTTP {@code 416}）。
 */
public final class HttpRangeParser {

    /**
     * 字节范围单位前缀（忽略大小写匹配）
     */
    private static final String BYTES_UNIT_PREFIX = "bytes=";

    /**
     * 区间连字符分隔符
     */
    private static final char RANGE_DASH = '-';

    /**
     * 多区间逗号分隔符
     */
    private static final char RANGE_COMMA = ',';

    /**
     * 零字节常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * ASCII 数字最小字符
     */
    private static final char ASCII_ZERO = '0';

    /**
     * ASCII 数字最大字符
     */
    private static final char ASCII_NINE = '9';

    /**
     * 十进制基数
     */
    private static final int DECIMAL_RADIX = 10;

    /**
     * {@code Content-Range} 响应头前缀
     */
    private static final String CONTENT_RANGE_BYTES_PREFIX = "bytes ";

    /**
     * {@code Content-Range} 响应头总量分隔符
     */
    private static final char CONTENT_RANGE_SLASH = '/';

    /**
     * 工具类私有构造器，禁止实例化
     */
    private HttpRangeParser() {
    }

    /**
     * 解析 HTTP {@code Range} 请求头并计算目标文件内的有效字节闭区间
     *
     * @param rangeHeader 原始 {@code Range} 请求头（可为空）
     * @param fileSize    目标文件完整字节大小（必须大于等于 0）
     * @return 解析得到的有效字节区间；无 {@code Range}、非 {@code bytes=} 单位或多区间时返回 {@link Optional#empty()}
     * @throws IllegalArgumentException     {@code fileSize} 为负数时抛出
     * @throws RangeNotSatisfiableException 单区间格式非法、越界或文件为空时抛出
     */
    public static Optional<ByteRange> parse(String rangeHeader, long fileSize) {
        if (fileSize < ZERO_BYTES) {
            throw new IllegalArgumentException("文件总字节数不能为负数");
        }
        if (rangeHeader == null || rangeHeader.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rangeHeader.trim();
        if (trimmed.length() < BYTES_UNIT_PREFIX.length()
            || !trimmed.substring(0, BYTES_UNIT_PREFIX.length()).toLowerCase(Locale.ROOT).equals(BYTES_UNIT_PREFIX)) {
            return Optional.empty();
        }
        String spec = trimmed.substring(BYTES_UNIT_PREFIX.length());
        if (spec.indexOf(RANGE_COMMA) >= 0) {
            return Optional.empty();
        }
        if (fileSize == ZERO_BYTES) {
            throw new RangeNotSatisfiableException(ZERO_BYTES, "空文件不支持 Range 分片读取");
        }

        int dashIndex = spec.indexOf(RANGE_DASH);
        if (dashIndex < 0 || spec.indexOf(RANGE_DASH, dashIndex + 1) >= 0) {
            throw new RangeNotSatisfiableException(fileSize, "Range 请求区间格式非法");
        }

        String startPart = spec.substring(0, dashIndex);
        String endPart = spec.substring(dashIndex + 1);
        if (startPart.isEmpty() && endPart.isEmpty()) {
            throw new RangeNotSatisfiableException(fileSize, "Range 请求区间不能为空");
        }

        if (startPart.isEmpty()) {
            return Optional.of(parseSuffixRange(endPart, fileSize));
        }
        if (endPart.isEmpty()) {
            return Optional.of(parseOpenEndedRange(startPart, fileSize));
        }
        return Optional.of(parseClosedRange(startPart, endPart, fileSize));
    }

    private static ByteRange parseSuffixRange(String suffixPart, long fileSize) {
        long suffixLength = parseAsciiDigitsSaturating(suffixPart, fileSize);
        if (suffixLength == ZERO_BYTES) {
            throw new RangeNotSatisfiableException(fileSize, "Range 后缀长度不能为 0");
        }
        long start = suffixLength >= fileSize ? ZERO_BYTES : fileSize - suffixLength;
        long end = fileSize - 1L;
        return buildRange(start, end, fileSize);
    }

    private static ByteRange parseOpenEndedRange(String startPart, long fileSize) {
        long start = parseAsciiDigitsStrict(startPart, fileSize);
        if (start >= fileSize) {
            throw new RangeNotSatisfiableException(fileSize, "Range 起始偏移超出文件长度");
        }
        return buildRange(start, fileSize - 1L, fileSize);
    }

    private static ByteRange parseClosedRange(String startPart, String endPart, long fileSize) {
        long start = parseAsciiDigitsStrict(startPart, fileSize);
        long end = parseAsciiDigitsSaturating(endPart, fileSize);
        if (start >= fileSize || end < start) {
            throw new RangeNotSatisfiableException(fileSize, "Range 字节区间不可满足");
        }
        long effectiveEnd = Math.min(end, fileSize - 1L);
        return buildRange(start, effectiveEnd, fileSize);
    }

    private static ByteRange buildRange(long start, long end, long fileSize) {
        long contentLength = end - start + 1L;
        return new ByteRange(start, end, contentLength, fileSize);
    }

    private static long parseAsciiDigitsStrict(String token, long fileSize) {
        assertAllAsciiDigits(token, fileSize);
        try {
            return Long.parseLong(token, DECIMAL_RADIX);
        } catch (NumberFormatException ex) {
            throw new RangeNotSatisfiableException(fileSize, "Range 起始偏移超出可表示范围");
        }
    }

    private static long parseAsciiDigitsSaturating(String token, long fileSize) {
        assertAllAsciiDigits(token, fileSize);
        try {
            return Long.parseLong(token, DECIMAL_RADIX);
        } catch (NumberFormatException ex) {
            return Long.MAX_VALUE;
        }
    }

    private static void assertAllAsciiDigits(String token, long fileSize) {
        if (token.isEmpty()) {
            throw new RangeNotSatisfiableException(fileSize, "Range 请求区间格式非法");
        }
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            if (ch < ASCII_ZERO || ch > ASCII_NINE) {
                throw new RangeNotSatisfiableException(fileSize, "Range 字节偏移必须为非负十进制整数");
            }
        }
    }

    /**
     * 解析并裁剪后的有效闭区间字节范围
     *
     * @param start         起始字节偏移（含）
     * @param end           结束字节偏移（含）
     * @param contentLength 本次响应实际输出字节长度
     * @param totalSize     目标文件完整字节大小
     */
    public record ByteRange(long start, long end, long contentLength, long totalSize) {

        /**
         * 构造 RFC 9110 规范的 206 {@code Content-Range} 响应头值
         *
         * @return 形如 {@code bytes <start>-<end>/<totalSize>} 的响应头值
         */
        public String toContentRangeHeader() {
            return CONTENT_RANGE_BYTES_PREFIX + start + RANGE_DASH + end + CONTENT_RANGE_SLASH + totalSize;
        }
    }
}
