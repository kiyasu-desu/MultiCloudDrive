import {
  MAX_DEDUP_CLEAN_BATCH_SIZE,
  type DedupCleanResponse,
  type DedupGroupItemResponse,
  type DedupGroupResponse,
  type DedupGroupSortField,
  type DedupGroupStatus,
  type DedupGroupStatusFilter,
  type DedupItemActionStatus,
  type DedupMatchType,
  type DedupSortOrder,
  type DedupTaskResponse,
  type DedupTaskStatus
} from '@/api/dedup'
import type {VfsNodeResponse} from '@/api/vfs'
import type {SelectOption, StatusBadgeMeta} from './recycleSnapshot'
import {formatBytes} from './storageSource'

/**
 * 查重任务执行中状态轮询间隔（毫秒）
 */
export const DEDUP_POLL_INTERVAL_MS = 1500

/**
 * 冗余簇排序组合键
 */
export interface DedupGroupSortOption {
  value: string
  label: string
  sortBy: DedupGroupSortField
  sortOrder: DedupSortOrder
}

/**
 * 三级漏斗阶段转化指标
 */
export interface DedupFunnelMetrics {
  scannedFiles: number
  l1Candidates: number
  l2Candidates: number
  duplicateGroups: number
  reclaimableBytes: number
  l1Completed: boolean
  l2Completed: boolean
  l3Completed: boolean
  l1FilteredCount: number
  l1FilterRate: number
  l1RetentionPercent: number
  l2FilteredCount: number
  l2FilterRate: number
  l2RetentionPercent: number
  overallPreL3FilterRate: number
}

/**
 * 单条副本勾选防全删守卫结果
 */
export interface DedupItemSelectionGuard {
  selectable: boolean
  disabled: boolean
  reason: string | null
}

/**
 * 智能勾选非推荐冗余项结果
 */
export interface DedupSmartSelectResult {
  itemIds: number[]
  truncatedByLimit: boolean
  skippedByLimitCount: number
}

/**
 * 当前勾选集合汇总与提交前置校验结果
 */
export interface DedupSelectionSummary {
  selectedCount: number
  affectedGroupCount: number
  estimatedReclaimableBytes: number
  isUpperBoundEstimate: boolean
  violatedGroupIds: number[]
  exceedsBatchLimit: boolean
  canSubmit: boolean
  blockingReason: string | null
}

/**
 * 单条副本在线预览守卫结果
 */
export interface DedupPreviewGuard {
  previewable: boolean
  reason: string | null
}

const UNKNOWN_STATUS_META: StatusBadgeMeta = {label: '未知', tagType: 'info'}

/**
 * 查重任务状态中文标签与徽章元信息
 */
export const DEDUP_TASK_STATUS_META: Record<DedupTaskStatus, StatusBadgeMeta> = {
  RUNNING: {label: '扫描中', tagType: 'primary'},
  COMPLETED: {label: '已完成', tagType: 'success'},
  FAILED: {label: '失败', tagType: 'danger'}
}

/**
 * 冗余簇匹配类型中文标签与徽章元信息
 */
export const DEDUP_MATCH_TYPE_META: Record<DedupMatchType, StatusBadgeMeta> = {
  EXACT_SHA256: {label: 'SHA-256 精确匹配', tagType: 'primary'},
  SIMHASH: {label: 'SimHash 近似匹配', tagType: 'info'},
  PHASH: {label: 'pHash 图像匹配', tagType: 'info'}
}

/**
 * 冗余簇派生状态中文标签与徽章元信息
 */
export const DEDUP_GROUP_STATUS_META: Record<DedupGroupStatus, StatusBadgeMeta> = {
  PENDING: {label: '待处理', tagType: 'warning'},
  RESOLVED: {label: '已解决', tagType: 'success'}
}

/**
 * 冗余簇成员处置状态中文标签与徽章元信息
 */
export const DEDUP_ITEM_ACTION_STATUS_META: Record<DedupItemActionStatus, StatusBadgeMeta> = {
  PENDING: {label: '待处置', tagType: 'warning'},
  KEPT: {label: '已保留', tagType: 'success'},
  CLEANED: {label: '已移入回收站', tagType: 'info'}
}

/**
 * 冗余簇列表状态筛选下拉选项
 */
