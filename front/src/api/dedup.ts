import {getJson, postJson} from './http'
import type {VirtualNodeStatus} from './snapshots'
import type {HealthStatus, StorageType} from './sources'

/**
 * 查重扫描任务执行状态（与后端 DedupTaskStatus 对齐）
 */
export type DedupTaskStatus = 'RUNNING' | 'COMPLETED' | 'FAILED'

/**
 * 重复文件冗余簇匹配类型（与后端 DedupMatchType 对齐）
 */
export type DedupMatchType = 'EXACT_SHA256' | 'SIMHASH' | 'PHASH'

/**
 * 冗余簇成员处置状态（与后端 DedupItemActionStatus 对齐）
 */
export type DedupItemActionStatus = 'PENDING' | 'KEPT' | 'CLEANED'

/**
 * 冗余簇实时派生状态（PENDING: 活跃副本 ≥ 2，RESOLVED: 活跃副本 ≤ 1）
 */
export type DedupGroupStatus = 'PENDING' | 'RESOLVED'

/**
 * 冗余簇列表状态筛选值
 */
export type DedupGroupStatusFilter = 'ALL' | DedupGroupStatus

/**
 * 冗余簇列表支持的服务端排序字段
 */
export type DedupGroupSortField = 'reclaimableBytes' | 'fileSize' | 'fileCount'

/**
 * 冗余簇列表支持的排序方向
 */
export type DedupSortOrder = 'asc' | 'desc'

/**
 * 发起跨源精确查重扫描请求参数
 */
export interface DedupScanRequest {
  scopeSourceId?: number | null
}

/**
 * 查重任务状态与漏斗统计脱敏响应对象（与后端 DedupTaskResponse 对齐）
 */
export interface DedupTaskResponse {
  id: number
  scopeSourceId: number | null
  scopeSourceName: string | null
  status: DedupTaskStatus
  scannedFiles: number
  l1Candidates: number
  l2Candidates: number
  duplicateGroups: number
  reclaimableBytes: number
  errorMessage: string | null
  startedAt: string
  finishedAt: string | null
  durationMs: number | null
}

/**
 * 冗余簇内单个副本成员脱敏响应对象（与后端 DedupGroupItemResponse 对齐）
 */
export interface DedupGroupItemResponse {
  itemId: number
  groupId: number
  virtualNodeId: number
  parentId: number
  fileName: string
  logicalPath: string
  fileSize: number | null
  mimeType: string | null
  nodeStatus: VirtualNodeStatus
  storageSourceId: number | null
  storageSourceName: string | null
  storageSourceType: StorageType | null
  storageHealthStatus: HealthStatus | null
  recommended: boolean
  actionStatus: DedupItemActionStatus
  createdAt: string
  updatedAt: string
}

/**
 * 单个重复文件冗余簇及内联副本列表响应对象（与后端 DedupGroupResponse 对齐）
 */
export interface DedupGroupResponse {
  id: number
  taskId: number
  matchType: DedupMatchType
  fingerprint: string
  fileSize: number
  fileCount: number
  activeFileCount: number
  reclaimableBytes: number
  remainingReclaimableBytes: number
  groupStatus: DedupGroupStatus
  items: DedupGroupItemResponse[]
}

/**
 * 任务级冗余簇实时汇总指标（与后端 TaskGroupSummary 对齐）
 */
export interface DedupTaskGroupSummary {
  totalGroups: number
  pendingGroups: number
  resolvedGroups: number
  initialReclaimableBytes: number
  remainingReclaimableBytes: number
}

/**
 * 冗余簇分页列表与任务级实时汇总响应对象（与后端 DedupGroupPageResponse 对齐）
 */
export interface DedupGroupPageResponse {
  task: DedupTaskResponse | null
  summary: DedupTaskGroupSummary
  page: number
  pageSize: number
  total: number
  items: DedupGroupResponse[]
}

/**
 * 冗余簇分页筛选查询参数
 */
