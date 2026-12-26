package com.multiclouddrive.storage.adapter;

import com.multiclouddrive.config.StorageProperties;
import com.multiclouddrive.storage.StorageAdapter;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import com.multiclouddrive.storage.support.BoundedChannelInputStream;
import com.multiclouddrive.storage.support.StoragePathUtils;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileStore;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;

/**
 * 基于 Java NIO.2 的本地磁盘存储适配器实现
 * <br>
 * 强制执行基准目录路径沙箱防穿越校验（拦截 {@code ../}、盘符前缀、符号链接与 NTFS 目录联接逃逸），
 * 并通过同目录临时文件写入后原子替换保障上传完整性
 */
@Slf4j
@Component
public class LocalStorageAdapter implements StorageAdapter {

    /**
     * 上传临时文件名前缀
     */
    private static final String TEMP_FILE_PREFIX = ".mcd-upload-";

    /**
     * 上传临时文件名后缀
     */
    private static final String TEMP_FILE_SUFFIX = ".tmp";

    /**
     * 默认 MIME 类型
     */
    private static final String DEFAULT_MIME_TYPE = "application/octet-stream";

    /**
     * 反斜杠分隔符
     */
    private static final char BACKSLASH = '\\';

    /**
     * 纳秒转毫秒换算因子
     */
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;

    /**
     * 输入流读取结束标识
     */
    private static final int EOF = -1;

    /**
     * 存储适配层基础配置属性
     */
    private final StorageProperties storageProperties;

    /**
     * 构造本地磁盘存储适配器
     *
     * @param storageProperties 存储适配层基础配置属性
     */
    public LocalStorageAdapter(StorageProperties storageProperties) {
        this.storageProperties = storageProperties;
    }

    @Override
    public boolean supports(String sourceType) {
        return sourceType != null && StorageType.LOCAL.name().equalsIgnoreCase(sourceType.trim());
    }

    @Override
    public StorageProbeResult probe(StorageConfig config) {
        long startNanos = System.nanoTime();
        try {
            Path baseDir = resolveBaseDirectory(config);
            if (!Files.exists(baseDir)) {
                return StorageProbeResult.offline(elapsedMillis(startNanos), "本地存储目录不存在");
            }
            if (!Files.isDirectory(baseDir)) {
                return StorageProbeResult.offline(elapsedMillis(startNanos), "本地存储路径不是有效目录");
            }
            if (!Files.isReadable(baseDir) || !Files.isWritable(baseDir)) {
                return StorageProbeResult.offline(elapsedMillis(startNanos), "本地存储目录缺少读写权限");
            }
            FileStore store = Files.getFileStore(baseDir.toRealPath());
            long totalBytes = Math.max(0L, store.getTotalSpace());
            long usableBytes = Math.max(0L, store.getUsableSpace());
            long usedBytes = Math.max(0L, totalBytes - usableBytes);
            long latencyMs = elapsedMillis(startNanos);
            return StorageProbeResult.reachable(
                latencyMs,
                storageProperties.getDegradedLatencyThresholdMs(),
                totalBytes,
                usedBytes,
                "本地存储目录可达"
            );
        } catch (StorageException ex) {
            return StorageProbeResult.offline(elapsedMillis(startNanos), ex.getMessage());
        } catch (IOException ex) {
            log.warn("探测本地存储目录失败: {}", ex.getMessage());
            return StorageProbeResult.offline(elapsedMillis(startNanos), "本地存储目录探测失败");
        }
    }

    @Override
    public void upload(StorageConfig config, String key, InputStream in, long size) {
        if (in == null) {
            throw StorageException.badRequest("上传输入流不能为空");
        }
        Path realRoot = requireExistingRoot(config);
        Path target = resolveSafePath(realRoot, key);
        assertNoEscapingPath(realRoot, target);
        if (isTempUploadFile(target)) {
            throw StorageException.badRequest("目标文件名命中本地存储内部临时文件保留模式");
        }

        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw StorageException.badRequest("目标路径为已有目录，不能覆盖写入文件");
        }

        Path parentDir = target.getParent();
        if (parentDir == null) {
            throw StorageException.badRequest("目标文件路径非法");
        }