export const DEDUP_GROUP_STATUS_FILTER_OPTIONS: SelectOption<DedupGroupStatusFilter>[] = [
  {value: 'ALL', label: '全部状态'},
  {value: 'PENDING', label: '待处理'},
  {value: 'RESOLVED', label: '已解决'}
]

/**
 * 冗余簇列表排序下拉选项
 */
export const DEDUP_GROUP_SORT_OPTIONS: DedupGroupSortOption[] = [
  {value: 'reclaimableBytes-desc', label: '可释放空间从高到低', sortBy: 'reclaimableBytes', sortOrder: 'desc'},
  {value: 'reclaimableBytes-asc', label: '可释放空间从低到高', sortBy: 'reclaimableBytes', sortOrder: 'asc'},
  {value: 'fileSize-desc', label: '单文件大小从大到小', sortBy: 'fileSize', sortOrder: 'desc'},
  {value: 'fileSize-asc', label: '单文件大小从小到大', sortBy: 'fileSize', sortOrder: 'asc'},
  {value: 'fileCount-desc', label: '副本数量从多到少', sortBy: 'fileCount', sortOrder: 'desc'},
  {value: 'fileCount-asc', label: '副本数量从少到多', sortBy: 'fileCount', sortOrder: 'asc'}
]

function lookupMeta<T extends string>(
  table: Record<T, StatusBadgeMeta>,
  raw: string | null | undefined
): StatusBadgeMeta {
  if (!raw || !Object.prototype.hasOwnProperty.call(table, raw)) {
    return UNKNOWN_STATUS_META
  }
  return table[raw as T]
}

function roundPercent(numerator: number, denominator: number): number {
  if (denominator <= 0 || numerator <= 0) {
    return 0
  }
  const clamped = Math.min(100, Math.max(0, (numerator / denominator) * 100))
  return Math.round(clamped * 10) / 10
}

function sanitizeNonNegativeInt(value: number | null | undefined): number {
  if (value == null || !Number.isFinite(value) || value < 0) {
    return 0
  }
  return Math.floor(value)
}

function resolveKeeperItem(activeItems: DedupGroupItemResponse[]): DedupGroupItemResponse {
  return activeItems.find((item) => item.recommended) ?? activeItems[0]
}

/**
 * 安全获取查重任务状态徽章元信息
 */
export function getDedupTaskStatusMeta(status: string | null | undefined): StatusBadgeMeta {
  return lookupMeta(DEDUP_TASK_STATUS_META, status)
}

/**
 * 安全获取冗余簇匹配类型徽章元信息
 */
export function getDedupMatchTypeMeta(matchType: string | null | undefined): StatusBadgeMeta {
  return lookupMeta(DEDUP_MATCH_TYPE_META, matchType)
}

/**
 * 安全获取冗余簇派生状态徽章元信息
 */
export function getDedupGroupStatusMeta(status: string | null | undefined): StatusBadgeMeta {
  return lookupMeta(DEDUP_GROUP_STATUS_META, status)
}

/**
 * 安全获取冗余簇成员处置状态徽章元信息
 */
export function getDedupItemActionStatusMeta(actionStatus: string | null | undefined): StatusBadgeMeta {
  return lookupMeta(DEDUP_ITEM_ACTION_STATUS_META, actionStatus)
}

/**
 * 计算三级漏斗各阶段过滤数量、过滤率与保留率（无除零 NaN / Infinity 风险）
 */
