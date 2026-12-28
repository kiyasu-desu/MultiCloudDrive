import type {AxiosProgressEvent} from 'axios'
import {getJson, http, patchJson, postJson} from './http'
import type {HealthStatus, StorageType} from './sources'

/**
 * 虚拟节点类型
 */
export type VirtualNodeType = 'DIR' | 'FILE'

/**
 * VFS 目录浏览支持的服务端排序字段
 */
export type VfsSortField = 'name' | 'size' | 'updatedAt'

/**
 * VFS 目录浏览支持的排序方向
 */
export type VfsSortOrder = 'asc' | 'desc'

/**
 * 虚拟节点脱敏响应视图对象（与后端 VfsNodeResponse 对齐）
 */
export interface VfsNodeResponse {
  id: number
  parentId: number
  nodeType: VirtualNodeType
  name: string
  logicalPath: string
  fileSize: number | null
  mimeType: string | null
  storageSourceId: number | null
  storageSourceName: string | null
  storageSourceType: StorageType | null
  storageHealthStatus: HealthStatus | null
  createdAt: string
  updatedAt: string
}

/**
 * 目录面包屑导航项
 */
export interface BreadcrumbItem {
  id: number
  name: string
  logicalPath: string
}

/**
 * 虚拟目录直接子节点浏览响应对象
 */
export interface VfsChildrenResponse {
  parentId: number
  currentPath: string
  breadcrumbs: BreadcrumbItem[]
  items: VfsNodeResponse[]
}

/**
 * 轻量级虚拟目录树节点项
 */
export interface VfsDirectoryItem {
  id: number
  parentId: number
  name: string
  logicalPath: string
}

/**
 * 目录浏览查询参数
 */
export interface VfsChildrenQuery {
  parentId?: number
  keyword?: string
  nodeType?: VirtualNodeType
  sortBy?: VfsSortField
  sortOrder?: VfsSortOrder
}

/**
 * 新建虚拟目录请求参数
 */
export interface VfsMkdirRequest {
  parentId?: number
  name: string
}

/**
 * 重命名虚拟节点请求参数
 */
export interface VfsRenameRequest {
  nodeId: number
  newName: string
}

/**
 * 批量逻辑移动虚拟节点请求参数
 */
export interface VfsMoveRequest {
  nodeIds: number[]
  targetParentId: number
}

/**
 * 重命名与批量移动变更响应对象
 */
export interface VfsMutationResponse {
  batchId: string
  affectedCount: number
  cascadedDescendantCount: number
  affectedNodes: VfsNodeResponse[]
}

/**
 * 流式上传成功响应对象
 */
export interface VfsUploadResponse {
  node: VfsNodeResponse
  routeScore: number
  autoRouted: boolean
}

/**
 * 文件上传可选控制参数
 */
export interface VfsUploadOptions {
  parentId?: number
  storageSourceId?: number | null
  signal?: AbortSignal
  onUploadProgress?: (event: AxiosProgressEvent) => void
}

/**
 * VFS 接口基础路径前缀（同源相对路径，开发态由 Vite 代理转发）
 */
export const VFS_API_BASE = '/api/v1/vfs'

/**
 * 大文件流式上传超时时间（30 分钟，毫秒）
 */
export const UPLOAD_REQUEST_TIMEOUT_MS = 30 * 60 * 1000

/**
 * 查询指定虚拟目录下的活跃直接子节点与面包屑导航
 */
export function listVfsChildren(query?: VfsChildrenQuery): Promise<VfsChildrenResponse> {
  const params: Record<string, string | number> = {}
  if (query?.parentId !== undefined) {
    params.parentId = query.parentId
  }
  const trimmedKeyword = query?.keyword?.trim()
  if (trimmedKeyword) {
    params.keyword = trimmedKeyword
  }
  if (query?.nodeType) {
    params.nodeType = query.nodeType
  }
  if (query?.sortBy) {
    params.sortBy = query.sortBy
  }
  if (query?.sortOrder) {
    params.sortOrder = query.sortOrder
  }
  return getJson<VfsChildrenResponse>('/vfs/children', {
    params: Object.keys(params).length > 0 ? params : undefined
  })
}

/**
 * 查询全局全部处于 ACTIVE 状态的轻量目录清单
 */
export function listVfsDirectories(): Promise<VfsDirectoryItem[]> {
  return getJson<VfsDirectoryItem[]>('/vfs/directories')
}

/**
 * 查询单个活跃虚拟节点的脱敏元信息
 */
export function getVfsNodeDetail(nodeId: number): Promise<VfsNodeResponse> {
  return getJson<VfsNodeResponse>(`/vfs/nodes/${encodeURIComponent(String(nodeId))}`)
}

/**
 * 在指定父目录下新建逻辑虚拟目录
 */
export function createVfsDirectory(payload: VfsMkdirRequest): Promise<VfsNodeResponse> {
  return postJson<VfsNodeResponse, VfsMkdirRequest>('/vfs/mkdir', payload)
}

/**
 * 重命名单个活跃虚拟节点并同事务级联更新后代路径
 */
export function renameVfsNode(payload: VfsRenameRequest): Promise<VfsMutationResponse> {
  return patchJson<VfsMutationResponse, VfsRenameRequest>('/vfs/rename', payload)
}

/**
 * 批量逻辑移动虚拟节点至目标目录
 */
export function moveVfsNodes(payload: VfsMoveRequest): Promise<VfsMutationResponse> {
  return patchJson<VfsMutationResponse, VfsMoveRequest>('/vfs/move', payload)
}

/**
 * 流式上传单个文件至目标逻辑目录（不显式覆盖 Content-Type，交由浏览器自动生成 boundary）
 */
export async function uploadVfsFile(
  file: File,
  options?: VfsUploadOptions
): Promise<VfsUploadResponse> {
  const formData = new FormData()
  formData.append('file', file)
  if (options?.parentId !== undefined) {
    formData.append('parentId', String(options.parentId))
  }
  if (options?.storageSourceId !== undefined && options.storageSourceId !== null) {
    formData.append('storageSourceId', String(options.storageSourceId))
  }
  const data = await http.post('/vfs/upload', formData, {
    timeout: UPLOAD_REQUEST_TIMEOUT_MS,
    signal: options?.signal,
    onUploadProgress: options?.onUploadProgress
  })
  return data as unknown as VfsUploadResponse
}

/**
 * 构建文件流式下载相对 URL
 */
export function buildVfsDownloadUrl(nodeId: number): string {
  return `${VFS_API_BASE}/download/${encodeURIComponent(String(nodeId))}`
}

/**
 * 构建文件 Range 在线预览相对 URL
 */
export function buildVfsPreviewUrl(nodeId: number): string {
  return `${VFS_API_BASE}/preview/${encodeURIComponent(String(nodeId))}`
}