        Path tempFile = null;
        try {
            Files.createDirectories(parentDir);
            assertNoEscapingPath(realRoot, parentDir);

            tempFile = Files.createTempFile(parentDir, TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX);
            byte[] buffer = new byte[storageProperties.getBufferSizeBytes()];
            try (OutputStream out = Files.newOutputStream(
                tempFile,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING
            )) {
                int readCount;
                while ((readCount = in.read(buffer)) != EOF) {
                    out.write(buffer, 0, readCount);
                }
            }
            moveTempFileIntoPlace(tempFile, target);
            tempFile = null;
        } catch (StorageException ex) {
            cleanupTempFileQuietly(tempFile);
            throw ex;
        } catch (IOException ex) {
            cleanupTempFileQuietly(tempFile);
            throw StorageException.unavailable("写入本地存储文件失败", ex);
        }
    }

    @Override
    public InputStream openStream(StorageConfig config, String key) {
        Path realRoot = requireExistingRoot(config);
        Path target = resolveSafePath(realRoot, key);
        assertNoEscapingPath(realRoot, target);
        requireRegularFile(target);
        try {
            return Files.newInputStream(target, StandardOpenOption.READ);
        } catch (IOException ex) {
            throw StorageException.unavailable("打开本地文件读取流失败", ex);
        }
    }

    @Override
    public InputStream openRangeStream(StorageConfig config, String key, long start, long end) {
        StoragePathUtils.validateRange(start, end);
        Path realRoot = requireExistingRoot(config);
        Path target = resolveSafePath(realRoot, key);
        assertNoEscapingPath(realRoot, target);
        requireRegularFile(target);

        SeekableByteChannel channel = null;
        try {
            long fileSize = Files.size(target);
            long boundedLength = StoragePathUtils.calculateBoundedRangeLength(start, end, fileSize);
            channel = Files.newByteChannel(target, StandardOpenOption.READ);
            return new BoundedChannelInputStream(channel, start, boundedLength);
        } catch (StorageException ex) {
            closeChannelQuietly(channel);
            throw ex;
        } catch (IOException ex) {
            closeChannelQuietly(channel);
            throw StorageException.unavailable("打开本地文件分片读取流失败", ex);
        }
    }

    @Override
    public void delete(StorageConfig config, String key) {
        Path realRoot = requireExistingRoot(config);
        Path target = resolveSafePath(realRoot, key);
        assertNoEscapingPath(realRoot, target);

        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw StorageException.badRequest("不允许通过文件删除接口移除目录");
        }
        try {
            Files.deleteIfExists(target);
        } catch (IOException ex) {
            throw StorageException.unavailable("删除本地存储文件失败", ex);
        }
    }

    @Override
    public List<RemoteEntry> listObjects(StorageConfig config, String prefix) {
        Path realRoot = requireExistingRoot(config);
        String normalizedPrefix = StoragePathUtils.normalizePrefix(prefix);
        Path scanRoot = resolveScanRoot(realRoot, normalizedPrefix);
        if (scanRoot == null) {
            return List.of();
        }
        if (Files.isRegularFile(scanRoot, LinkOption.NOFOLLOW_LINKS)) {
            if (isTempUploadFile(scanRoot)) {
                return List.of();
            }
            return List.of(buildRemoteEntry(realRoot, scanRoot));
        }

        List<RemoteEntry> entries = new ArrayList<>();
        try {
            Files.walkFileTree(scanRoot, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                @NotNull
                @Override
                public FileVisitResult preVisitDirectory(@NotNull Path dir, @NotNull BasicFileAttributes attrs) {
                    if (!dir.equals(realRoot) && isUnsafeEntry(realRoot, dir, attrs)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @NotNull
                @Override
                public FileVisitResult visitFile(@NotNull Path file, @NotNull BasicFileAttributes attrs) {
                    if (!attrs.isRegularFile() || isUnsafeEntry(realRoot, file, attrs) || isTempUploadFile(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String relativeKey = toRelativeObjectKey(realRoot, file);
                    if (matchesPrefix(relativeKey, normalizedPrefix)) {
                        entries.add(buildRemoteEntry(relativeKey, file, attrs));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            throw StorageException.unavailable("遍历本地存储目录失败", ex);
        }
        entries.sort(Comparator.comparing(RemoteEntry::objectKey));
        return entries;
    }

    private Path resolveBaseDirectory(StorageConfig config) {
        if (config == null || config.getBasePath() == null || config.getBasePath().isBlank()) {
            throw StorageException.badRequest("本地存储源基准目录不能为空");
        }
        try {
            return Path.of(config.getBasePath().trim()).toAbsolutePath().normalize();
        } catch (InvalidPathException ex) {
            throw StorageException.badRequest("本地存储源基准目录路径格式非法");
        }
    }

    private Path requireExistingRoot(StorageConfig config) {
        Path baseDir = resolveBaseDirectory(config);
        if (!Files.exists(baseDir) || !Files.isDirectory(baseDir) || !Files.isReadable(baseDir)) {
            throw StorageException.unavailable("本地存储源基准目录不存在或不可读取");
        }
        try {
            return baseDir.toRealPath();
        } catch (IOException ex) {
            throw StorageException.unavailable("解析本地存储源基准目录失败", ex);
        }
    }

    private Path resolveSafePath(Path realRoot, String rawKey) {
        String normalizedKey = StoragePathUtils.normalizeRelativeKey(rawKey);
        Path target = realRoot.resolve(normalizedKey).normalize();
        if (!target.startsWith(realRoot) || target.equals(realRoot)) {
            throw StorageException.badRequest("目标路径超出本地存储沙箱范围");
        }
        return target;
    }

    private void assertNoEscapingPath(Path realRoot, Path target) {
        Path relative = realRoot.relativize(target);
        Path cursor = realRoot;
        for (Path segment : relative) {
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) {
                throw StorageException.badRequest("拒绝访问符号链接路径");
            }
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                if (isEscapingRealPath(realRoot, cursor)) {
                    throw StorageException.badRequest("目标路径指向本地存储沙箱外部");
                }
            }
        }
    }

    private Path resolveScanRoot(Path realRoot, String normalizedPrefix) {
        if (normalizedPrefix.isEmpty()) {
            return realRoot;
        }
        Path candidate = realRoot.resolve(normalizedPrefix).normalize();
        if (!candidate.startsWith(realRoot)) {
            throw StorageException.badRequest("扫描前缀超出本地存储沙箱范围");
        }
        assertNoEscapingPath(realRoot, candidate);
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            return candidate;
        }
        Path parent = candidate.getParent();
        if (parent != null && parent.startsWith(realRoot) && Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            return parent;
        }
        return null;
    }

    private void requireRegularFile(Path target) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw StorageException.notFound("目标文件不存在");
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw StorageException.badRequest("目标路径不是普通文件");
        }
    }

    private boolean isUnsafeEntry(Path realRoot, Path entry, BasicFileAttributes attrs) {
        return attrs.isSymbolicLink()
            || attrs.isOther()
            || Files.isSymbolicLink(entry)
            || isEscapingRealPath(realRoot, entry);
    }

    private boolean isEscapingRealPath(Path realRoot, Path entry) {
        try {
            return !entry.toRealPath().startsWith(realRoot);
        } catch (IOException ex) {
            log.warn("校验本地路径真实位置失败，已跳过该条目: {}", ex.getMessage());
            return true;
        }
    }

    private boolean isTempUploadFile(Path file) {
        Path fileName = file.getFileName();
        if (fileName == null) {
            return false;
        }
        String name = fileName.toString();
        return name.startsWith(TEMP_FILE_PREFIX) && name.endsWith(TEMP_FILE_SUFFIX);
    }

    private boolean matchesPrefix(String relativeKey, String normalizedPrefix) {
        return normalizedPrefix.isEmpty() || relativeKey.startsWith(normalizedPrefix);
    }

    private String toRelativeObjectKey(Path realRoot, Path file) {
        return realRoot.relativize(file).toString().replace(BACKSLASH, '/');
    }

    private RemoteEntry buildRemoteEntry(Path realRoot, Path file) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return buildRemoteEntry(toRelativeObjectKey(realRoot, file), file, attrs);
        } catch (IOException ex) {
            throw StorageException.unavailable("读取本地文件元数据失败", ex);
        }
    }

    private RemoteEntry buildRemoteEntry(String relativeKey, Path file, BasicFileAttributes attrs) {
        String mimeType = detectMimeType(file);
        Instant lastModified = attrs.lastModifiedTime() != null ? attrs.lastModifiedTime().toInstant() : null;
        return new RemoteEntry(relativeKey, attrs.size(), lastModified, mimeType, null);
    }

    private String detectMimeType(Path file) {
        try {
            String probed = Files.probeContentType(file);
            return (probed == null || probed.isBlank()) ? DEFAULT_MIME_TYPE : probed;
        } catch (IOException ex) {
            return DEFAULT_MIME_TYPE;
        }
    }

    private void moveTempFileIntoPlace(Path tempFile, Path target) throws IOException {
        try {
            Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void cleanupTempFileQuietly(Path tempFile) {
        if (tempFile == null) {
            return;
        }
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException ex) {
            log.warn("清理本地上传临时文件失败: {}", ex.getMessage());
        }
    }

    private void closeChannelQuietly(SeekableByteChannel channel) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (IOException ex) {
            log.warn("关闭本地文件字节通道失败: {}", ex.getMessage());
        }
    }

    private long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND);
    }
}
