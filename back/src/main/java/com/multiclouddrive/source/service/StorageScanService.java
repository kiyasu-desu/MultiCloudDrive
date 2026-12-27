package com.multiclouddrive.source.service;

import com.multiclouddrive.source.dto.StorageScanRequest;
import com.multiclouddrive.source.dto.StorageScanResponse;

/**
 * 异构存储源存量物理文件幂等扫描纳管服务接口
 */
public interface StorageScanService {

    /**
     * 遍历指定存储源的物理文件并按元数据幂等纳管至逻辑虚拟目录树
     *
     * <p>扫描过程仅读取远端目录元数据，不下载文件内容；{@code quick_hash} 与 {@code sha256}
     * 留空待后续查重阶段按需懒计算
     *
     * @param sourceId 存储源主键 ID
     * @param request  扫描请求参数（允许为 {@code null}，此时使用全量根目录与自动重命名默认策略）
     * @return 扫描结果汇总报告
     * @throws com.multiclouddrive.common.exception.BusinessException 参数非法（400）、源或目标目录不存在（404）、
     *                                                                源停用/并发重入/配置变更（409）时抛出
     */
    StorageScanResponse scanSource(Long sourceId, StorageScanRequest request);
}
