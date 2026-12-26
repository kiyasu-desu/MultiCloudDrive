package com.multiclouddrive.storage.integration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 联调测试本地配置解析辅助类
 * <br>
 * 按「系统属性 &gt; 环境变量 &gt; 仓库根目录 .env 文件 &gt; 默认值」优先级读取配置，
 * 避免在日志或异常中打印任何配置值
 */
final class DotEnvTestSupport {

    /**
     * 本地环境变量文件名
     */
    private static final String DOT_ENV_FILE_NAME = ".env";

    /**
     * 上级目录相对路径（兼容 Maven 在 {@code back/} 下运行）
     */
    private static final String PARENT_DIR = "..";

    /**
     * 注释行前缀
     */
    private static final String COMMENT_PREFIX = "#";

    /**
     * 键值分隔字符
     */
    private static final char KEY_VALUE_SEPARATOR = '=';

    /**
     * 双引号字符
     */
    private static final char DOUBLE_QUOTE = '"';

    /**
     * 单引号字符
     */
    private static final char SINGLE_QUOTE = '\'';

    /**
     * 带成对引号包裹的值最小长度
     */
    private static final int MIN_QUOTED_LENGTH = 2;

    /**
     * 缓存解析后的本地 .env 键值映射
     */
    private static final Map<String, String> DOT_ENV_VALUES = loadDotEnvValues();

    private DotEnvTestSupport() {
    }

    /**
     * 按优先级解析联调测试配置值
     *
     * @param propertyName JVM 系统属性名，可为 {@code null}
     * @param envName      环境变量或 .env 键名，可为 {@code null}
     * @param defaultValue 均未配置时的默认值
     * @return 解析后的配置值
     */
    static String resolve(String propertyName, String envName, String defaultValue) {
        if (propertyName != null) {
            String prop = System.getProperty(propertyName);
            if (prop != null && !prop.isBlank()) {
                return prop.trim();
            }
        }
        if (envName != null) {
            String env = System.getenv(envName);
            if (env != null && !env.isBlank()) {
                return env.trim();
            }
            String dotEnv = DOT_ENV_VALUES.get(envName);
            if (dotEnv != null && !dotEnv.isBlank()) {
                return dotEnv.trim();
            }
        }
        return defaultValue;
    }

    private static Map<String, String> loadDotEnvValues() {
        List<Path> candidates = List.of(
                Path.of(DOT_ENV_FILE_NAME),
                Path.of(PARENT_DIR, DOT_ENV_FILE_NAME)
        );
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return parseDotEnvFile(candidate);
            }
        }
        return Map.of();
    }

    private static Map<String, String> parseDotEnvFile(Path file) {
        Map<String, String> values = new HashMap<>();
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith(COMMENT_PREFIX)) {
                    continue;
                }
                int sepIndex = line.indexOf(KEY_VALUE_SEPARATOR);
                if (sepIndex <= 0) {
                    continue;
                }
                String key = line.substring(0, sepIndex).trim();
                String value = stripSymmetricQuotes(line.substring(sepIndex + 1).trim());
                if (!key.isEmpty()) {
                    values.put(key, value);
                }
            }
        } catch (IOException ex) {
            return Map.of();
        }
        return Map.copyOf(values);
    }

    private static String stripSymmetricQuotes(String value) {
        if (value.length() < MIN_QUOTED_LENGTH) {
            return value;
        }
        char first = value.charAt(0);
        char last = value.charAt(value.length() - 1);
        boolean doubleQuoted = first == DOUBLE_QUOTE && last == DOUBLE_QUOTE;
        boolean singleQuoted = first == SINGLE_QUOTE && last == SINGLE_QUOTE;
        if (doubleQuoted || singleQuoted) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
