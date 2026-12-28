package com.multiclouddrive.vfs.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 统一文件双哈希（{@code quick_hash} 与全量 {@code sha256}）规范与流式计算工具类
 *
 * <p>双哈希规则（供上传链路与后续三级漏斗查重 L2/L3 复用）：
 * <ul>
 *     <li>{@code sha256}：全量字节的小写 64 位十六进制 SHA-256 摘要；</li>
 *     <li>{@code quick_hash}：当 {@code fileSize <= 8192} 时，计算
 *     {@code SHA-256(fullBytes || bigEndian8Bytes(fileSize))}；当 {@code fileSize > 8192} 时，计算
 *     {@code SHA-256(head4096 || tail4096 || bigEndian8Bytes(fileSize))}。</li>
 * </ul>
 */
public final class FileHashSupport {

    /**
     * 摘要算法名称
     */
    public static final String SHA256_ALGORITHM = "SHA-256";

    /**
     * {@code quick_hash} 全量读取阈值（8 KB）
     */
    public static final int QUICK_HASH_FULL_THRESHOLD_BYTES = 8 * 1024;

    /**
     * {@code quick_hash} 大文件首尾采样分段大小（4 KB）
     */
    public static final int QUICK_HASH_SEGMENT_BYTES = 4 * 1024;

    /**
     * 默认流式摘要读取缓冲区大小（64 KB）
     */
    public static final int DEFAULT_STREAM_BUFFER_SIZE = 64 * 1024;

    /**
     * 小写十六进制编码器
     */
    private static final HexFormat HEX_FORMAT = HexFormat.of();

    /**
     * 零字节长度常量
     */
    private static final long ZERO_BYTES = 0L;

    /**
     * 输入流读取结束标识
     */
    private static final int EOF = -1;

    /**
     * 64 位大端整数编码字节长度
     */
    private static final int LONG_BYTE_SIZE = Long.BYTES;

    /**
     * 工具类私有构造器，禁止实例化
     */
    private FileHashSupport() {
    }

