package com.multiclouddrive.vfs.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link VfsMimeTypeResolver} 单元测试
 */
class VfsMimeTypeResolverTest {

    /**
     * 验证有效声明 MIME 会被规范化并剥离参数，且优先于扩展名推导
     */
    @Test
    void shouldNormalizeAndPreferValidDeclaredMimeType() {
        assertThat(VfsMimeTypeResolver.resolve("data.bin", "Text/Plain; charset=utf-8"))
            .isEqualTo("text/plain");
        assertThat(VfsMimeTypeResolver.resolve("doc.txt", "Application/PDF ; version=1.7"))
            .isEqualTo("application/pdf");
    }

    /**
     * 验证空声明或通用二进制声明时按扩展名推导标准 MIME 类型
     */
    @Test
    void shouldFallbackToExtensionMappingWhenDeclaredIsEmptyOrOctetStream() {
        assertThat(VfsMimeTypeResolver.resolve("report.PDF", null))
            .isEqualTo("application/pdf");
        assertThat(VfsMimeTypeResolver.resolve("photo.jpeg", "application/octet-stream"))
            .isEqualTo("image/jpeg");
        assertThat(VfsMimeTypeResolver.resolve("demo.mp4", "   "))
            .isEqualTo("video/mp4");
        assertThat(VfsMimeTypeResolver.resolve("schema.yaml", "application/octet-stream; charset=binary"))
            .isEqualTo("application/yaml");
        assertThat(VfsMimeTypeResolver.resolve("archive.unknownext", "application/octet-stream"))
            .isEqualTo(VfsMimeTypeResolver.DEFAULT_MIME_TYPE);
    }

    /**
     * 验证含控制字符、CRLF 注入、非法格式或超长声明 MIME 会被忽略并安全回退
     */
    @Test
    void shouldRejectUnsafeOrOverlongDeclaredMimeTypes() {
        assertThat(VfsMimeTypeResolver.resolve("note.txt", "text/plain\r\nX-Injected: 1"))
            .isEqualTo("text/plain");
        assertThat(VfsMimeTypeResolver.resolve("note.md", "invalid mime type"))
            .isEqualTo("text/markdown");
        assertThat(VfsMimeTypeResolver.resolve("image.png", "text/" + "a".repeat(VfsMimeTypeResolver.MAX_MIME_TYPE_LENGTH)))
            .isEqualTo("image/png");
        assertThat(VfsMimeTypeResolver.resolve("README", "bad/\0type"))
            .isEqualTo(VfsMimeTypeResolver.DEFAULT_MIME_TYPE);
    }

    /**
     * 验证安全 ASCII 扩展名提取过滤隐藏文件、非 ASCII 字符、特殊字符与超长扩展名
     */
    @Test
    void shouldExtractOnlySafeLowercaseAsciiExtensions() {
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("Report.PDF")).isEqualTo("pdf");
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("backup.tar.gz")).isEqualTo("gz");
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("file.7z")).isEqualTo("7z");
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension(".gitignore")).isEmpty();
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("README")).isEmpty();
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("trailing.")).isEmpty();
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("中文.文档")).isEmpty();
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("bad.ex-t")).isEmpty();
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension("bad." + "a".repeat(17))).isEmpty();
        assertThat(VfsMimeTypeResolver.extractSafeAsciiExtension(null)).isEmpty();
    }
}
