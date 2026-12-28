package com.multiclouddrive.vfs.support;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * VFS 文件 MIME 类型规范化推导与安全 ASCII 扩展名提取工具类
 */
public final class VfsMimeTypeResolver {

    /**
     * 默认通用二进制 MIME 类型
     */
    public static final String DEFAULT_MIME_TYPE = "application/octet-stream";

    /**
     * MIME 类型最大字符长度（与数据库 {@code file_object.mime_type VARCHAR(128)} 对齐）
     */
    public static final int MAX_MIME_TYPE_LENGTH = 128;

    /**
     * 拼接物理对象键时允许保留的 ASCII 扩展名最大长度
     */
    public static final int MAX_SAFE_EXTENSION_LENGTH = 16;

    /**
     * MIME 媒体类型参数分隔符
     */
    private static final char MIME_PARAM_DELIMITER = ';';

    /**
     * 文件扩展名分隔符
     */
    private static final char EXTENSION_SEPARATOR = '.';

    /**
     * 空字符串常量
     */
    private static final String EMPTY_STRING = "";

    /**
     * 合法 RFC 9110 风格 MIME 类型正则（拒绝控制字符、换行符与非法符号）
     */
    private static final Pattern VALID_MIME_TYPE_PATTERN =
        Pattern.compile("^[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+$");

    /**
     * 安全纯 ASCII 字母数字扩展名正则
     */
    private static final Pattern SAFE_ASCII_EXTENSION_PATTERN =
        Pattern.compile("^[a-z0-9]{1," + MAX_SAFE_EXTENSION_LENGTH + "}$");

    /**
     * 常见文件扩展名到标准 MIME 类型的映射表
     */
    private static final Map<String, String> EXTENSION_MIME_MAP = Map.ofEntries(
        Map.entry("txt", "text/plain"),
        Map.entry("log", "text/plain"),
        Map.entry("md", "text/markdown"),
        Map.entry("csv", "text/csv"),
        Map.entry("json", "application/json"),
        Map.entry("xml", "application/xml"),
        Map.entry("html", "text/html"),
        Map.entry("htm", "text/html"),
        Map.entry("css", "text/css"),
        Map.entry("js", "text/javascript"),
        Map.entry("mjs", "text/javascript"),
        Map.entry("ts", "text/typescript"),
        Map.entry("java", "text/x-java-source"),
        Map.entry("py", "text/x-python"),
        Map.entry("go", "text/x-go"),
        Map.entry("sql", "application/sql"),
        Map.entry("yml", "application/yaml"),
        Map.entry("yaml", "application/yaml"),
        Map.entry("pdf", "application/pdf"),
        Map.entry("doc", "application/msword"),
        Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        Map.entry("xls", "application/vnd.ms-excel"),
        Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        Map.entry("ppt", "application/vnd.ms-powerpoint"),
        Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        Map.entry("png", "image/png"),
        Map.entry("jpg", "image/jpeg"),
        Map.entry("jpeg", "image/jpeg"),
        Map.entry("gif", "image/gif"),
        Map.entry("webp", "image/webp"),
        Map.entry("bmp", "image/bmp"),
        Map.entry("ico", "image/x-icon"),
        Map.entry("svg", "image/svg+xml"),
        Map.entry("mp3", "audio/mpeg"),
        Map.entry("wav", "audio/wav"),
        Map.entry("ogg", "audio/ogg"),
        Map.entry("flac", "audio/flac"),
        Map.entry("m4a", "audio/mp4"),
        Map.entry("mp4", "video/mp4"),
        Map.entry("webm", "video/webm"),
        Map.entry("mov", "video/quicktime"),
        Map.entry("zip", "application/zip"),
        Map.entry("gz", "application/gzip"),
        Map.entry("tar", "application/x-tar"),
        Map.entry("7z", "application/x-7z-compressed")
    );

    /**
     * 工具类私有构造器，禁止实例化
     */
    private VfsMimeTypeResolver() {
    }

    /**
     * 规范化声明的 {@code Content-Type} 并结合文件扩展名推导安全 MIME 类型
     *
     * <p>若声明类型格式合法、长度不超过 {@value #MAX_MIME_TYPE_LENGTH} 字符且不是通用二进制类型，
     * 则优先返回规范化后的声明类型；否则基于文件扩展名查表推导，未命中时回退至
     * {@value #DEFAULT_MIME_TYPE}。
     *
     * @param fileName            原始文件名（可为空）
     * @param declaredContentType 客户端或服务端声明的 Content-Type（可为空）
     * @return 规范且不含控制字符的 MIME 类型
     */
    public static String resolve(String fileName, String declaredContentType) {
        String normalizedDeclared = normalizeDeclaredMimeType(declaredContentType);
        if (!normalizedDeclared.isEmpty() && !DEFAULT_MIME_TYPE.equals(normalizedDeclared)) {
            return normalizedDeclared;
        }
        String ext = extractRawExtension(fileName);
        if (ext.isEmpty()) {
            return DEFAULT_MIME_TYPE;
        }
        return EXTENSION_MIME_MAP.getOrDefault(ext, DEFAULT_MIME_TYPE);
    }

    /**
     * 从文件名提取可用于拼接物理 {@code object_key} 的安全小写纯 ASCII 扩展名（不含前导点号）
     *
     * @param fileName 原始文件名（可为空）
     * @return 满足 {@code ^[a-z0-9]{1,16}$} 的扩展名；无扩展名、隐藏文件或含非法字符时返回空字符串
     */
    public static String extractSafeAsciiExtension(String fileName) {
        String ext = extractRawExtension(fileName);
        if (ext.isEmpty() || !SAFE_ASCII_EXTENSION_PATTERN.matcher(ext).matches()) {
            return EMPTY_STRING;
        }
        return ext;
    }

    private static String normalizeDeclaredMimeType(String rawMimeType) {
        if (rawMimeType == null || rawMimeType.isBlank()) {
            return EMPTY_STRING;
        }
        int semiIndex = rawMimeType.indexOf(MIME_PARAM_DELIMITER);
        String base = semiIndex >= 0 ? rawMimeType.substring(0, semiIndex) : rawMimeType;
        String candidate = base.trim().toLowerCase(Locale.ROOT);
        if (candidate.isEmpty() || candidate.length() > MAX_MIME_TYPE_LENGTH) {
            return EMPTY_STRING;
        }
        if (!VALID_MIME_TYPE_PATTERN.matcher(candidate).matches()) {
            return EMPTY_STRING;
        }
        return candidate;
    }

    private static String extractRawExtension(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return EMPTY_STRING;
        }
        String trimmed = fileName.trim();
        int lastDot = trimmed.lastIndexOf(EXTENSION_SEPARATOR);
        boolean hasExtension = lastDot > 0 && lastDot < trimmed.length() - 1;
        if (!hasExtension) {
            return EMPTY_STRING;
        }
        return trimmed.substring(lastDot + 1).toLowerCase(Locale.ROOT);
    }
}
