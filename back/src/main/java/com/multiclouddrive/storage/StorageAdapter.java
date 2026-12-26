package com.multiclouddrive.storage;

import com.multiclouddrive.storage.model.RemoteEntry;
import com.multiclouddrive.storage.model.StorageConfig;
import com.multiclouddrive.storage.model.StorageProbeResult;
import com.multiclouddrive.storage.model.StorageType;

import java.io.InputStream;
import java.util.List;

/**
 * 异构存储适配器统一策略接口，屏蔽本地磁盘、S3/MinIO 与 WebDAV 底层协议差异
 */
public interface StorageAdapter {

    /**
     * 判断当前适配器是否支持指定字符串编码的存储源类型
     *
     * @param sourceType 存储源类型编码（如 {@code LOCAL}、{@code S3}、{@code WEBDAV}）
     * @return 支持返回 {@code true}，否则返回 {@code false}
     */
    boolean supports(String sourceType);

    /**
     * 判断当前适配器是否支持指定枚举的存储源类型
     *
     * @param sourceType 存储源类型枚举
     * @return 支持返回 {@code true}，否则返回 {@code false}
     */
    default boolean supports(StorageType sourceType) {
        return sourceType != null && supports(sourceType.name());
    }

    /**
     * 探测存储源连通性、访问延迟与容量水位
     *
     * @param config 运行时存储源配置
     * @return 探活结果
     */
    StorageProbeResult probe(StorageConfig config);

    /**
     * 流式上传文件至指定相对对象键
     *
     * @param config 运行时存储源配置
     * @param key    相对对象键
     * @param in     待上传输入流（调用方负责关闭）
     * @param size   精确字节长度，未知时可传负数
     */
    void upload(StorageConfig config, String key, InputStream in, long size);

    /**
     * 打开完整文件读取流（调用方须使用 try-with-resources 关闭）
     *
     * @param config 运行时存储源配置
     * @param key    相对对象键
     * @return 文件字节输入流
     */
    InputStream openStream(StorageConfig config, String key);

    /**
     * 按闭区间 {@code [start, end]} 打开分片读取流（调用方须使用 try-with-resources 关闭）
     *
     * @param config 运行时存储源配置
     * @param key    相对对象键
     * @param start  起始字节偏移（含）
     * @param end    结束字节偏移（含），超出文件尾时由适配器安全截断至 EOF
     * @return 分片字节输入流
     */
    InputStream openRangeStream(StorageConfig config, String key, long start, long end);

    /**
     * 幂等删除指定相对对象键对应的物理文件
     *
     * @param config 运行时存储源配置
     * @param key    相对对象键
     */
    void delete(StorageConfig config, String key);

    /**
     * 递归列举指定前缀下的所有文件条目
     *
     * @param config 运行时存储源配置
     * @param prefix 相对目录前缀（为空或 {@code /} 时表示从基准根目录开始）
     * @return 文件条目列表（不包含目录占位节点）
     */
    List<RemoteEntry> listObjects(StorageConfig config, String prefix);
}
