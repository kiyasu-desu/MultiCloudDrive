package com.multiclouddrive.vfs.support;

import com.multiclouddrive.vfs.support.FileHashSupport.FileHashResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link FileHashSupport} 与 {@link HashingUploadInputStream} 单元测试
 */
class FileHashSupportTest {

    /**
     * NIST 0 字节标准 SHA-256 摘要值
     */
    private static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    /**
     * 固定伪随机种子，确保测试可重复
     */
    private static final long FIXED_RANDOM_SEED = 20261229L;

    /**
     * 小写十六进制编码格式
     */
    private static final HexFormat LOWER_HEX = HexFormat.of();

    /**
     * 64 位小写十六进制正则表达式
     */
    private static final String LOWER_HEX_64_PATTERN = "^[0-9a-f]{64}$";

    /**
     * 跨多个边界长度交叉核验双哈希与标准 {@link MessageDigest} 实现完全一致
     *
     * @param size 待测字节长度
     * @throws IOException 读取内存流异常
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 7, 4095, 4096, 4097, 8191, 8192, 8193, 12288, 16384, 65536, 131073})
    void shouldMatchReferenceDigestsAcrossBoundarySizes(int size) throws IOException {
        byte[] data = deterministicBytes(size, FIXED_RANDOM_SEED + size);
        String expectedSha256 = referenceSha256(data);
        String expectedQuickHash = referenceQuickHash(data);

        FileHashResult streamResult = FileHashSupport.computeDualHash(new ByteArrayInputStream(data));
        String bytesQuickHash = FileHashSupport.computeQuickHashFromBytes(data);
        String fullSha256 = FileHashSupport.computeFullSha256(new ByteArrayInputStream(data));

        assertThat(streamResult.bytesRead()).isEqualTo(size);
        assertThat(streamResult.sha256()).isEqualTo(expectedSha256).matches(LOWER_HEX_64_PATTERN);
        assertThat(streamResult.quickHash()).isEqualTo(expectedQuickHash).matches(LOWER_HEX_64_PATTERN);
        assertThat(bytesQuickHash).isEqualTo(expectedQuickHash);
        assertThat(fullSha256).isEqualTo(expectedSha256);

        if (size >= FileHashSupport.QUICK_HASH_FULL_THRESHOLD_BYTES) {
            byte[] head = Arrays.copyOfRange(data, 0, FileHashSupport.QUICK_HASH_SEGMENT_BYTES);
            byte[] tail = Arrays.copyOfRange(data, size - FileHashSupport.QUICK_HASH_SEGMENT_BYTES, size);
            String segmentQuickHash = FileHashSupport.computeQuickHashFromSegments(head, tail, size);
            assertThat(segmentQuickHash).isEqualTo(expectedQuickHash);
        }
    }

    /**
     * 验证逐字节读取、数组读取、带偏移读取及不规则分块短读下双哈希结果完全一致
     *
     * @param size 待测字节长度
     * @throws IOException 读取内存流异常
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 4096, 8192, 8193, 20000})
    void shouldProduceConsistentHashesAcrossReadPatterns(int size) throws IOException {
        byte[] data = deterministicBytes(size, FIXED_RANDOM_SEED ^ size);
        String expectedSha256 = referenceSha256(data);
        String expectedQuickHash = referenceQuickHash(data);

        // 1. 逐字节 read()
        try (HashingUploadInputStream singleByteStream = new HashingUploadInputStream(new ByteArrayInputStream(data))) {
            while (singleByteStream.read() != -1) {
                // 逐字节消费
            }
            assertResult(singleByteStream.finish(), size, expectedQuickHash, expectedSha256);
        }

        // 2. read(byte[]) 验证未发生双计数
        try (HashingUploadInputStream arrayStream = new HashingUploadInputStream(new ByteArrayInputStream(data))) {
            byte[] buffer = new byte[1024];
            while (arrayStream.read(buffer) != -1) {
                // 分块消费
            }
            assertResult(arrayStream.finish(), size, expectedQuickHash, expectedSha256);
        }

        // 3. read(buf, off, len) 非零偏移读取
        try (HashingUploadInputStream offsetStream = new HashingUploadInputStream(new ByteArrayInputStream(data))) {
            byte[] buffer = new byte[2053];
            while (offsetStream.read(buffer, 13, 1999) != -1) {
                // 偏移分块消费
            }
            assertResult(offsetStream.finish(), size, expectedQuickHash, expectedSha256);
        }

        // 4. 模拟波动块大小短读（覆盖 1..9000 字节，验证环形缓冲单次超 4 KB 回绕分支）
        InputStream irregularSource = new IrregularChunkInputStream(data, new Random(FIXED_RANDOM_SEED + 7L));
        try (HashingUploadInputStream irregularStream = new HashingUploadInputStream(irregularSource)) {
            byte[] buffer = new byte[9500];
            while (irregularStream.read(buffer) != -1) {
                // 波动短读消费
            }
            assertResult(irregularStream.finish(), size, expectedQuickHash, expectedSha256);
        }
    }

    /**
     * 验证 8192 / 8193 阈值边界的快哈希采样覆盖范围语义
     */
    @Test
    void shouldRespectQuickHash8192And8193ThresholdSemantics() {
        byte[] large = deterministicBytes(8193, FIXED_RANDOM_SEED);
        byte[] middleFlipped = large.clone();
        middleFlipped[4096] ^= 0x01;
        byte[] headEdgeFlipped = large.clone();
        headEdgeFlipped[4095] ^= 0x01;
        byte[] tailEdgeFlipped = large.clone();
        tailEdgeFlipped[4097] ^= 0x01;

        assertThat(FileHashSupport.computeQuickHashFromBytes(middleFlipped))
            .isEqualTo(FileHashSupport.computeQuickHashFromBytes(large));
        assertThat(referenceSha256(middleFlipped)).isNotEqualTo(referenceSha256(large));

        assertThat(FileHashSupport.computeQuickHashFromBytes(headEdgeFlipped))
            .isNotEqualTo(FileHashSupport.computeQuickHashFromBytes(large));
        assertThat(FileHashSupport.computeQuickHashFromBytes(tailEdgeFlipped))
            .isNotEqualTo(FileHashSupport.computeQuickHashFromBytes(large));

        byte[] exact8192 = deterministicBytes(8192, FIXED_RANDOM_SEED);
        byte[] exact8192Flipped = exact8192.clone();
        exact8192Flipped[4096] ^= 0x01;
        assertThat(FileHashSupport.computeQuickHashFromBytes(exact8192Flipped))
            .isNotEqualTo(FileHashSupport.computeQuickHashFromBytes(exact8192));
        assertThat(referenceSha256(exact8192Flipped)).isNotEqualTo(referenceSha256(exact8192));
    }