    /**
     * 创建新的 {@code SHA-256} 消息摘要实例
     *
     * @return 初始状态的 {@code SHA-256} {@link MessageDigest}
     * @throws IllegalStateException 当前运行环境缺失 {@code SHA-256} 算法实现时抛出
     */
    public static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance(SHA256_ALGORITHM);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("运行环境不支持摘要算法: " + SHA256_ALGORITHM, ex);
        }
    }

    /**
     * 将摘要字节数组编码为小写十六进制字符串
     *
     * @param digest 原始摘要字节数组
     * @return 小写十六进制摘要字符串
     */
    public static String toLowerHex(byte[] digest) {
        Objects.requireNonNull(digest, "摘要字节数组不能为空");
        return HEX_FORMAT.formatHex(digest);
    }

    /**
     * 将非负文件长度编码为 8 字节大端序数组
     *
     * @param fileSize 文件总字节数，必须大于等于 0
     * @return 8 字节大端序表示
     * @throws IllegalArgumentException {@code fileSize} 为负数时抛出
     */
    public static byte[] encodeFileSizeBigEndian(long fileSize) {
        if (fileSize < ZERO_BYTES) {
            throw new IllegalArgumentException("文件长度不能为负数");
        }
        return ByteBuffer.allocate(LONG_BYTE_SIZE).putLong(fileSize).array();
    }

    /**
     * 为不超过 8 KB 的小文件计算 {@code quick_hash}
     *
     * @param fullBytes 文件全部字节内容
     * @return 64 位小写十六进制 {@code quick_hash}
     * @throws IllegalArgumentException 输入为空或超过 8 KB 阈值时抛出
     */
    public static String computeQuickHashForSmallFile(byte[] fullBytes) {
        Objects.requireNonNull(fullBytes, "小文件字节数组不能为空");
        return computeQuickHashForSmallFile(fullBytes, fullBytes.length, fullBytes.length);
    }

    /**
     * 基于缓冲前缀区间为不超过 8 KB 的小文件计算 {@code quick_hash}
     *
     * @param fullBytes 持有文件完整内容的字节数组
     * @param length    有效字节长度
     * @param fileSize  声明文件总大小，必须与 {@code length} 一致且不超过 {@value #QUICK_HASH_FULL_THRESHOLD_BYTES}
     * @return 64 位小写十六进制 {@code quick_hash}
     * @throws IllegalArgumentException 参数越界、长度不一致或超过 8 KB 阈值时抛出
     */
    public static String computeQuickHashForSmallFile(byte[] fullBytes, int length, long fileSize) {
        Objects.requireNonNull(fullBytes, "小文件字节数组不能为空");
        if (length < 0 || length > fullBytes.length) {
            throw new IllegalArgumentException("小文件有效长度越界");
        }
        if (fileSize < ZERO_BYTES || fileSize > QUICK_HASH_FULL_THRESHOLD_BYTES || fileSize != length) {
            throw new IllegalArgumentException("小文件大小必须与有效长度一致且不超过 8192 字节");
        }
        MessageDigest digest = newSha256Digest();
        if (length > 0) {
            digest.update(fullBytes, 0, length);
        }
        digest.update(encodeFileSizeBigEndian(fileSize));
        return toLowerHex(digest.digest());
    }

    /**
     * 基于首尾各 4 KB 分段与总字节长度计算 {@code quick_hash}
     *
     * @param head4096 文件头部 4096 字节
     * @param tail4096 文件尾部 4096 字节
     * @param fileSize 文件总字节数，必须大于等于 {@value #QUICK_HASH_FULL_THRESHOLD_BYTES}
     * @return 64 位小写十六进制 {@code quick_hash}
     * @throws IllegalArgumentException 分段长度不等于 4096 或 {@code fileSize} 小于 8192 时抛出
     */
    public static String computeQuickHashFromSegments(byte[] head4096, byte[] tail4096, long fileSize) {
        Objects.requireNonNull(head4096, "头部 4 KB 分段不能为空");
        Objects.requireNonNull(tail4096, "尾部 4 KB 分段不能为空");
        if (head4096.length != QUICK_HASH_SEGMENT_BYTES || tail4096.length != QUICK_HASH_SEGMENT_BYTES) {
            throw new IllegalArgumentException("首尾分段长度必须均等于 4096 字节");
        }
        if (fileSize < QUICK_HASH_FULL_THRESHOLD_BYTES) {
            throw new IllegalArgumentException("分段快哈希要求文件大小至少为 8192 字节");
        }
        MessageDigest digest = newSha256Digest();
        digest.update(head4096);
        digest.update(tail4096);
        digest.update(encodeFileSizeBigEndian(fileSize));
        return toLowerHex(digest.digest());
    }

    /**
     * 根据完整内存字节数组自动按 8 KB 阈值计算 {@code quick_hash}
     *
     * @param data 文件完整字节内容
     * @return 64 位小写十六进制 {@code quick_hash}
     */
    public static String computeQuickHashFromBytes(byte[] data) {
        Objects.requireNonNull(data, "字节数组不能为空");
        if (data.length <= QUICK_HASH_FULL_THRESHOLD_BYTES) {
            return computeQuickHashForSmallFile(data);
        }
        byte[] head = new byte[QUICK_HASH_SEGMENT_BYTES];
        byte[] tail = new byte[QUICK_HASH_SEGMENT_BYTES];
        System.arraycopy(data, 0, head, 0, QUICK_HASH_SEGMENT_BYTES);
        System.arraycopy(data, data.length - QUICK_HASH_SEGMENT_BYTES, tail, 0, QUICK_HASH_SEGMENT_BYTES);
        return computeQuickHashFromSegments(head, tail, data.length);
    }

    /**
     * 单遍流式消费输入流并同时计算字节数、{@code quick_hash} 与全量 {@code sha256}
     *
     * <p>本方法不会关闭调用方传入的 {@code inputStream}，请由调用方使用 {@code try-with-resources} 管理资源生命周期。
     *
     * @param inputStream 待读取的输入流
     * @return 包含读取字节数与双哈希结果的不可变对象
     * @throws IOException 读取输入流发生 I/O 错误时抛出
     */
    public static FileHashResult computeDualHash(InputStream inputStream) throws IOException {
        Objects.requireNonNull(inputStream, "输入流不能为空");
        HashingUploadInputStream hashingStream = new HashingUploadInputStream(inputStream);
        byte[] buffer = new byte[DEFAULT_STREAM_BUFFER_SIZE];
        while (hashingStream.read(buffer) != EOF) {
            // 仅驱动输入流消费以完成单遍摘要计算
        }
        return hashingStream.finish();
    }

    /**
     * 按固定 64 KB 缓冲区流式计算输入流的全量 {@code SHA-256} 摘要
     *
     * <p>本方法不会关闭调用方传入的 {@code inputStream}，请由调用方使用 {@code try-with-resources} 管理资源生命周期。
     *
     * @param inputStream 待读取的输入流
     * @return 64 位小写十六进制全量 {@code SHA-256} 摘要
     * @throws IOException 读取输入流发生 I/O 错误时抛出
     */
    public static String computeFullSha256(InputStream inputStream) throws IOException {
        Objects.requireNonNull(inputStream, "输入流不能为空");
        MessageDigest digest = newSha256Digest();
        byte[] buffer = new byte[DEFAULT_STREAM_BUFFER_SIZE];
        int read;
        while ((read = inputStream.read(buffer)) != EOF) {
            if (read > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return toLowerHex(digest.digest());
    }

    /**
     * 直接基于头部缓冲与尾部 4 KB 环形缓冲计算大文件 {@code quick_hash}，避免额外分段拷贝
     *
     * @param headBuffer     至少包含前 4096 字节的头部缓冲区
     * @param tailRingBuffer 恰好 4096 字节的尾部环形缓冲区
     * @param tailStart      尾部环形缓冲中最早字节的起始下标（范围 {@code [0, 4096)}）
     * @param fileSize       文件总字节数，必须大于 {@value #QUICK_HASH_FULL_THRESHOLD_BYTES}
     * @return 64 位小写十六进制 {@code quick_hash}
     */
    static String computeQuickHashFromHeadAndRing(
        byte[] headBuffer,
        byte[] tailRingBuffer,
        int tailStart,
        long fileSize
    ) {
        Objects.requireNonNull(headBuffer, "头部缓冲区不能为空");
        Objects.requireNonNull(tailRingBuffer, "尾部环形缓冲区不能为空");
        if (headBuffer.length < QUICK_HASH_SEGMENT_BYTES || tailRingBuffer.length != QUICK_HASH_SEGMENT_BYTES) {
            throw new IllegalArgumentException("头部缓冲至少为 4096 字节且尾部环形缓冲必须等于 4096 字节");
        }
        if (tailStart < 0 || tailStart >= QUICK_HASH_SEGMENT_BYTES) {
            throw new IllegalArgumentException("尾部环形缓冲起始下标越界");
        }
        if (fileSize <= QUICK_HASH_FULL_THRESHOLD_BYTES) {
            throw new IllegalArgumentException("环形缓冲快哈希仅适用于大于 8192 字节的文件");
        }
        MessageDigest digest = newSha256Digest();
        digest.update(headBuffer, 0, QUICK_HASH_SEGMENT_BYTES);
        digest.update(tailRingBuffer, tailStart, QUICK_HASH_SEGMENT_BYTES - tailStart);
        if (tailStart > 0) {
            digest.update(tailRingBuffer, 0, tailStart);
        }
        digest.update(encodeFileSizeBigEndian(fileSize));
        return toLowerHex(digest.digest());
    }

    /**
     * 单遍流式双哈希结算结果
     *
     * @param bytesRead 实际流式读取的总字节数
     * @param quickHash 64 位小写十六进制分段快速预哈希
     * @param sha256    64 位小写十六进制全量 SHA-256 哈希
     */
    public record FileHashResult(long bytesRead, String quickHash, String sha256) {

        /**
         * 紧凑构造器，校验字节数非负与双哈希非空
         */
        public FileHashResult {
            if (bytesRead < ZERO_BYTES) {
                throw new IllegalArgumentException("读取字节数不能为负数");
            }
            if (quickHash == null || quickHash.isBlank()) {
                throw new IllegalArgumentException("quickHash 不能为空");
            }
            if (sha256 == null || sha256.isBlank()) {
                throw new IllegalArgumentException("sha256 不能为空");
            }
        }
    }
}
