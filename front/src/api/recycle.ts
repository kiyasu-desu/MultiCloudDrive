import {getJson, postJson} from './http'
import type {HealthStatus, StorageType} from './sources'
import type {VirtualNodeType} from './vfs'

/**
 * 虚拟回收站支持的服务端排序字段
 */
export type RecycleSortField = 'deletedAt' | 'name' | 'size'

/**
 * 虚拟回收站支持的排序方向
 */
export type RecycleSortOrder = 'asc' | 'desc'

/**
 * 虚拟回收站浏览查询参数
 */
export interface RecycleListQuery {
  keyword?: string
  nodeType?: VirtualNodeType
  sortBy?: RecycleSortField
  sortOrder?: RecycleSortOrder
}

/**
 * 虚拟回收站顶层条目脱敏响应对象（与后端 RecycleItemResponse 对齐）
 */
export interface RecycleItemResponse {
  id: number
  nodeType: VirtualNodeType
  name: string
  logicalPath: string
  originalParentId: number | null
  originalParentAvailable: boolean
  deletedAt: string | null
  fileSize: number | null
  mimeType: string | null
  storageSourceId: number | null
  storageSourceName: string | null
  storageSourceType: StorageType | null
  storageHealthStatus: HealthStatus | null
  childCount: number
  fileCount: number
  totalSize: number
  createdAt: string
  updatedAt: string
}

/**
 * 虚拟回收站列表与全局汇总统计响应对象
 */
export interface RecycleListResponse {
  totalCount: number
  dirCount: number
  fileCount: number
  totalBytes: number
  filteredCount: number
  items: RecycleItemResponse[]
}

/**
 * 批量软删除请求体
 */
export interface RecycleSoftDeleteRequest {
  nodeIds: number[]
}

/**
 * 批量软删除响应对象
 */
export interface RecycleSoftDeleteResponse {
  batchId: string
  affectedCount: number
  cascadedDescendantCount: number
}

/**
 * 批量还原请求体（targetParentId 缺省时优先还原至原父目录）
 */
export interface RecycleRestoreRequest {
  nodeIds: number[]
  targetParentId?: number | null
}

/**
 * 单个顶层还原节点落地结果明细
 */
export interface RecycleRestoredItem {
  nodeId: number
  nodeType: VirtualNodeType
  name: string
  parentId: number
  logicalPath: string
  fallbackToRoot: boolean
}

/**
 * 批量还原响应对象
 */
export interface RecycleRestoreResponse {
  batchId: string
  restoredCount: number
  cascadedDescendantCount: number
  fallbackToRootCount: number
  items: RecycleRestoredItem[]
}

/**
 * 彻底物理销毁请求体
 */
export interface RecyclePurgeRequest {
  nodeIds: number[]
}

/**
 * 彻底物理销毁与清空回收站响应对象
 */
export interface RecyclePurgeResponse {
  purgedNodeCount: number
  deletedPhysicalFileCount: number
  reclaimedBytes: number
  deferredPhysicalDeleteCount: number
}

/**
 * 彻底销毁与清空回收站单请求超时时间（60 秒，毫秒）
 */
export const RECYCLE_PURGE_TIMEOUT_MS = 60_000

/**
 * 回收站批量操作单次最大节点数量（与后端校验对齐）
 */
export const MAX_RECYCLE_BATCH_SIZE = 200

/**
 * 查询虚拟回收站顶层条目列表与全局汇总统计
 */
export function listRecycleItems(query?: RecycleListQuery): Promise<RecycleListResponse> {
  const params: Record<string, string> = {}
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
  return getJson<RecycleListResponse>('/recycle', {
    params: Object.keys(params).length > 0 ? params : undefined
  })
}

/**
 * 批量软删除虚拟节点至虚拟回收站并同事务记录快照
 */
export function softDeleteNodes(payload: RecycleSoftDeleteRequest): Promise<RecycleSoftDeleteResponse> {
  return postJson<RecycleSoftDeleteResponse, RecycleSoftDeleteRequest>('/recycle/soft-delete', payload)
}

/**
 * 批量还原顶层回收节点（显式保留 targetParentId === 0 表示根目录）
 */
export function restoreRecycleNodes(payload: RecycleRestoreRequest): Promise<RecycleRestoreResponse> {
  const body: {nodeIds: number[]; targetParentId?: number} = {nodeIds: payload.nodeIds}
  if (payload.targetParentId !== undefined && payload.targetParentId !== null) {
    body.targetParentId = payload.targetParentId
  }
  return postJson<RecycleRestoreResponse>('/recycle/restore', body)
}

/**
 * 对指定顶层回收节点执行三阶段彻底物理销毁（60s 超时）
 */
export function purgeRecycleNodes(payload: RecyclePurgeRequest): Promise<RecyclePurgeResponse> {
  return postJson<RecyclePurgeResponse, RecyclePurgeRequest>('/recycle/purge', payload, {
    timeout: RECYCLE_PURGE_TIMEOUT_MS
  })
}

/**
 * 一键清空虚拟回收站全部顶层条目（60s 超时）
 */
export function emptyRecycleBin(): Promise<RecyclePurgeResponse> {
  return postJson<RecyclePurgeResponse>('/recycle/empty', undefined, {
    timeout: RECYCLE_PURGE_TIMEOUT_MS
  })
}
