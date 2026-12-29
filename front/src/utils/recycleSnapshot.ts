import type {
  RecycleItemResponse,
  RecyclePurgeResponse,
  RecycleRestoreResponse,
  RecycleSoftDeleteResponse
} from '@/api/recycle'
import type {
  OperationType,
  SnapshotBatchDetailResponse,
  SnapshotBatchSummary,
  SnapshotItemDetail,
  SnapshotRollbackResponse,
  SnapshotStatus,
  VirtualNodeStatus
} from '@/api/snapshots'
import {formatBytes} from './storageSource'

/**
 * 徽章视觉语义类型（对齐 Element Plus ElTag）
 */
export type BadgeTagType = 'primary' | 'success' | 'warning' | 'danger' | 'info'

/**
 * 回收站与操作快照主视图标签页标识
 */
export type RecycleSnapshotTab = 'recycle' | 'snapshots'

/**
 * 通用徽章展示元信息
 */
export interface StatusBadgeMeta {
  label: string
  tagType: BadgeTagType
}

/**
 * 下拉筛选选项
 */
export interface SelectOption<T extends string> {
  value: T
  label: string
}

/**
 * 彻底销毁结果格式化输出
 */
export interface PurgeMessageResult {
  message: string
  hasDeferredWarning: boolean
}

/**
 * 快照节点三态差异指示器
 */
export interface SnapshotItemTransition {
  pathChanged: boolean
  statusChanged: boolean
  driftedFromAfter: boolean
  pathOnlyDrifted: boolean
}

/**
 * 操作类型中文标签与徽章元信息
 */
export const OPERATION_TYPE_META: Record<OperationType, StatusBadgeMeta> = {
  MOVE: {label: '移动', tagType: 'primary'},
  RENAME: {label: '重命名', tagType: 'info'},
  SOFT_DELETE: {label: '软删除', tagType: 'warning'},
  RESTORE: {label: '还原', tagType: 'success'},
  DEDUP_CLEAN: {label: '查重清理', tagType: 'danger'}
}

/**
 * 操作类型下拉选项列表
 */
export const OPERATION_TYPE_OPTIONS: SelectOption<OperationType>[] = (
  Object.keys(OPERATION_TYPE_META) as OperationType[]
).map((value) => ({
  value,
  label: OPERATION_TYPE_META[value].label
}))

/**
 * 快照状态中文标签与徽章元信息
 */
export const SNAPSHOT_STATUS_META: Record<SnapshotStatus, StatusBadgeMeta> = {
  COMMITTED: {label: '已提交', tagType: 'success'},
  ROLLED_BACK: {label: '已回滚', tagType: 'info'}
}

/**
 * 快照状态下拉选项列表
 */
export const SNAPSHOT_STATUS_OPTIONS: SelectOption<SnapshotStatus>[] = (
  Object.keys(SNAPSHOT_STATUS_META) as SnapshotStatus[]
).map((value) => ({
  value,
  label: SNAPSHOT_STATUS_META[value].label
}))

/**
 * 虚拟节点生命周期状态中文标签与徽章元信息
 */
export const NODE_STATUS_META: Record<VirtualNodeStatus, StatusBadgeMeta> = {
  ACTIVE: {label: '活跃', tagType: 'success'},
  RECYCLED: {label: '回收站中', tagType: 'warning'},
  PURGED: {label: '已销毁', tagType: 'danger'}
}

/**
 * 安全解析 URL query 中的 tab 参数，非法或缺失值回退至 'recycle'
 */
export function parseRecycleSnapshotTab(raw: unknown): RecycleSnapshotTab {
  const value = Array.isArray(raw) ? raw[0] : raw
  return value === 'snapshots' ? 'snapshots' : 'recycle'
}

/**
 * 获取操作类型徽章元信息
 */
export function getOperationTypeMeta(opType: OperationType): StatusBadgeMeta {
  return OPERATION_TYPE_META[opType]
}

/**
 * 获取快照状态徽章元信息
 */
export function getSnapshotStatusMeta(status: SnapshotStatus): StatusBadgeMeta {
  return SNAPSHOT_STATUS_META[status]
}

/**
 * 获取虚拟节点状态徽章元信息
 */
export function getNodeStatusMeta(status: VirtualNodeStatus): StatusBadgeMeta {
  return NODE_STATUS_META[status]
}

/**
 * 截断展示批次 UUID 短号
 */
export function formatShortBatchId(batchId: string | null | undefined, length = 8): string {
  const trimmed = batchId?.trim() ?? ''
  if (!trimmed) {
    return '--'
  }
  return trimmed.length > length ? trimmed.slice(0, length) : trimmed
}

/**
 * 格式化回收站条目的目录后代统计说明
 */
export function formatRecycleDirectoryStats(
  item: Pick<RecycleItemResponse, 'nodeType' | 'childCount' | 'fileCount'>
): string {
  if (item.nodeType === 'FILE') {
    return '单个文件'
  }
  if (item.childCount <= 0) {
    return '空目录'
  }
  return `含 ${item.childCount} 项后代（${item.fileCount} 个文件）`
}

/**
 * 格式化批量软删除成功提示文案
 */
export function formatSoftDeleteMessage(result: RecycleSoftDeleteResponse): string {
  const base = `已将 ${result.affectedCount} 项移入回收站`
  if (result.cascadedDescendantCount > 0) {
    return `${base}（含 ${result.cascadedDescendantCount} 项后代）`
  }
  return base
}