export function computeDedupFunnelMetrics(
  task:
    | (Pick<
        DedupTaskResponse,
        'scannedFiles' | 'l1Candidates' | 'l2Candidates' | 'duplicateGroups' | 'reclaimableBytes'
      > &
        Partial<Pick<DedupTaskResponse, 'status'>>)
    | null
    | undefined
): DedupFunnelMetrics {
  if (!task) {
    return {
      scannedFiles: 0,
      l1Candidates: 0,
      l2Candidates: 0,
      duplicateGroups: 0,
      reclaimableBytes: 0,
      l1Completed: false,
      l2Completed: false,
      l3Completed: false,
      l1FilteredCount: 0,
      l1FilterRate: 0,
      l1RetentionPercent: 0,
      l2FilteredCount: 0,
      l2FilterRate: 0,
      l2RetentionPercent: 0,
      overallPreL3FilterRate: 0
    }
  }

  const scannedFiles = sanitizeNonNegativeInt(task.scannedFiles)
  const l1Candidates = sanitizeNonNegativeInt(task.l1Candidates)
  const l2Candidates = sanitizeNonNegativeInt(task.l2Candidates)
  const duplicateGroups = sanitizeNonNegativeInt(task.duplicateGroups)
  const reclaimableBytes = sanitizeNonNegativeInt(task.reclaimableBytes)

  const isCompleted = task.status === undefined || task.status === 'COMPLETED'
  const l1Completed = isCompleted || scannedFiles > 0
  const l2Completed = isCompleted || l2Candidates > 0
  const l3Completed = isCompleted

  const l1FilteredCount = l1Completed ? Math.max(0, scannedFiles - l1Candidates) : 0
  const l2FilteredCount = l2Completed ? Math.max(0, l1Candidates - l2Candidates) : 0

  return {
    scannedFiles,
    l1Candidates,
    l2Candidates,
    duplicateGroups,
    reclaimableBytes,
    l1Completed,
    l2Completed,
    l3Completed,
    l1FilteredCount,
    l1FilterRate: l1Completed ? roundPercent(l1FilteredCount, scannedFiles) : 0,
    l1RetentionPercent: l1Completed ? roundPercent(l1Candidates, scannedFiles) : 0,
    l2FilteredCount,
    l2FilterRate: l2Completed ? roundPercent(l2FilteredCount, l1Candidates) : 0,
    l2RetentionPercent: l2Completed ? roundPercent(l2Candidates, scannedFiles) : 0,
    overallPreL3FilterRate: l2Completed
      ? roundPercent(Math.max(0, scannedFiles - l2Candidates), scannedFiles)
      : 0
  }
}

/**
 * 格式化查重任务执行耗时
 */
export function formatDedupDuration(durationMs: number | null | undefined): string {
  if (durationMs == null || !Number.isFinite(durationMs) || durationMs < 0) {
    return '--'
  }
  const roundedMs = Math.round(durationMs)
  if (roundedMs < 1000) {
    return `${roundedMs} ms`
  }
  if (roundedMs < 60_000) {
    const seconds = Math.round((roundedMs / 1000) * 10) / 10
    return `${seconds} s`
  }
  const totalSeconds = Math.floor(roundedMs / 1000)
  const minutes = Math.floor(totalSeconds / 60)
  const remainSeconds = totalSeconds % 60
  return `${minutes} 分 ${remainSeconds} 秒`
}

/**
 * 格式化查重任务扫描范围显示标签
 */
export function formatDedupTaskScopeLabel(
  task: Pick<DedupTaskResponse, 'scopeSourceId' | 'scopeSourceName'> | null | undefined
): string {
  if (!task || task.scopeSourceId == null) {
    return '全库跨源'
  }
  const trimmedName = task.scopeSourceName?.trim() ?? ''
  if (trimmedName) {
    return trimmedName
  }
  return `存储源 #${task.scopeSourceId}`
}

/**
 * 截断展示 SHA-256 指纹（长指纹保留前 12 位与后 6 位）
 */
export function formatShortFingerprint(fingerprint: string | null | undefined): string {
  const trimmed = fingerprint?.trim() ?? ''
  if (!trimmed) {
    return '--'
  }
  if (trimmed.length <= 22) {
    return trimmed
  }
  return `${trimmed.slice(0, 12)}...${trimmed.slice(-6)}`
}

/**
 * 格式化批量冗余清理成功提示文案
 */
export function formatDedupCleanMessage(result: DedupCleanResponse): string {
  return `已安全清理 ${result.cleanedCount} 个冗余副本（涉及 ${result.affectedGroupCount} 组），预计可释放 ${formatBytes(result.estimatedReclaimableBytes)}`
}

/**
 * 评估单条副本复选框是否可选及防整组全删锁定状态
 */
