package com.multiclouddrive.storage;

import com.multiclouddrive.common.api.ErrorCode;
import com.multiclouddrive.storage.exception.StorageException;
import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link StorageAdapterFactory} 策略路由单元测试
 */
class StorageAdapterFactoryTest {

    /**
     * 测试用本地存储适配器桩对象
     */
    private StorageAdapter localAdapter;

    /**
     * 测试用 S3 存储适配器桩对象
     */
    private StorageAdapter s3Adapter;

    /**
     * 被测策略工厂
     */
    private StorageAdapterFactory factory;

    /**
     * 注册 LOCAL 与 S3 适配器桩（故意不注册 WEBDAV）
     */
    @BeforeEach
    void setUp() {
        localAdapter = new StubStorageAdapter(StorageType.LOCAL);
        s3Adapter = new StubStorageAdapter(StorageType.S3);
        factory = new StorageAdapterFactory(List.of(localAdapter, s3Adapter));
    }

    /**
     * 验证按枚举类型与带空白/小写字符串均可路由到正确适配器
     */
    @Test
    void shouldResolveRegisteredAdaptersByEnumAndCode() {
        assertThat(factory.getAdapter(StorageType.LOCAL)).isSameAs(localAdapter);
        assertThat(factory.getAdapter(StorageType.S3)).isSameAs(s3Adapter);
        assertThat(factory.getAdapter("local")).isSameAs(localAdapter);
        assertThat(factory.getAdapter(" S3 ")).isSameAs(s3Adapter);
    }

    /**
     * 验证空值、未知类型字符串及未注册类型均抛出 BAD_REQUEST 异常
     *
     * @param invalidType 非法或不支持的存储源类型编码
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "FTP", "WEBDAV"})
    void shouldRejectUnsupportedOrUnregisteredSourceTypeCode(String invalidType) {
        assertThatThrownBy(() -> factory.getAdapter(invalidType))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 验证空枚举及未注册枚举均抛出 BAD_REQUEST 异常
     */
    @Test
    void shouldRejectNullOrUnregisteredStorageTypeEnum() {
        assertThatThrownBy(() -> factory.getAdapter((StorageType) null))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> factory.getAdapter(StorageType.WEBDAV))
            .isInstanceOf(StorageException.class)
            .extracting(ex -> ((StorageException) ex).getErrorCode())
            .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    /**
     * 最小存储适配器桩实现，仅用于策略路由测试
     *
     * @param supportedType 支持的存储源类型
     */
    private record StubStorageAdapter(StorageType supportedType) implements StorageAdapter {

        @Override
        public boolean supports(String sourceType) {
            return supportedType.name().equalsIgnoreCase(sourceType);
        }

        @Override
        public StorageProbeResult probe(StorageConfig config) {
            throw new UnsupportedOperationException("stub");
        }

        @Override
        public void upload(StorageConfig config, String key, InputStream in, long size) {
            throw new UnsupportedOperationException("stub");
        }

        @Override
        public InputStream openStream(StorageConfig config, String key) {
            throw new UnsupportedOperationException("stub");
        }

        @Override
        public InputStream openRangeStream(StorageConfig config, String key, long start, long end) {
            throw new UnsupportedOperationException("stub");
        }

        @Override
        public void delete(StorageConfig config, String key) {
            throw new UnsupportedOperationException("stub");
        }

        @Override
        public List<RemoteEntry> listObjects(StorageConfig config, String prefix) {
            throw new UnsupportedOperationException("stub");
        }
    }
}
