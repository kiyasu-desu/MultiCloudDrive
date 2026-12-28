import type {StorageSourceResponse} from '@/api/sources'
import type {VfsUploadResponse} from '@/api/vfs'
import {HEALTH_STATUS_META, formatBytes, formatLatency} from './storageSource'
import {validateVfsNodeName} from './vfs'

/**
 * 上传目标存储源路由策略
 */
export type UploadRoutingMode = 'auto' | 'manual'

/**
 * 单个上传队列任务状态
 */
export type UploadTaskStatus = 'pending' | 'uploading' | 'success' | 'error' | 'canceled'

/**
 * 上传队列单条任务状态对象
 */
export interface UploadQueueItem {
  uid: string
  file: File
  fileName: string
  fileSize: number
  status: UploadTaskStatus
  progress: number
  loadedBytes: number
  errorMessage: string | null
  result: VfsUploadResponse | null
}

/**
 * 上传队列汇总统计信息
 */
export interface UploadQueueSummary {
  total: number
  pending: number
  uploading: number
  success: number
  error: number
  canceled: number
  hasActive: boolean
  hasRetryable: boolean
  overallProgress: number
}

/**
 * 单文件上传大小上限（2 GB，与后端 multipart 配置对齐）
 */
export const MAX_UPLOAD_FILE_SIZE_BYTES = 2 * 1024 * 1024 * 1024

/**
 * 默认前端上传队列并发上限
 */
export const DEFAULT_UPLOAD_CONCURRENCY = 2

/**
 * 按路由模式筛选可写入存储源：
 * - auto：仅允许 ONLINE；
 * - manual：允许 ONLINE 与 DEGRADED（排除 OFFLINE / DISABLED / UNVERIFIED）。
 */
export function filterUploadableSources(
  sources: StorageSourceResponse[],
  mode: UploadRoutingMode
): StorageSourceResponse[] {
  const filtered = sources.filter((source) => {
    if (mode === 'auto') {
      return source.healthStatus === 'ONLINE'
    }
    return source.healthStatus === 'ONLINE' || source.healthStatus === 'DEGRADED'
  })

  return filtered.sort((a, b) => {
    const aRank = a.healthStatus === 'ONLINE' ? 0 : 1
    const bRank = b.healthStatus === 'ONLINE' ? 0 : 1
    if (aRank !== bRank) return aRank - bRank
    if (b.priorityWeight !== a.priorityWeight) return b.priorityWeight - a.priorityWeight
    return a.id - b.id
  })
}

/**
 * 生成手动指定存储源下拉项的脱敏摘要
 */
export function formatSourceOptionHint(source: StorageSourceResponse): string {
  const statusLabel = HEALTH_STATUS_META[source.healthStatus].label
  const capacityPart =
    source.totalBytes > 0
      ? `剩余 ${formatBytes(Math.max(0, source.totalBytes - Math.max(0, source.usedBytes)))}`
      : '未配置配额'
  return `${statusLabel} · ${capacityPart} · 权重 ${source.priorityWeight} · ${formatLatency(source.lastLatencyMs)}`
}

/**
 * 校验待加入上传队列的文件（合法 0 字节文件允许上传）
 */
export function validateUploadCandidateFile(
  file: Pick<File, 'name' | 'size'>
): string | null {
  const nameError = validateVfsNodeName(file.name)
  if (nameError) {
    return `文件名不合法：${nameError}`
  }
  if (!Number.isFinite(file.size) || file.size < 0) {
    return '文件大小异常'
  }
  if (file.size > MAX_UPLOAD_FILE_SIZE_BYTES) {
    return `文件超出单文件 ${formatBytes(MAX_UPLOAD_FILE_SIZE_BYTES)} 上传上限`
  }
  return null
}

/**
 * 将本地 File 封装为队列项；前置校验失败时直接标记为 error 并给出原因
 */
export function createUploadQueueItem(file: File, uid: string): UploadQueueItem {
  const validationError = validateUploadCandidateFile(file)
  return {
    uid,
    file,
    fileName: file.name,
    fileSize: Math.max(0, file.size),
    status: validationError ? 'error' : 'pending',
    progress: 0,
    loadedBytes: 0,
    errorMessage: validationError,
    result: null
  }
}

/**
 * 计算单文件上传百分比（0..100），兼容 0 字节文件与 total 缺失
 */
export function computeUploadProgress(
  loaded: number,
  total: number | undefined,
  fallbackFileSize: number
): number {
  const effectiveTotal = total && total > 0 ? total : fallbackFileSize
  if (effectiveTotal <= 0) {
    return 100
  }
  const safeLoaded = Math.max(0, Math.min(loaded, effectiveTotal))
  return Math.min(100, Math.max(0, Math.round((safeLoaded / effectiveTotal) * 100)))
}

/**
 * 判断异常是否属于主动取消上传（兼容 Axios CanceledError / AbortError 与 ApiError 包装）
 */
export function isUploadAbortError(error: unknown): boolean {
  if (!error || typeof error !== 'object') {
    return false
  }
  const record = error as { name?: unknown; code?: unknown; message?: unknown }
  if (record.code === 'ERR_CANCELED') {
    return true
  }
  if (record.name === 'CanceledError' || record.name === 'AbortError') {
    return true
  }
  if (record.name === 'ApiError' && record.code === 0 && typeof record.message === 'string') {
    const lower = record.message.toLowerCase()
    return lower === 'canceled' || lower === 'aborted'
  }
  return false
}

/**
 * 汇总上传队列各状态计数与字节加权总进度
 */
export function summarizeUploadQueue(items: UploadQueueItem[]): UploadQueueSummary {
  const summary: UploadQueueSummary = {
    total: items.length,
    pending: 0,
    uploading: 0,
    success: 0,
    error: 0,
    canceled: 0,
    hasActive: false,
    hasRetryable: false,
    overallProgress: 0
  }
  if (items.length === 0) {
    return summary
  }

  let totalBytes = 0
  let completedBytes = 0
  let doneCount = 0

  for (const item of items) {
    summary[item.status]++
    totalBytes += item.fileSize
    if (item.status === 'success') {
      completedBytes += item.fileSize
      doneCount++
    } else if (item.status === 'uploading') {
      completedBytes += Math.min(item.loadedBytes, item.fileSize)
    }
  }

  summary.hasActive = summary.uploading > 0
  summary.hasRetryable = summary.error > 0 || summary.canceled > 0
  if (totalBytes > 0) {
    summary.overallProgress = Math.min(100, Math.round((completedBytes / totalBytes) * 100))
  } else {
    summary.overallProgress = Math.round((doneCount / items.length) * 100)
  }
  return summary
}
