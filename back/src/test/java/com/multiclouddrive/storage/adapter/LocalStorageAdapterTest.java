package com.multiclouddrive.storage.adapter;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.HealthStatus;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link LocalStorageAdapter} 单元测试，覆盖本地读写、Range 分片、遍历与路径沙箱防逃逸校验
 */
class LocalStorageAdapterTest {

    /**
     * 上传临时文件前缀
     */
    private static final String TEMP_FILE_PREFIX = ".mcd-upload-";

    /**
     * 上传临时文件后缀
     */
    private static final String TEMP_FILE_SUFFIX = ".tmp";

    /**
     * Range 测试文件总字节大小（10 KB）
     */
    private static final int RANGE_SAMPLE_SIZE_BYTES = 10 * 1024;

    /**
     * 字节取值模数
     */
    private static final int BYTE_MODULO = 251;

    /**
     * Range 4 KB 分片长度
     */
    private static final int FOUR_KB_BYTES = 4 * 1024;

    /**
     * JUnit 管理的隔离临时目录
     */
    @TempDir
    Path tempDir;

    /**
     * 本地沙箱根目录
     */
    private Path sandboxRoot;

    /**
     * 与沙箱同级的外部目录
     */
    private Path outsideDir;

    /**
     * 默认本地存储源配置
     */
    private StorageConfig localConfig;

    /**
     * 被测本地磁盘存储适配器
     */
    private LocalStorageAdapter adapter;

    /**
     * 初始化沙箱目录、外部目录与被测适配器
     *
     * @throws IOException 创建测试目录失败时抛出
     */
    @BeforeEach
    void setUp() throws IOException {
        sandboxRoot = Files.createDirectories(tempDir.resolve("sandbox"));
        outsideDir = Files.createDirectories(tempDir.resolve("outside"));
        localConfig = StorageConfig.builder()
            .sourceId(1L)
            .sourceType(StorageType.LOCAL)
            .basePath(sandboxRoot.toString())
            .build();
        adapter = new LocalStorageAdapter(new StorageProperties());
    }

    /**
     * 验证适配器仅支持 LOCAL 类型
     */
    @Test
    void shouldSupportOnlyLocalType() {
        assertThat(adapter.supports("LOCAL")).isTrue();
        assertThat(adapter.supports("local")).isTrue();
        assertThat(adapter.supports(StorageType.LOCAL)).isTrue();
        assertThat(adapter.supports("S3")).isFalse();
        assertThat(adapter.supports("WEBDAV")).isFalse();
        assertThat(adapter.supports((String) null)).isFalse();
        assertThat(adapter.supports((StorageType) null)).isFalse();
    }

    /**
     * 验证探活可正确识别可用目录与不可用路径
     *
     * @throws IOException 创建测试文件失败时抛出
     */
    @Test
    void shouldProbeOnlineAndOfflineDirectories() throws IOException {
        StorageProbeResult online = adapter.probe(localConfig);
        assertThat(online.reachable()).isTrue();
        assertThat(online.status()).isEqualTo(HealthStatus.ONLINE);
        assertThat(online.totalBytes()).isGreaterThan(0L);
        assertThat(online.usedBytes()).isGreaterThanOrEqualTo(0L);
        assertThat(online.latencyMs()).isGreaterThanOrEqualTo(0L);

        StorageConfig missingDirConfig = localConfig.toBuilder()
            .basePath(tempDir.resolve("missing-dir").toString())
            .build();
        StorageProbeResult missingResult = adapter.probe(missingDirConfig);
        assertThat(missingResult.reachable()).isFalse();
        assertThat(missingResult.status()).isEqualTo(HealthStatus.OFFLINE);

        Path regularFile = tempDir.resolve("not-a-dir.txt");
        Files.writeString(regularFile, "data", StandardCharsets.UTF_8);
        StorageConfig fileAsBaseConfig = localConfig.toBuilder()
            .basePath(regularFile.toString())
            .build();
        StorageProbeResult fileResult = adapter.probe(fileAsBaseConfig);
        assertThat(fileResult.reachable()).isFalse();
        assertThat(fileResult.status()).isEqualTo(HealthStatus.OFFLINE);

        StorageConfig blankConfig = localConfig.toBuilder().basePath("   ").build();
        StorageProbeResult blankResult = adapter.probe(blankConfig);
        assertThat(blankResult.reachable()).isFalse();
        assertThat(blankResult.status()).isEqualTo(HealthStatus.OFFLINE);
    }

