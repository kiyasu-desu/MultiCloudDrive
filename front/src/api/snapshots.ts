import {getJson, postJson} from './http'
import type {VirtualNodeType} from './vfs'

/**
 * 操作快照业务类型（与后端 OperationType 对齐）
 */
export type OperationType = 'MOVE' | 'RENAME' | 'SOFT_DELETE' | 'RESTORE' | 'DEDUP_CLEAN'

/**
 * 操作快照生命周期状态（与后端 SnapshotStatus 对齐）
 */
export type SnapshotStatus = 'COMMITTED' | 'ROLLED_BACK'

/**
 * 虚拟节点生命周期状态（与后端 VirtualNodeStatus 对齐）
 */
export type VirtualNodeStatus = 'ACTIVE' | 'RECYCLED' | 'PURGED'

/**
 * 操作快照批次分页查询参数
 */
export interface SnapshotListQuery {
  opType?: OperationType
  status?: SnapshotStatus
  keyword?: string
  page?: number
  pageSize?: number
}

/**
 * 单个操作快照批次摘要项（与后端 SnapshotBatchSummary 对齐）
 */
export interface SnapshotBatchSummary {
  batchId: string
  opType: OperationType
  status: SnapshotStatus
  targetCount: number
  summary: string
  rollbackable: boolean
  nonRollbackReason: string | null
  createdAt: string
  rolledBackAt: string | null
}

/**
 * 操作快照批次分页列表响应对象
 */
export interface SnapshotBatchPageResponse {
  page: number
  pageSize: number
  total: number
  items: SnapshotBatchSummary[]
}

/**
 * 虚拟节点变更前后状态 JSONB 快照结构
 */
export interface NodeStateSnapshot {
  nodeType: VirtualNodeType
  parentId: number
  name: string
  logicalPath: string
  status: VirtualNodeStatus
  originalParentId: number | null
  deletedAt: string | null
}

/**
 * 目标虚拟节点当前实时状态摘要
 */
export interface CurrentNodeState {
  exists: boolean
  nodeType: VirtualNodeType | null
  parentId: number | null
  name: string | null
  logicalPath: string | null
  status: VirtualNodeStatus | null
  originalParentId: number | null
  deletedAt: string | null
}

/**
 * 单个虚拟节点的快照对照项
 */
export interface SnapshotItemDetail {
  snapshotId: number
  targetNodeId: number
  beforeState: NodeStateSnapshot
  afterState: NodeStateSnapshot
  currentState: CurrentNodeState
}

/**
 * 操作快照批次详情与逐节点状态对照响应对象
 */
export interface SnapshotBatchDetailResponse {
  batchId: string
  opType: OperationType
  status: SnapshotStatus
  targetCount: number
  summary: string
  rollbackable: boolean
  nonRollbackReason: string | null
  createdAt: string
  rolledBackAt: string | null
  items: SnapshotItemDetail[]
}

/**
 * 操作快照批次一键回滚响应对象
 */
export interface SnapshotRollbackResponse {
  batchId: string
  opType: OperationType
  restoredCount: number
  cascadedDescendantCount: number
  fallbackToRootCount: number
  rolledBackAt: string
}

/**
 * 分页筛选查询操作快照批次摘要及可回滚预判状态
 */
export function listSnapshotBatches(query?: SnapshotListQuery): Promise<SnapshotBatchPageResponse> {
  const params: Record<string, string | number> = {}
  if (query?.opType) {
    params.opType = query.opType
  }
  if (query?.status) {
    params.status = query.status
  }
  const trimmedKeyword = query?.keyword?.trim()
  if (trimmedKeyword) {
    params.keyword = trimmedKeyword
  }
  if (query?.page !== undefined) {
    params.page = query.page
  }
  if (query?.pageSize !== undefined) {
    params.pageSize = query.pageSize
  }
  return getJson<SnapshotBatchPageResponse>('/snapshots', {
    params: Object.keys(params).length > 0 ? params : undefined
  })
}

/**
 * 查询指定操作快照批次详情及逐节点三态对照信息
 */
export function getSnapshotBatchDetail(batchId: string): Promise<SnapshotBatchDetailResponse> {
  const encodedId = encodeURIComponent(batchId.trim())
  return getJson<SnapshotBatchDetailResponse>(`/snapshots/${encodedId}`)
}

/**
 * 按批次号一键原子回滚操作快照（支持全部 5 类操作类型）
 */
export function rollbackSnapshotBatch(batchId: string): Promise<SnapshotRollbackResponse> {
  const encodedId = encodeURIComponent(batchId.trim())
  return postJson<SnapshotRollbackResponse>(`/snapshots/${encodedId}/rollback`)
}
