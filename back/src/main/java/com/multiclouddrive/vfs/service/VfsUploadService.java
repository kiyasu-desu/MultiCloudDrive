package com.multiclouddrive.vfs.service;

import com.multiclouddrive.vfs.dto.VfsUploadResponse;
import org.springframework.web.multipart.MultipartFile;

/**
 * VFS 智能路由流式上传服务接口
 */
public interface VfsUploadService {

    /**
     * 按智能自动路由或显式指定存储源执行流式上传、单遍双哈希与短事务元数据入库
     *
     * <p>支持合法 {@code 0} 字节文件上传；物理写入与摘要计算在数据库事务之外执行，
     * 任何入库失败均会使用上传时配置快照触发物理对象补偿删除，确保无孤儿文件残留。
     *
     * @param parentId        目标父目录 ID（为空表示逻辑根目录 {@code 0}）
     * @param file            待上传的 multipart 文件分片
     * @param storageSourceId 可选的显式存储源 ID（为空时启用智能自动路由）
     * @return 脱敏后的新节点信息与路由决策摘要
     * @throws com.multiclouddrive.common.exception.BusinessException 参数非法、目录失效、重名冲突、无可用源或存储不可达时抛出
     */
    VfsUploadResponse uploadFile(Long parentId, MultipartFile file, Long storageSourceId);
}