    /**
     * 验证上传含中文、空格与 # 的深层路径可正常读取与覆盖且无临时文件残留
     *
     * @throws IOException 读取流或扫描目录失败时抛出
     */
    @Test
    void shouldUploadOverwriteAndOpenStreamWithNestedUnicodePath() throws IOException {
        String key = "课程资料/2026 报告#1.txt";
        byte[] firstContent = "初始文件内容-v1".getBytes(StandardCharsets.UTF_8);
        byte[] updatedContent = "更新后的文件内容-version-2".getBytes(StandardCharsets.UTF_8);

        adapter.upload(localConfig, key, new ByteArrayInputStream(firstContent), firstContent.length);
        try (InputStream in = adapter.openStream(localConfig, key)) {
            assertThat(in.readAllBytes()).isEqualTo(firstContent);
        }

        adapter.upload(localConfig, key, new ByteArrayInputStream(updatedContent), updatedContent.length);
        try (InputStream in = adapter.openStream(localConfig, key)) {
            assertThat(in.readAllBytes()).isEqualTo(updatedContent);
        }

        try (Stream<Path> walk = Files.walk(sandboxRoot)) {
            List<Path> tempFiles = walk
                .filter(path -> {
                    String name = path.getFileName().toString();
                    return name.startsWith(TEMP_FILE_PREFIX) && name.endsWith(TEMP_FILE_SUFFIX);
                })
                .toList();
            assertThat(tempFiles).isEmpty();
        }
    }

