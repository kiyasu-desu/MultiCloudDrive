package com.multiclouddrive.dashboard.support;

import com.multiclouddrive.dashboard.model.FileCategory;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 文件类型语义分类纯工具类（MIME 优先、通用二进制 MIME 与未知 MIME 回退扩展名） */
public final class FileCategoryClassifier {

    /** 默认通用二进制 MIME 类型（与 {@code VfsMimeTypeResolver} 对齐） */
    public static final String DEFAULT_MIME_TYPE = "application/octet-stream";
    /** MIME 媒体类型参数分隔符 */
    private static final char MIME_PARAM_DELIMITER = ';';
    /** 文件扩展名分隔符 */
    private static final char EXTENSION_SEPARATOR = '.';
    /** 空字符串常量 */
    private static final String EMPTY = "";
    /** 图片 MIME 前缀 */
    private static final String MIME_IMAGE_PREFIX = "image/";
    /** 视频 MIME 前缀 */
    private static final String MIME_VIDEO_PREFIX = "video/";
    /** 音频 MIME 前缀 */
    private static final String MIME_AUDIO_PREFIX = "audio/";
    /** 文档类 MIME 集合 */
    private static final Set<String> DOCUMENT_MIMES = Set.of(
        "application/pdf", "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/rtf", "text/plain", "text/markdown", "text/csv", "text/tab-separated-values",
        "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.oasis.opendocument.presentation", "application/epub+zip"
    );
    /** 代码与配置类 MIME 集合 */
    private static final Set<String> CODE_MIMES = Set.of(
        "application/json", "application/xml", "text/xml", "text/html", "text/css", "text/javascript",
        "application/javascript", "application/x-javascript", "text/typescript", "application/typescript",
        "text/x-java-source", "text/x-python", "text/x-go", "application/sql", "application/yaml",
        "application/x-yaml", "text/yaml", "text/x-c", "text/x-c++", "text/x-csharp", "text/x-php",
        "text/x-ruby", "text/x-shellscript", "application/x-sh", "application/toml"
    );
    /** 扩展名分类映射表初始容量 */
    private static final int INITIAL_EXTENSION_MAP_CAPACITY = 128;
    /** 压缩归档类 MIME 集合 */
    private static final Set<String> ARCHIVE_MIMES = Set.of(
        "application/zip", "application/x-zip-compressed", "application/gzip", "application/x-gzip",
        "application/x-tar", "application/x-7z-compressed", "application/vnd.rar", "application/x-rar-compressed",
        "application/x-bzip2", "application/x-xz", "application/zstd", "application/java-archive"
    );
    /** 扩展名到语义分类的映射表 */
    private static final Map<String, FileCategory> EXTENSION_CATEGORIES = buildExtensionCategories();
    /** 工具类私有构造器，禁止实例化 */
    private FileCategoryClassifier() {
    }

    /**
     * 按 MIME 类型与原始文件名归类文件语义类别
     *
     * @param mimeType 文件 MIME 类型（可含参数与大小写差异，可空）
     * @param fileName 文件名称（可空）
     * @return 7 大语义分类之一，无法识别时返回 {@link FileCategory#OTHER}
     */
    public static FileCategory classify(String mimeType, String fileName) {
        return classifyByMimeAndExtension(mimeType, extractExtension(fileName));
    }

    /**
     * 按 MIME 类型与已提取扩展名归类文件语义类别（供 SQL 预聚合行复用）
     *
     * @param mimeType  文件 MIME 类型（可含参数与大小写差异，可空）
     * @param extension 已提取扩展名（不含前导点，大小写不敏感，可空）
     * @return 7 大语义分类之一，无法识别时返回 {@link FileCategory#OTHER}
     */
    public static FileCategory classifyByMimeAndExtension(String mimeType, String extension) {
        String normalizedMime = normalizeMimeType(mimeType);
        if (!normalizedMime.isEmpty() && !DEFAULT_MIME_TYPE.equals(normalizedMime)) {
            FileCategory mimeCategory = resolveByMime(normalizedMime);
            if (mimeCategory != null) {
                return mimeCategory;
            }
        }
        return resolveByExtension(normalizeExtension(extension));
    }