export function getDedupItemSelectionGuard(
  group: Pick<DedupGroupResponse, 'items'>,
  item: Pick<DedupGroupItemResponse, 'itemId' | 'nodeStatus'>,
  selectedItemIds: ReadonlyArray<number>
): DedupItemSelectionGuard {
  if (item.nodeStatus === 'RECYCLED') {
    return {selectable: false, disabled: true, reason: '该副本已在回收站中，无需重复清理'}
  }
  if (item.nodeStatus === 'PURGED') {
    return {selectable: false, disabled: true, reason: '该副本已被彻底销毁，无法清理'}
  }
  if (item.nodeStatus !== 'ACTIVE') {
    return {selectable: false, disabled: true, reason: '该副本当前非活跃状态，无法清理'}
  }

  const activeItems = group.items.filter((member) => member.nodeStatus === 'ACTIVE')
  if (activeItems.length <= 1) {
    return {selectable: false, disabled: true, reason: '该冗余簇仅剩 1 份活跃副本，禁止整组全删'}
  }

  const selectedSet = new Set(selectedItemIds)
  if (selectedSet.has(item.itemId)) {
    return {selectable: true, disabled: false, reason: null}
  }

  const unselectedActiveCount = activeItems.filter((member) => !selectedSet.has(member.itemId)).length
  if (unselectedActiveCount <= 1) {
    return {selectable: true, disabled: true, reason: '每个冗余簇至少保留 1 份活跃副本，禁止整组全删'}
  }

  return {selectable: true, disabled: false, reason: null}
}

/**
 * 智能选中各待处理冗余簇中除保留主版本外的其余活跃副本（严格遵守每簇至少保留 1 份）
 */
export function selectRecommendedCleanItemIds(
  groups: ReadonlyArray<Pick<DedupGroupResponse, 'items'>>,
  maxBatchSize: number = MAX_DEDUP_CLEAN_BATCH_SIZE
): DedupSmartSelectResult {
  const candidates: number[] = []
  for (const group of groups) {
    const activeItems = group.items.filter((member) => member.nodeStatus === 'ACTIVE')
    if (activeItems.length < 2) {
      continue
    }
    const keeper = resolveKeeperItem(activeItems)
    for (const member of activeItems) {
      if (member.itemId !== keeper.itemId) {
        candidates.push(member.itemId)
      }
    }
  }

  const limit = Math.max(0, Math.floor(maxBatchSize))
  if (candidates.length <= limit) {
    return {
      itemIds: candidates,
      truncatedByLimit: false,
      skippedByLimitCount: 0
    }
  }

  return {
    itemIds: candidates.slice(0, limit),
    truncatedByLimit: true,
    skippedByLimitCount: candidates.length - limit
  }
}

/**
 * 裁剪已选 ID 集合：去重、剔除失效/非活跃节点，并在外部变更导致整组全选时强制保留 1 份活跃副本
 */
export function pruneDedupSelection(
  selectedItemIds: ReadonlyArray<number>,
  groups: ReadonlyArray<Pick<DedupGroupResponse, 'items'>>
): number[] {
  const activeItemById = new Map<number, DedupGroupItemResponse>()
  for (const group of groups) {
    for (const member of group.items) {
      if (member.nodeStatus === 'ACTIVE') {
        activeItemById.set(member.itemId, member)
      }
    }
  }

  const uniqueValidIds: number[] = []
  const seen = new Set<number>()
  for (const itemId of selectedItemIds) {
    if (!seen.has(itemId) && activeItemById.has(itemId)) {
      seen.add(itemId)
      uniqueValidIds.push(itemId)
    }
  }

  const droppedIds = new Set<number>()
  for (const group of groups) {
    const activeItems = group.items.filter((member) => member.nodeStatus === 'ACTIVE')
    if (activeItems.length === 0) {
      continue
    }
    const selectedInGroup = activeItems.filter((member) => seen.has(member.itemId))
    if (selectedInGroup.length >= activeItems.length) {
      const keeper = resolveKeeperItem(activeItems)
      droppedIds.add(keeper.itemId)
    }
  }

  return droppedIds.size === 0
    ? uniqueValidIds
    : uniqueValidIds.filter((itemId) => !droppedIds.has(itemId))
}

/**
 * 汇总当前勾选清单、按组钳制估算可释放空间并校验防全删与批量上限
 */