    /**
     * 验证上传输入流读取中途失败时抛出 STORAGE_UNAVAILABLE 且清理临时文件
     *
     * @throws IOException 扫描目录失败时抛出
     */
    @Test
    void shouldCleanupTempFileWhenUploadStreamFails() throws IOException {
        String key = "broken/upload.bin";
        try (InputStream failingStream = new InputStream() {
            private int count;

            @Override
            public int read() throws IOException {
                if (count++ >= 16) {
                    throw new IOException("simulated stream failure");
                }
                return 'A';
            }
        }) {
            assertThatThrownBy(() -> adapter.upload(localConfig, key, failingStream, -1L))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);

            assertThat(sandboxRoot.resolve(key)).doesNotExist();
            try (Stream<Path> walk = Files.walk(sandboxRoot)) {
                List<Path> tempFiles = walk
                    .filter(path -> path.getFileName().toString().endsWith(TEMP_FILE_SUFFIX))
                    .toList();
                assertThat(tempFiles).isEmpty();
            }

        }

    }

    /**
     * 验证首尾 4KB、中间区间、超尾截断与非法/不存在文件的 Range 读取行为
     *
     * @throws IOException 读取分片流失败时抛出
     */
    @Test
    void shouldReadExactRangeAndHandleRangeBoundaries() throws IOException {
        byte[] payload = new byte[RANGE_SAMPLE_SIZE_BYTES];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % BYTE_MODULO);
        }
        String key = "media/sample.bin";
        adapter.upload(localConfig, key, new ByteArrayInputStream(payload), payload.length);

        try (InputStream head = adapter.openRangeStream(localConfig, key, 0L, FOUR_KB_BYTES - 1L)) {
            assertThat(head.readAllBytes()).isEqualTo(Arrays.copyOfRange(payload, 0, FOUR_KB_BYTES));
        }

        int tailStart = RANGE_SAMPLE_SIZE_BYTES - FOUR_KB_BYTES;
        try (InputStream tail = adapter.openRangeStream(localConfig, key, tailStart, RANGE_SAMPLE_SIZE_BYTES - 1L)) {
            assertThat(tail.readAllBytes()).isEqualTo(Arrays.copyOfRange(payload, tailStart, RANGE_SAMPLE_SIZE_BYTES));
        }

        try (InputStream middle = adapter.openRangeStream(localConfig, key, 100L, 199L)) {
            assertThat(middle.readAllBytes()).isEqualTo(Arrays.copyOfRange(payload, 100, 200));
        }

        try (InputStream clamped = adapter.openRangeStream(localConfig, key, 10_000L, 99_999L)) {
            assertThat(clamped.readAllBytes()).isEqualTo(Arrays.copyOfRange(payload, 10_000, RANGE_SAMPLE_SIZE_BYTES));
        }


        assertThatThrownBy(() -> adapter.openRangeStream(localConfig, key, -1L, 10L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.openRangeStream(localConfig, key, 50L, 10L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.openRangeStream(localConfig, key, RANGE_SAMPLE_SIZE_BYTES, RANGE_SAMPLE_SIZE_BYTES + 10L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        String emptyKey = "media/empty.bin";
        adapter.upload(localConfig, emptyKey, new ByteArrayInputStream(new byte[0]), 0L);
        assertThatThrownBy(() -> adapter.openRangeStream(localConfig, emptyKey, 0L, 0L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> adapter.openRangeStream(localConfig, "media/not-exists.bin", 0L, 10L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.NOT_FOUND);
    }

    /**
     * 验证删除文件具备幂等性且拒绝直接删除目录
     *
     * @throws IOException 创建测试目录失败时抛出
     */
    @Test
    void shouldDeleteFileIdempotentlyAndRejectDirectoryDelete() throws IOException {
        String key = "cleanup/target.txt";
        byte[] content = "to-delete".getBytes(StandardCharsets.UTF_8);
        adapter.upload(localConfig, key, new ByteArrayInputStream(content), content.length);

        adapter.delete(localConfig, key);
        assertThat(sandboxRoot.resolve(key)).doesNotExist();

        adapter.delete(localConfig, key);

        Files.createDirectories(sandboxRoot.resolve("cleanup/subdir"));
        assertThatThrownBy(() -> adapter.delete(localConfig, "cleanup/subdir"))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证递归列举按规范对象键升序返回、支持目录/键前缀过滤并跳过上传临时文件
     *
     * @throws IOException 写入测试临时文件失败时抛出
     */
    @Test
    void shouldListObjectsRecursivelyWithPrefixAndSkipTempFiles() throws IOException {
        byte[] alpha = "alpha".getBytes(StandardCharsets.UTF_8);
        byte[] report = "report-body".getBytes(StandardCharsets.UTF_8);
        byte[] readme = "readme-data".getBytes(StandardCharsets.UTF_8);

        adapter.upload(localConfig, "root.txt", new ByteArrayInputStream(alpha), alpha.length);
        adapter.upload(localConfig, "docs/report-1.txt", new ByteArrayInputStream(report), report.length);
        adapter.upload(localConfig, "docs/nested/readme.md", new ByteArrayInputStream(readme), readme.length);
        Files.writeString(sandboxRoot.resolve("docs/.mcd-upload-orphan.tmp"), "partial", StandardCharsets.UTF_8);

        List<RemoteEntry> allFromEmpty = adapter.listObjects(localConfig, "");
        List<RemoteEntry> allFromSlash = adapter.listObjects(localConfig, "/");
        assertThat(allFromEmpty)
            .extracting(RemoteEntry::objectKey)
            .containsExactly("docs/nested/readme.md", "docs/report-1.txt", "root.txt");
        assertThat(allFromSlash).isEqualTo(allFromEmpty);

        RemoteEntry reportEntry = allFromEmpty.stream()
            .filter(entry -> "docs/report-1.txt".equals(entry.objectKey()))
            .findFirst()
            .orElseThrow();
        assertThat(reportEntry.fileSize()).isEqualTo(report.length);
        assertThat(reportEntry.lastModified()).isNotNull();
        assertThat(reportEntry.mimeType()).isNotBlank();

        assertThat(adapter.listObjects(localConfig, "docs"))
            .extracting(RemoteEntry::objectKey)
            .containsExactly("docs/nested/readme.md", "docs/report-1.txt");
        assertThat(adapter.listObjects(localConfig, "docs/rep"))
            .extracting(RemoteEntry::objectKey)
            .containsExactly("docs/report-1.txt");
        assertThat(adapter.listObjects(localConfig, "not-exist")).isEmpty();
    }

    /**
     * 验证上传键名命中本地内部临时文件保留模式时被拒绝且不落盘
     */
    @Test
    void shouldRejectUploadMatchingReservedTempFilePattern() {
        String reservedKey = "docs/.mcd-upload-user.tmp";
        byte[] content = "reserved-name-payload".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> adapter.upload(localConfig, reservedKey, new ByteArrayInputStream(content), content.length))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThat(sandboxRoot.resolve(reservedKey)).doesNotExist();
    }

    /**
     * 验证拦截路径穿越、盘符/UNC 路径以及指向沙箱外部的符号链接或 NTFS 目录联接
     *
     * @throws Exception 创建外部文件或链接失败时抛出
     */
    @Test
    void shouldRejectPathTraversalAndEscapingLink() throws Exception {
        List<String> traversalKeys = List.of(
            "../outside.txt",
            "sub/../../outside.txt",
            "C:\\Windows\\win.ini",
            "\\\\server\\share\\a.txt"
        );
        byte[] sample = "x".getBytes(StandardCharsets.UTF_8);
        for (String invalidKey : traversalKeys) {
            assertThatThrownBy(() -> adapter.upload(localConfig, invalidKey, new ByteArrayInputStream(sample), sample.length))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
            assertThatThrownBy(() -> adapter.openStream(localConfig, invalidKey))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
            assertThatThrownBy(() -> adapter.openRangeStream(localConfig, invalidKey, 0L, 0L))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
            assertThatThrownBy(() -> adapter.delete(localConfig, invalidKey))
                .isInstanceOf(StorageException.class)
                .extracting(ex -> ((StorageException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        }

        Path secretOutside = outsideDir.resolve("secret.txt");
        Files.writeString(secretOutside, "outside-secret", StandardCharsets.UTF_8);

        Path linkDir = sandboxRoot.resolve("escape-link");
        createDirectoryLink(linkDir, outsideDir);

        String escapeKey = "escape-link/secret.txt";
        assertThatThrownBy(() -> adapter.openStream(localConfig, escapeKey))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.openRangeStream(localConfig, escapeKey, 0L, 5L))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.upload(localConfig, escapeKey, new ByteArrayInputStream(sample), sample.length))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> adapter.delete(localConfig, escapeKey))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThat(adapter.listObjects(localConfig, "")).isEmpty();
        assertThat(Files.readString(secretOutside, StandardCharsets.UTF_8)).isEqualTo("outside-secret");
    }

    private void createDirectoryLink(Path link, Path target) throws IOException, InterruptedException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException ex) {
            boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
            if (!isWindows) {
                throw ex;
            }
            Process process = new ProcessBuilder(
                "cmd", "/c", "mklink", "/J", link.toAbsolutePath().toString(), target.toAbsolutePath().toString()
            ).redirectErrorStream(true).start();
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                throw new IOException("创建 NTFS 目录联接失败，exitCode=" + exitCode + ", output=" + output, ex);
            }
        }
    }
}