    /**
     * 从文件名提取小写扩展名（不含前导点）
     * <br>
     * 与 {@code VfsMimeTypeResolver} 保持同一口径：无扩展名、隐藏文件（如 {@code .gitignore}）
     * 与点号结尾均返回空字符串；多点文件名取最后一段。
     *
     * @param fileName 原始文件名（可空）
     * @return 小写扩展名；无法提取时返回空字符串
     */
    public static String extractExtension(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return EMPTY;
        }
        String trimmed = fileName.trim();
        int lastDot = trimmed.lastIndexOf(EXTENSION_SEPARATOR);
        if (lastDot <= 0 || lastDot >= trimmed.length() - 1) {
            return EMPTY;
        }
        return trimmed.substring(lastDot + 1).toLowerCase(Locale.ROOT);
    }

    private static String normalizeMimeType(String rawMimeType) {
        if (rawMimeType == null || rawMimeType.isBlank()) {
            return EMPTY;
        }
        int semiIndex = rawMimeType.indexOf(MIME_PARAM_DELIMITER);
        String base = semiIndex >= 0 ? rawMimeType.substring(0, semiIndex) : rawMimeType;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 规范化扩展名：去除首尾空白、转为小写并剥离单个前导点号
     *
     * @param extension 原始扩展名（可空，可带前导点号）
     * @return 小写无前导点扩展名；为空或空白时返回空字符串
     */
    public static String normalizeExtension(String extension) {
        if (extension == null || extension.isBlank()) {
            return EMPTY;
        }
        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        return normalized.charAt(0) == EXTENSION_SEPARATOR ? normalized.substring(1) : normalized;
    }

    private static FileCategory resolveByMime(String normalizedMime) {
        if (normalizedMime.startsWith(MIME_IMAGE_PREFIX)) {
            return FileCategory.IMAGE;
        }
        if (normalizedMime.startsWith(MIME_VIDEO_PREFIX)) {
            return FileCategory.VIDEO;
        }
        if (normalizedMime.startsWith(MIME_AUDIO_PREFIX)) {
            return FileCategory.AUDIO;
        }
        if (DOCUMENT_MIMES.contains(normalizedMime)) {
            return FileCategory.DOCUMENT;
        }
        if (CODE_MIMES.contains(normalizedMime)) {
            return FileCategory.CODE;
        }
        if (ARCHIVE_MIMES.contains(normalizedMime)) {
            return FileCategory.ARCHIVE;
        }
        return null;
    }

    private static FileCategory resolveByExtension(String extension) {
        if (extension.isEmpty()) {
            return FileCategory.OTHER;
        }
        return EXTENSION_CATEGORIES.getOrDefault(extension, FileCategory.OTHER);
    }

    private static Map<String, FileCategory> buildExtensionCategories() {
        Map<String, FileCategory> categories = HashMap.newHashMap(INITIAL_EXTENSION_MAP_CAPACITY);
        register(categories, FileCategory.DOCUMENT, Set.of(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "markdown", "csv", "tsv",
            "rtf", "odt", "ods", "odp", "pages", "numbers", "key", "epub", "mobi", "log"
        ));
        register(categories, FileCategory.IMAGE, Set.of(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "svg", "tif", "tiff", "heic", "heif",
            "avif", "psd", "raw"
        ));
        register(categories, FileCategory.VIDEO, Set.of(
            "mp4", "webm", "mov", "avi", "mkv", "flv", "wmv", "m4v", "mpeg", "mpg", "3gp"
        ));
        register(categories, FileCategory.AUDIO, Set.of(
            "mp3", "wav", "ogg", "flac", "m4a", "aac", "wma", "opus", "mid", "midi", "aiff", "ape"
        ));
        register(categories, FileCategory.ARCHIVE, Set.of(
            "zip", "gz", "tar", "tgz", "tbz2", "bz2", "xz", "7z", "rar", "zst", "jar", "war", "ear",
            "iso", "dmg"
        ));
        register(categories, FileCategory.CODE, Set.of(
            "json", "xml", "html", "htm", "css", "scss", "sass", "less", "js", "mjs", "cjs", "jsx",
            "ts", "tsx", "java", "kt", "kts", "py", "go", "rs", "c", "h", "cpp", "cc", "cxx", "hpp",
            "cs", "php", "rb", "swift", "scala", "sh", "bash", "zsh", "ps1", "bat", "cmd", "sql",
            "yml", "yaml", "toml", "ini", "conf", "vue", "svelte", "dart", "lua", "r", "pl", "gradle"
        ));
        return Map.copyOf(categories);
    }

    private static void register(Map<String, FileCategory> categories, FileCategory category, Set<String> extensions) {
        for (String extension : extensions) {
            categories.put(extension, category);
        }
    }
}