export function summarizeDedupSelection(
  selectedItemIds: ReadonlyArray<number>,
  groups: ReadonlyArray<Pick<DedupGroupResponse, 'id' | 'fileSize' | 'remainingReclaimableBytes' | 'items'>>,
  maxBatchSize: number = MAX_DEDUP_CLEAN_BATCH_SIZE
): DedupSelectionSummary {
  const selectedSet = new Set(selectedItemIds)
  let selectedCount = 0
  let affectedGroupCount = 0
  let estimatedReclaimableBytes = 0
  let isUpperBoundEstimate = false
  const violatedGroupIds: number[] = []

  for (const group of groups) {
    const activeItems = group.items.filter((member) => member.nodeStatus === 'ACTIVE')
    const groupSelectedCount = activeItems.filter((member) => selectedSet.has(member.itemId)).length
    if (groupSelectedCount === 0) {
      continue
    }
    selectedCount += groupSelectedCount
    affectedGroupCount += 1

    if (activeItems.length - groupSelectedCount < 1) {
      violatedGroupIds.push(group.id)
    }

    const fileSize = sanitizeNonNegativeInt(group.fileSize)
    const groupRemainingCap = sanitizeNonNegativeInt(group.remainingReclaimableBytes)
    estimatedReclaimableBytes += Math.min(groupSelectedCount * fileSize, groupRemainingCap)

    const maxDistinctReclaimable = Math.max(0, activeItems.length - 1) * fileSize
    if (
      fileSize > 0 &&
      groupRemainingCap > 0 &&
      groupRemainingCap < maxDistinctReclaimable &&
      groupSelectedCount < activeItems.length - 1
    ) {
      isUpperBoundEstimate = true
    }
  }

  const limit = Math.max(0, Math.floor(maxBatchSize))
  const exceedsBatchLimit = selectedCount > limit

  let blockingReason: string | null = null
  if (selectedCount === 0) {
    blockingReason = '请先勾选待清理的冗余副本'
  } else if (violatedGroupIds.length > 0) {
    blockingReason = '每个冗余簇至少保留 1 份活跃副本，禁止整组全删'
  } else if (exceedsBatchLimit) {
    blockingReason = `单次批量清理最多支持 ${limit} 项，请取消部分勾选后重试`
  }

  return {
    selectedCount,
    affectedGroupCount,
    estimatedReclaimableBytes,
    isUpperBoundEstimate,
    violatedGroupIds,
    exceedsBatchLimit,
    canSubmit: blockingReason === null,
    blockingReason
  }
}

/**
 * 评估冗余副本当前是否可安全发起在线流式预览
 */
export function getDedupItemPreviewGuard(
  item: Pick<DedupGroupItemResponse, 'nodeStatus' | 'storageHealthStatus'>
): DedupPreviewGuard {
  if (item.nodeStatus === 'RECYCLED') {
    return {previewable: false, reason: '文件已在回收站中，请还原后再预览'}
  }
  if (item.nodeStatus === 'PURGED') {
    return {previewable: false, reason: '文件已被彻底销毁，无法预览'}
  }
  if (item.nodeStatus !== 'ACTIVE') {
    return {previewable: false, reason: '该副本当前非活跃状态，无法预览'}
  }
  if (item.storageHealthStatus === 'DISABLED') {
    return {previewable: false, reason: '所属存储源已停用，无法预览'}
  }
  if (item.storageHealthStatus === 'OFFLINE') {
    return {previewable: false, reason: '所属存储源当前离线，无法预览'}
  }
  return {previewable: true, reason: null}
}

/**
 * 将冗余簇成员映射为 VfsPreviewDialog 可直接消费的 VfsNodeResponse 对象
 */
export function toPreviewVfsNode(
  item: DedupGroupItemResponse,
  fallbackFileSize?: number | null
): VfsNodeResponse {
  return {
    id: item.virtualNodeId,
    parentId: item.parentId,
    nodeType: 'FILE',
    name: item.fileName,
    logicalPath: item.logicalPath,
    fileSize: item.fileSize ?? fallbackFileSize ?? null,
    mimeType: item.mimeType,
    storageSourceId: item.storageSourceId,
    storageSourceName: item.storageSourceName,
    storageSourceType: item.storageSourceType,
    storageHealthStatus: item.storageHealthStatus,
    createdAt: item.createdAt,
    updatedAt: item.updatedAt
  }
}