    /**
     * 验证 0 字节标准 NIST 向量以及零读取直接结算语义
     *
     * @throws IOException 关闭输入流异常
     */
    @Test
    void shouldMatchEmptyNistVectorAndAllowImmediateFinish() throws IOException {
        try (HashingUploadInputStream emptyStream = new HashingUploadInputStream(new ByteArrayInputStream(new byte[0]))) {
            FileHashResult result = emptyStream.finish();
            assertThat(result.bytesRead()).isZero();
            assertThat(result.sha256()).isEqualTo(EMPTY_SHA256);
            assertThat(result.quickHash()).isEqualTo(referenceQuickHash(new byte[0]));
            assertThat(emptyStream.getBytesRead()).isZero();
        }
    }

    /**
     * 验证 {@code finish()} 幂等性、结算后禁读、{@code skip()} 计入摘要以及禁止 {@code mark/reset}
     *
     * @throws IOException 读取或跳过字节异常
     */
    @Test
    void shouldEnforceStreamLifecycleAndAccountForSkippedBytes() throws IOException {
        byte[] data = deterministicBytes(10_000, FIXED_RANDOM_SEED + 99L);
        String expectedSha256 = referenceSha256(data);
        String expectedQuickHash = referenceQuickHash(data);

        try (HashingUploadInputStream stream = new HashingUploadInputStream(new ByteArrayInputStream(data))) {
            assertThat(stream.markSupported()).isFalse();
            stream.mark(64);
            assertThatThrownBy(stream::reset).isInstanceOf(IOException.class);

            long skipped = stream.skip(5_000L);
            assertThat(skipped).isEqualTo(5_000L);
            assertThat(stream.getBytesRead()).isEqualTo(5_000L);

            byte[] remaining = new byte[8192];
            int totalTail = 0;
            int read;
            while ((read = stream.read(remaining)) != -1) {
                totalTail += read;
            }
            assertThat(totalTail).isEqualTo(5_000);

            FileHashResult firstFinish = stream.finish();
            FileHashResult secondFinish = stream.finish();
            assertResult(firstFinish, 10_000L, expectedQuickHash, expectedSha256);
            assertThat(secondFinish).isEqualTo(firstFinish);

            assertThatThrownBy(stream::read).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> stream.read(remaining, 0, 16)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> stream.skip(1L)).isInstanceOf(IOException.class);
        }
    }

    /**
     * 验证各类非法入参会被清晰拦截
     */
    @Test
    void shouldRejectInvalidArguments() {
        assertThatThrownBy(() -> FileHashSupport.computeDualHash(null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> FileHashSupport.computeFullSha256(null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> FileHashSupport.encodeFileSizeBigEndian(-1L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileHashSupport.computeQuickHashForSmallFile(new byte[8193]))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileHashSupport.computeQuickHashFromSegments(new byte[4095], new byte[4096], 8192L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileHashSupport.computeQuickHashFromSegments(new byte[4096], new byte[4096], 8191L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileHashSupport.computeQuickHashFromHeadAndRing(
            new byte[4096], new byte[4096], 4096, 9000L
        )).isInstanceOf(IllegalArgumentException.class);
    }

    private void assertResult(FileHashResult actual, long expectedSize, String expectedQuickHash, String expectedSha256) {
        assertThat(actual.bytesRead()).isEqualTo(expectedSize);
        assertThat(actual.quickHash()).isEqualTo(expectedQuickHash);
        assertThat(actual.sha256()).isEqualTo(expectedSha256);
    }

    private byte[] deterministicBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private String referenceSha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return LOWER_HEX.formatHex(digest.digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String referenceQuickHash(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            if (data.length <= 8192) {
                digest.update(data);
            } else {
                digest.update(data, 0, 4096);
                digest.update(data, data.length - 4096, 4096);
            }
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(data.length).array());
            return LOWER_HEX.formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * 模拟底层网络或文件流随机短读（块大小在 {@code 1..9000} 字节间波动）的测试输入流
     */
    private static final class IrregularChunkInputStream extends InputStream {

        /**
         * 单次短读最大字节数（大于 4 KB 与 8 KB 边界）
         */
        private static final int MAX_CHUNK_SIZE = 9000;

        /**
         * 底层测试字节数据
         */
        private final byte[] data;

        /**
         * 确定性伪随机生成器
         */
        private final Random random;

        /**
         * 当前读取下标
         */
        private int position;

        private IrregularChunkInputStream(byte[] data, Random random) {
            this.data = data;
            this.random = random;
        }

        @Override
        public int read() {
            if (position >= data.length) {
                return -1;
            }
            return data[position++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (position >= data.length) {
                return -1;
            }
            int remaining = data.length - position;
            int randomCap = 1 + random.nextInt(MAX_CHUNK_SIZE);
            int toCopy = Math.min(Math.min(len, remaining), randomCap);
            System.arraycopy(data, position, b, off, toCopy);
            position += toCopy;
            return toCopy;
        }
    }
}
