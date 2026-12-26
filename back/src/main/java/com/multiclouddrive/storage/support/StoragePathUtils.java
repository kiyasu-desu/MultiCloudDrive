package com.multiclouddrive.storage.support;

import com.multiclouddrive.storage.exception.StorageException;

import java.util.regex.Pattern;

/**
 * 异构存储对象键、基准前缀与 HTTP Range 区间校验工具类
 */
public final class StoragePathUtils {

    /**
     * 标准正斜杠分隔符
     */
    private static final String SLASH = "/";

    /**
     * 双正斜杠前缀（用于拦截 UNC 类网络路径）
     */
    private static final String DOUBLE_SLASH = "//";

    /**
     * Windows 反斜杠分隔符
     */
    private static final char BACKSLASH = '\\';

    /**
     * NUL 空字符
     */
    private static final char NUL_CHAR = '\0';

    /**
     * 当前目录相对段
     */
    private static final String CURRENT_DIR_SEGMENT = ".";

    /**
     * 上级目录穿越相对段
     */
    private static final String PARENT_DIR_SEGMENT = "..";

    /**
     * split 保留末尾空字符串的限制参数
     */
    private static final int SPLIT_KEEP_EMPTY_LIMIT = -1;

    /**
     * Windows 盘符前缀匹配正则
     */
    private static final Pattern DRIVE_PREFIX_PATTERN = Pattern.compile("^[A-Za-z]:.*$");

    /**
     * Content-Range 总长度未知通配符
     */
    private static final String CONTENT_RANGE_WILDCARD = "*";

    /**
     * Content-Range 正则起始偏移捕获组下标
     */
    private static final int CONTENT_RANGE_GROUP_START = 1;

    /**
     * Content-Range 正则结束偏移捕获组下标
     */
    private static final int CONTENT_RANGE_GROUP_END = 2;

    /**
     * Content-Range 正则总长度捕获组下标
     */
    private static final int CONTENT_RANGE_GROUP_TOTAL = 3;

