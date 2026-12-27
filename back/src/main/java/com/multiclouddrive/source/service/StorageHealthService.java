package com.multiclouddrive.source.service;

import com.multiclouddrive.source.dto.StorageProbeResponse;
import com.multiclouddrive.source.dto.StorageSourceSaveRequest;
import com.multiclouddrive.source.entity.StorageHealthLog;

import java.util.List;

/**
 * 存储源连通性预检、健康探活状态机与采样日志服务接口
 */
public interface StorageHealthService {

    /**
     * 对尚未落库的存储源表单执行连通性与容量预检
     *
     * @param request          待测连接参数
     * @param existingSourceId 编辑态已有存储源 ID，新建预检时可为 {@code null}
     * @return 本次预检结果
     * @throws com.multiclouddrive.common.exception.BusinessException 参数非法（400）或关联存储源不存在（404）时抛出
     */
    StorageProbeResponse testConnection(StorageSourceSaveRequest request, Long existingSourceId);

    /**
     * 对已保存的存储源执行一次手动健康探活，并按状态机更新状态、延迟、容量与采样日志
     *
     * @param sourceId 存储源主键 ID
     * @return 探活结果与最新聚合健康状态
     * @throws com.multiclouddrive.common.exception.BusinessException ID 非法（400）、不存在（404）、已停用或并发变更（409）时抛出
     */
    StorageProbeResponse probeSource(Long sourceId);

    /**
     * 巡检全部非停用状态的存储源，单源异常相互隔离
     *
     * @return 本轮实际完成探活并成功落库的存储源数量
     */
    int probeAllEnabledSources();

    /**
     * 按采样时间倒序查询指定存储源最近的健康采样记录
     *
     * @param sourceId 存储源主键 ID
     * @param limit    查询条数，为空时采用默认配置并受最大上限约束
     * @return 最近的健康采样记录列表
     * @throws com.multiclouddrive.common.exception.BusinessException ID 或条数非法（400）、存储源不存在（404）时抛出
     */
    List<StorageHealthLog> listRecentLogs(Long sourceId, Integer limit);
}
