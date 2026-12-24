/**
 * 虚拟文件系统模块（{@code /api/v1/vfs}）：维护逻辑目录树、智能写入路由上传与 HTTP Range 流式预览。
 *
 * <p>后续阶段可在此基础上扩展 {@code /dav/**} WebDAV 服务端挂载入口与 {@code /api/v1/watch/**} 本地监听自动入库。
 */
package com.multiclouddrive.vfs;