export interface DedupGroupListQuery {
  taskId?: number | null
  keyword?: string
  storageSourceId?: number | null
  status?: DedupGroupStatusFilter
  sortBy?: DedupGroupSortField
  sortOrder?: DedupSortOrder
  page?: number
  pageSize?: number
}

/**
 * 批量安全清洗冗余副本请求体
 */
export interface DedupCleanRequest {
  itemIds: number[]
}

/**
 * 批量安全清洗冗余副本响应对象（与后端 DedupCleanResponse 对齐）
 */
export interface DedupCleanResponse {
  taskId: number
  batchId: string
  cleanedCount: number
  affectedGroupCount: number
  estimatedReclaimableBytes: number
}

/**
 * 单次批量安全清洗最大成员数量（与后端 DedupCleanRequest 对齐）
 */
export const MAX_DEDUP_CLEAN_BATCH_SIZE = 200

/**
 * 最近查重任务列表默认返回条数
 */
export const DEFAULT_DEDUP_TASK_LIST_LIMIT = 10

/**
 * 最近查重任务列表允许最大条数
 */
export const MAX_DEDUP_TASK_LIST_LIMIT = 50

/**
 * 冗余簇列表默认每页条数
 */
export const DEFAULT_DEDUP_GROUP_PAGE_SIZE = 10

/**
 * 冗余簇列表允许最大每页条数
 */
export const MAX_DEDUP_GROUP_PAGE_SIZE = 50

/**
 * 触发跨源或指定存储源的三级漏斗精确查重扫描任务
 */
export function triggerDedupScan(payload?: DedupScanRequest): Promise<DedupTaskResponse> {
  const body =
    payload?.scopeSourceId !== undefined && payload?.scopeSourceId !== null
      ? {scopeSourceId: payload.scopeSourceId}
      : undefined
  return postJson<DedupTaskResponse, DedupScanRequest | undefined>('/dedup/scan', body)
}

/**
 * 查询最近的查重任务列表（按开始时间与主键倒序）
 */
export function listDedupTasks(limit?: number): Promise<DedupTaskResponse[]> {
  const params = limit !== undefined ? {limit} : undefined
  return getJson<DedupTaskResponse[]>('/dedup/tasks', {params})
}

/**
 * 查询指定查重任务的实时执行状态与漏斗统计详情
 */
export function getDedupTask(taskId: number): Promise<DedupTaskResponse> {
  const encodedId = encodeURIComponent(String(taskId))
  return getJson<DedupTaskResponse>(`/dedup/tasks/${encodedId}`)
}

/**
 * 分页筛选查询冗余簇列表及任务级实时汇总指标
 */
export function listDedupGroups(query?: DedupGroupListQuery): Promise<DedupGroupPageResponse> {
  const params: Record<string, string | number> = {}
  if (query?.taskId !== undefined && query?.taskId !== null) {
    params.taskId = query.taskId
  }
  const trimmedKeyword = query?.keyword?.trim()
  if (trimmedKeyword) {
    params.keyword = trimmedKeyword
  }
  if (query?.storageSourceId !== undefined && query?.storageSourceId !== null) {
    params.storageSourceId = query.storageSourceId
  }
  if (query?.status) {
    params.status = query.status
  }
  if (query?.sortBy) {
    params.sortBy = query.sortBy
  }
  if (query?.sortOrder) {
    params.sortOrder = query.sortOrder
  }
  if (query?.page !== undefined) {
    params.page = query.page
  }
  if (query?.pageSize !== undefined) {
    params.pageSize = query.pageSize
  }
  return getJson<DedupGroupPageResponse>('/dedup/groups', {
    params: Object.keys(params).length > 0 ? params : undefined
  })
}

/**
 * 批量安全清洗选中的冗余副本（移入虚拟回收站并写入 DEDUP_CLEAN 操作快照，保留默认 15s 超时）
 */
export function cleanDedupItems(payload: DedupCleanRequest): Promise<DedupCleanResponse> {
  return postJson<DedupCleanResponse, DedupCleanRequest>('/dedup/clean', payload)
}
