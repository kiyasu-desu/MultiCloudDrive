package com.multiclouddrive.source.service;

import com.multiclouddrive.source.dto.StorageSourceResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.storage.model.StorageConfig;

import java.util.List;

/**
 * 异构存储源配置管理服务接口
 */
public interface StorageSourceService {

    /**
     * 查询全部异构存储源脱敏列表（按优先级权重降序、ID 升序排列）
     *
     * @return 脱敏后的存储源列表
     */
    List<StorageSourceResponse> listSources();

    /**
     * 根据主键 ID 查询单个存储源脱敏详情
     *
     * @param id 存储源主键 ID
     * @return 脱敏后的存储源详情
     * @throws com.multiclouddrive.common.exception.BusinessException ID 非法（400）或存储源不存在（404）时抛出
     */
    StorageSourceResponse getSource(Long id);

    /**
     * 新增异构存储源并对敏感连接配置执行 AES-256-GCM 密文落库
     *
     * @param request 存储源新增请求参数
     * @return 创建成功后的脱敏存储源详情
     * @throws com.multiclouddrive.common.exception.BusinessException 参数非法（400）或名称重复（409）时抛出
     */
    StorageSourceResponse createSource(StorageSourceSaveRequest request);

    /**
     * 更新指定存储源配置，支持留空敏感字段以保留原已加密凭据
     *
     * @param id      存储源主键 ID
     * @param request 存储源更新请求参数
     * @return 更新后的脱敏存储源详情
     * @throws com.multiclouddrive.common.exception.BusinessException ID 或参数非法（400）、不存在（404）、名称或位置冲突（409）时抛出
     */
    StorageSourceResponse updateSource(Long id, StorageSourceSaveRequest request);

    /**
     * 切换存储源启用/停用状态
     *
     * @param id      存储源主键 ID
     * @param enabled {@code true} 表示启用，{@code false} 表示人工停用
     * @return 更新后的脱敏存储源详情
     * @throws com.multiclouddrive.common.exception.BusinessException ID 非法（400）或存储源不存在（404）时抛出
     */
    StorageSourceResponse updateEnabledStatus(Long id, boolean enabled);

    /**
     * 安全删除存储源；若仍存在已纳管的物理文件对象则拒绝删除
     *
     * @param id 存储源主键 ID
     * @throws com.multiclouddrive.common.exception.BusinessException ID 非法（400）、不存在（404）或仍存在关联文件（409）时抛出
     */
    void deleteSource(Long id);

    /**
     * 读取并解密指定存储源的完整运行时配置
     *
     * @param id 存储源主键 ID
     * @return 解密还原后的 {@link StorageConfig}
     * @throws com.multiclouddrive.common.exception.BusinessException ID 非法（400）或存储源不存在（404）时抛出
     */
    StorageConfig loadDecryptedConfig(Long id);

    /**
     * 校验并构建用于保存前连通性预检的运行时配置
     *
     * <p>当 {@code existingSourceId} 非空时，加载已有存储源并按更新语义复用未填写的敏感凭据；
     * 返回配置中的 {@code sourceId} 始终置为 {@code null}，避免未保存测试污染客户端缓存
     *
     * @param request          待校验的连接参数请求
     * @param existingSourceId 编辑态已有存储源 ID，新建预检时可为 {@code null}
     * @return 校验后的临时运行时 {@link StorageConfig}
     * @throws com.multiclouddrive.common.exception.BusinessException 参数非法（400）或已有存储源不存在（404）时抛出
     */
    StorageConfig resolveValidatedConfig(StorageSourceSaveRequest request, Long existingSourceId);
}