    /**
     * 标准 HTTP 字节范围响应头格式（如 {@code bytes 0-99/500} 或 {@code bytes 0-99/*}）
     */
    private static final Pattern CONTENT_RANGE_PATTERN =
        Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);

    private StoragePathUtils() {
    }

    /**
     * 规范化相对对象键，拒绝路径穿越、绝对盘符、UNC 路径、空段与控制字符
     *
     * @param rawKey 原始相对对象键
     * @return 使用 {@code /} 分隔且不含前导/尾随斜杠的规范对象键
     * @throws StorageException 路径非法时抛出
     */
    public static String normalizeRelativeKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw StorageException.badRequest("对象键不能为空");
        }
        String sanitized = sanitizeAndConvertSeparators(rawKey, "对象键");
        if (sanitized.startsWith(SLASH)) {
            sanitized = sanitized.substring(1);
        }
        if (sanitized.isEmpty() || sanitized.endsWith(SLASH)) {
            throw StorageException.badRequest("对象键不能为空或以斜杠结尾");
        }
        validateSegments(sanitized, "对象键");
        return sanitized;
    }

    /**
     * 规范化存储源基准前缀，空值或根路径 {@code /} 均归一化为空字符串
     *
     * @param rawPrefix 原始基准前缀
     * @return 不含首尾斜杠的规范前缀（根目录返回空字符串）
     * @throws StorageException 前缀非法时抛出
     */
    public static String normalizePrefix(String rawPrefix) {
        if (rawPrefix == null || rawPrefix.isBlank()) {
            return "";
        }
        String trimmed = rawPrefix.trim();
        if (SLASH.equals(trimmed)) {
            return "";
        }
        String sanitized = sanitizeAndConvertSeparators(trimmed, "存储前缀");
        if (sanitized.startsWith(SLASH)) {
            sanitized = sanitized.substring(1);
        }
        if (sanitized.endsWith(SLASH)) {
            sanitized = sanitized.substring(0, sanitized.length() - 1);
        }
        if (sanitized.isEmpty()) {
            return "";
        }
        validateSegments(sanitized, "存储前缀");
        return sanitized;
    }

    /**
     * 将存储源基准前缀与相对对象键拼接为完整对象键
     *
     * @param basePrefix  基准前缀（允许为空或 {@code /}）
     * @param relativeKey 相对对象键
     * @return 拼接后的完整对象键
     * @throws StorageException 前缀或对象键非法时抛出
     */
    public static String joinObjectKey(String basePrefix, String relativeKey) {
        String normalizedPrefix = normalizePrefix(basePrefix);
        String normalizedKey = normalizeRelativeKey(relativeKey);
        if (normalizedPrefix.isEmpty()) {
            return normalizedKey;
        }
        return normalizedPrefix + SLASH + normalizedKey;
    }

    /**
     * 从完整对象键中剥离基准前缀并返回规范相对对象键
     *
     * @param basePrefix 基准前缀（允许为空或 {@code /}）
     * @param fullKey    完整对象键
     * @return 剥离前缀后的相对对象键
     * @throws StorageException 完整对象键不位于基准前缀下或格式非法时抛出
     */
    public static String stripBasePrefix(String basePrefix, String fullKey) {
        String normalizedPrefix = normalizePrefix(basePrefix);
        String normalizedFullKey = normalizeRelativeKey(fullKey);
        if (normalizedPrefix.isEmpty()) {
            return normalizedFullKey;
        }
        String expectedPrefix = normalizedPrefix + SLASH;
        if (!normalizedFullKey.startsWith(expectedPrefix)) {
            throw StorageException.badRequest("对象键不在存储源基准前缀范围内");
        }
        return normalizeRelativeKey(normalizedFullKey.substring(expectedPrefix.length()));
    }

    /**
     * 校验 HTTP Range 闭区间起止字节偏移是否合法
     *
     * @param start 起始字节偏移（含），必须大于等于 0
     * @param end   结束字节偏移（含），必须大于等于 {@code start}
     * @throws StorageException 区间非法时抛出
     */
    public static void validateRange(long start, long end) {
        if (start < 0L || end < start) {
            throw StorageException.badRequest("Range 字节区间非法");
        }
    }

    /**
     * 计算闭区间 {@code [start, end]} 的最大可读字节数，避免 {@code Long.MAX_VALUE} 边界溢出
     *
     * @param start 起始字节偏移（含）
     * @param end   结束字节偏移（含）
     * @return 最大可读字节数
     * @throws StorageException 区间非法时抛出
     */
    public static long computeMaxRangeBytes(long start, long end) {
        validateRange(start, end);
        long diff = end - start;
        return diff == Long.MAX_VALUE ? Long.MAX_VALUE : diff + 1L;
    }

    /**
     * 校验远端存储返回的 {@code Content-Range} 响应头是否与请求起始偏移匹配
     *
     * @param contentRange  响应头原始值
     * @param expectedStart 请求的起始字节偏移（含）
     * @param storageLabel  存储类型标识
     * @throws StorageException 响应头缺失、格式非法或区间不匹配时抛出
     */
    public static void validateContentRangeHeader(String contentRange, long expectedStart, String storageLabel) {
        if (contentRange == null || contentRange.isBlank()) {
            throw StorageException.unavailable(storageLabel + " 服务端不支持 Range 分片读取");
        }
        var matcher = CONTENT_RANGE_PATTERN.matcher(contentRange.trim());
        if (!matcher.matches()) {
            throw StorageException.unavailable(storageLabel + " 服务端返回的 Content-Range 格式非法");
        }
        try {
            long respStart = Long.parseLong(matcher.group(CONTENT_RANGE_GROUP_START));
            long respEnd = Long.parseLong(matcher.group(CONTENT_RANGE_GROUP_END));
            if (respStart != expectedStart || respEnd < respStart) {
                throw StorageException.unavailable(storageLabel + " 服务端返回的 Range 区间与请求不匹配");
            }
            String totalToken = matcher.group(CONTENT_RANGE_GROUP_TOTAL);
            if (!CONTENT_RANGE_WILDCARD.equals(totalToken)) {
                long total = Long.parseLong(totalToken);
                if (respEnd >= total) {
                    throw StorageException.unavailable(storageLabel + " 服务端返回的 Range 区间超出对象总长度");
                }
            }
        } catch (NumberFormatException ex) {
            throw StorageException.unavailable(storageLabel + " 服务端返回的 Content-Range 数值非法", ex);
        }
    }

    /**
     * 校验并计算闭区间 {@code [start, end]} 在给定文件大小下的实际可读字节数
     *
     * @param start    起始字节偏移（含）
     * @param end      结束字节偏移（含），超过文件尾时自动截断至 EOF
     * @param fileSize 文件总字节大小
     * @return 实际可读字节数（始终大于 0）
     * @throws StorageException 区间非法、文件为空或起始偏移越界时抛出
     */
    public static long calculateBoundedRangeLength(long start, long end, long fileSize) {
        validateRange(start, end);
        if (fileSize <= 0L || start >= fileSize) {
            throw StorageException.badRequest("Range 起始偏移超出文件长度");
        }
        long effectiveEnd = Math.min(end, fileSize - 1L);
        return effectiveEnd - start + 1L;
    }

    private static String sanitizeAndConvertSeparators(String input, String fieldLabel) {
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == NUL_CHAR || Character.isISOControl(ch)) {
                throw StorageException.badRequest(fieldLabel + "包含非法控制字符");
            }
        }
        if (DRIVE_PREFIX_PATTERN.matcher(input).matches()) {
            throw StorageException.badRequest(fieldLabel + "不允许包含盘符前缀");
        }
        String converted = input.replace(BACKSLASH, '/');
        if (converted.startsWith(DOUBLE_SLASH)) {
            throw StorageException.badRequest(fieldLabel + "不允许使用 UNC 或双斜杠开头路径");
        }
        return converted;
    }

    private static void validateSegments(String path, String fieldLabel) {
        String[] segments = path.split(SLASH, SPLIT_KEEP_EMPTY_LIMIT);
        for (String segment : segments) {
            if (segment.isEmpty()) {
                throw StorageException.badRequest(fieldLabel + "不允许包含空路径段");
            }
            if (CURRENT_DIR_SEGMENT.equals(segment) || PARENT_DIR_SEGMENT.equals(segment)) {
                throw StorageException.badRequest(fieldLabel + "不允许包含相对目录穿越段");
            }
            if (DRIVE_PREFIX_PATTERN.matcher(segment).matches()) {
                throw StorageException.badRequest(fieldLabel + "不允许包含盘符前缀");
            }
        }
    }
}