/**
 * 格式化批量还原成功提示文案（含失效父目录回退提示）
 */
export function formatRestoreMessage(result: RecycleRestoreResponse): string {
  const parts = [`已还原 ${result.restoredCount} 项`]
  if (result.cascadedDescendantCount > 0) {
    parts.push(`级联 ${result.cascadedDescendantCount} 项后代`)
  }
  if (result.fallbackToRootCount > 0) {
    parts.push(`${result.fallbackToRootCount} 项因原父目录失效已回退至根目录 /`)
  }
  return parts.join('，')
}

/**
 * 格式化彻底物理销毁与清空回收站结果文案及延期删盘告警标识
 */
export function formatPurgeMessage(result: RecyclePurgeResponse): PurgeMessageResult {
  if (
    result.purgedNodeCount === 0 &&
    result.deletedPhysicalFileCount === 0 &&
    result.deferredPhysicalDeleteCount === 0
  ) {
    return {message: '回收站已为空，无需清理', hasDeferredWarning: false}
  }
  const parts = [
    `已彻底销毁 ${result.purgedNodeCount} 个节点`,
    `删除 ${result.deletedPhysicalFileCount} 个物理文件`,
    `释放 ${formatBytes(result.reclaimedBytes)}`
  ]
  const hasDeferredWarning = result.deferredPhysicalDeleteCount > 0
  if (hasDeferredWarning) {
    parts.push(`另有 ${result.deferredPhysicalDeleteCount} 个文件因存储异常暂缓删盘`)
  }
  return {message: parts.join('，'), hasDeferredWarning}
}

/**
 * 格式化一键回滚成功提示文案
 */
export function formatRollbackMessage(result: SnapshotRollbackResponse): string {
  const opLabel = getOperationTypeMeta(result.opType).label
  const parts = [`已回滚${opLabel}操作（${result.restoredCount} 项）`]
  if (result.cascadedDescendantCount > 0) {
    parts.push(`级联更新 ${result.cascadedDescendantCount} 项后代`)
  }
  if (result.fallbackToRootCount > 0) {
    parts.push(`${result.fallbackToRootCount} 项因原父目录失效已回退至根目录 /`)
  }
  return parts.join('，')
}

/**
 * 生成快照批次标题（优先使用后端 summary，空白时按类型与数量兜底）
 */
export function formatSnapshotBatchHeadline(
  batch: Pick<SnapshotBatchSummary, 'opType' | 'targetCount' | 'summary'>
): string {
  const trimmed = batch.summary?.trim() ?? ''
  if (trimmed) {
    return trimmed
  }
  return `${getOperationTypeMeta(batch.opType).label} ${batch.targetCount} 项`
}

/**
 * 计算快照明细行的变更与漂移状态（driftedFromAfter 仅比对 exists/status/parentId/name，与后端对齐）
 */
export function describeSnapshotItemTransition(item: SnapshotItemDetail): SnapshotItemTransition {
  const {beforeState, afterState, currentState} = item
  const pathChanged = beforeState.logicalPath !== afterState.logicalPath
  const statusChanged = beforeState.status !== afterState.status
  const driftedFromAfter =
    !currentState.exists ||
    currentState.status !== afterState.status ||
    currentState.parentId !== afterState.parentId ||
    currentState.name !== afterState.name
  const pathOnlyDrifted =
    !driftedFromAfter && currentState.exists && currentState.logicalPath !== afterState.logicalPath
  return {pathChanged, statusChanged, driftedFromAfter, pathOnlyDrifted}
}

/**
 * 格式化快照节点父目录标签，区分回收站顶层虚拟根视图与 VFS 根目录
 */
export function formatSnapshotParentLabel(
  parentId: number | null | undefined,
  status?: VirtualNodeStatus | null
): string {
  if (parentId == null) {
    return '--'
  }
  if (status === 'RECYCLED' && parentId === 0) {
    return '回收站根视图'
  }
  return parentId === 0 ? '根目录 /' : `#${parentId}`
}

/**
 * 格式化软删除前的原父目录标签
 */
export function formatOriginalParentLabel(originalParentId: number | null | undefined): string {
  if (originalParentId == null) {
    return '--'
  }
  return originalParentId === 0 ? '根目录 /' : `#${originalParentId}`
}

/**
 * 判断虚拟回收站当前是否存在任意在途变更（单行还原、批量还原或物理销毁）
 */
export function isRecycleMutationBusy(
  batchRestoring: boolean,
  restoringIdMap: Record<number, boolean>,
  purgeSubmitting: boolean
): boolean {
  return batchRestoring || purgeSubmitting || Object.values(restoringIdMap).some(Boolean)
}

/**
 * 判断快照详情抽屉当前是否允许发起回滚
 */
export function canTriggerSnapshotRollback(
  detail: Pick<SnapshotBatchDetailResponse, 'rollbackable'> | null,
  loading: boolean,
  loadError: string,
  rollbackBusy: boolean
): boolean {
  return Boolean(detail?.rollbackable) && !loading && !loadError.trim() && !rollbackBusy
}

/**
 * 判断被 watch 监听的筛选项中是否存在非默认值（用于避免重置筛选时重复发起请求）
 */
export function hasWatchedFilterChanged<T extends Record<string, unknown>>(
  current: T,
  defaults: T
): boolean {
  return (Object.keys(defaults) as Array<keyof T>).some((key) => current[key] !== defaults[key])
}
