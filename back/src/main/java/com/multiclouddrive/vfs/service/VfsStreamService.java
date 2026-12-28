package com.multiclouddrive.vfs.service;

import com.multiclouddrive.vfs.model.VfsStreamPayload;

/**
 * VFS 流式下载与 HTTP {@code Range} 在线流式预览服务接口
 */
public interface VfsStreamService {

    /**
     * 校验节点与存储源可用性、解析可选 {@code Range} 头并打开附件下载输入流
     *
     * @param nodeId      目标虚拟文件节点 ID
     * @param rangeHeader 可选 HTTP {@code Range} 请求头
     * @return 已打开输入流的响应载荷（调用方负责在流式写回完成后关闭）
     * @throws com.multiclouddrive.common.exception.BusinessException 节点不存在/失效、目录节点、存储不可达或 {@code 416} 越界时抛出
     */
    VfsStreamPayload openDownloadStream(Long nodeId, String rangeHeader);

    /**
     * 校验节点与存储源可用性、解析可选 {@code Range} 头、执行内联 XSS 降级防护并打开预览输入流
     *
     * @param nodeId      目标虚拟文件节点 ID
     * @param rangeHeader 可选 HTTP {@code Range} 请求头
     * @return 已打开输入流的响应载荷（调用方负责在流式写回完成后关闭）
     * @throws com.multiclouddrive.common.exception.BusinessException 节点不存在/失效、目录节点、存储不可达或 {@code 416} 越界时抛出
     */
    VfsStreamPayload openPreviewStream(Long nodeId, String rangeHeader);
}
