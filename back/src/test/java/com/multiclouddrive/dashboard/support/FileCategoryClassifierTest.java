package com.multiclouddrive.dashboard.support;

import com.multiclouddrive.dashboard.model.FileCategory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link FileCategoryClassifier} 纯单元测试 */
class FileCategoryClassifierTest {

    /** 验证 7 大语义分类的 MIME 与扩展名归类 */
    @Test
    void shouldClassifyAllSevenCategoriesByMimeAndExtension() {
        assertThat(FileCategoryClassifier.classify("application/pdf", "report.pdf")).isEqualTo(FileCategory.DOCUMENT);
        assertThat(FileCategoryClassifier.classify("image/png", "avatar.png")).isEqualTo(FileCategory.IMAGE);
        assertThat(FileCategoryClassifier.classify("video/mp4", "clip.mp4")).isEqualTo(FileCategory.VIDEO);
        assertThat(FileCategoryClassifier.classify("audio/mpeg", "song.mp3")).isEqualTo(FileCategory.AUDIO);
        assertThat(FileCategoryClassifier.classify("application/zip", "bundle.zip")).isEqualTo(FileCategory.ARCHIVE);
        assertThat(FileCategoryClassifier.classify("text/x-java-source", "Main.java")).isEqualTo(FileCategory.CODE);
        assertThat(FileCategoryClassifier.classify("application/x-unknown", "data.bin")).isEqualTo(FileCategory.OTHER);
        assertThat(FileCategoryClassifier.classify("image/svg+xml", "icon.svg")).isEqualTo(FileCategory.IMAGE);
        assertThat(FileCategoryClassifier.classify("application/json", "config.json")).isEqualTo(FileCategory.CODE);
        assertThat(FileCategoryClassifier.classify("text/markdown", "README.md")).isEqualTo(FileCategory.DOCUMENT);
    }

    /** 验证 MIME 参数剥离与大小写归一化 */
    @Test
    void shouldStripMimeParametersAndNormalizeCase() {
        assertThat(FileCategoryClassifier.classify("Application/PDF; charset=UTF-8", "spec"))
            .isEqualTo(FileCategory.DOCUMENT);
        assertThat(FileCategoryClassifier.classify(" IMAGE/JPEG ; quality=90", "photo"))
            .isEqualTo(FileCategory.IMAGE);
        assertThat(FileCategoryClassifier.classifyByMimeAndExtension("Text/X-Python; charset=utf-8", "PY"))
            .isEqualTo(FileCategory.CODE);
    }

    /** 验证 application/octet-stream 回退扩展名、多点文件名与隐藏文件处理 */
    @Test
    void shouldFallbackToExtensionForOctetStreamAndHandleSpecialFileNames() {
        assertThat(FileCategoryClassifier.classify("application/octet-stream", "archive.tar.gz"))
            .isEqualTo(FileCategory.ARCHIVE);
        assertThat(FileCategoryClassifier.classify("application/octet-stream", "photo.final.JPG"))
            .isEqualTo(FileCategory.IMAGE);
        assertThat(FileCategoryClassifier.classify("application/octet-stream", "Main.JAVA"))
            .isEqualTo(FileCategory.CODE);
        assertThat(FileCategoryClassifier.classify("application/octet-stream", ".gitignore"))
            .isEqualTo(FileCategory.OTHER);
        assertThat(FileCategoryClassifier.classify("application/octet-stream", "noextension"))
            .isEqualTo(FileCategory.OTHER);
        assertThat(FileCategoryClassifier.classify("application/octet-stream", "trailing."))
            .isEqualTo(FileCategory.OTHER);
        assertThat(FileCategoryClassifier.extractExtension(".gitignore")).isEmpty();
        assertThat(FileCategoryClassifier.extractExtension("archive.tar.gz")).isEqualTo("gz");
        assertThat(FileCategoryClassifier.extractExtension("trailing.")).isEmpty();
    }

    /** 验证未知 MIME 与缺失输入兜底：优先回退扩展名，仍无法识别时归入 OTHER */
    @Test
    void shouldFallbackSafelyForUnknownMimeAndMissingInputs() {
        assertThat(FileCategoryClassifier.classify("application/x-custom", "report.pdf"))
            .isEqualTo(FileCategory.DOCUMENT);
        assertThat(FileCategoryClassifier.classify("application/x-custom", "payload.unknown"))
            .isEqualTo(FileCategory.OTHER);
        assertThat(FileCategoryClassifier.classify(null, "backup.7z")).isEqualTo(FileCategory.ARCHIVE);
        assertThat(FileCategoryClassifier.classify("", "movie.MP4")).isEqualTo(FileCategory.VIDEO);
        assertThat(FileCategoryClassifier.classify(null, null)).isEqualTo(FileCategory.OTHER);
        assertThat(FileCategoryClassifier.classifyByMimeAndExtension("application/octet-stream", ".PNG"))
            .isEqualTo(FileCategory.IMAGE);
        assertThat(FileCategoryClassifier.classifyByMimeAndExtension("application/octet-stream", ""))
            .isEqualTo(FileCategory.OTHER);
        assertThat(FileCategoryClassifier.classify("application/x-zip-compressed", "noext"))
            .isEqualTo(FileCategory.ARCHIVE);
        assertThat(FileCategoryClassifier.normalizeExtension(".PDF")).isEqualTo("pdf");
        assertThat(FileCategoryClassifier.normalizeExtension(" . ")).isEmpty();
        assertThat(FileCategoryClassifier.normalizeExtension(null)).isEmpty();
        assertThat(FileCategoryClassifier.normalizeExtension("")).isEmpty();
        assertThat(FileCategoryClassifier.normalizeExtension(" tar.gz ")).isEqualTo("tar.gz");
    }
}
