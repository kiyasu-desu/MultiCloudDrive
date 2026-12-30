import {getJson} from './http'
import type {DedupTaskStatus} from './dedup'
import type {HealthStatus, StorageType} from './sources'

/**
 * 文件类型 7 大语义分类（与后端 FileCategory 对齐）
 */
export type FileCategory = 'DOCUMENT' | 'IMAGE' | 'VIDEO' | 'AUDIO' | 'ARCHIVE' | 'CODE' | 'OTHER'

/**
 * 健康趋势查询时间窗口编码（与后端 HealthTrendWindow 对齐）
 */
export type HealthTrendWindow = '1h' | '6h' | '24h' | '7d' | '30d'

/**
 * 健康趋势支持的完整时间窗口列表
 */
export const HEALTH_TREND_WINDOWS: readonly HealthTrendWindow[] = ['1h', '6h', '24h', '7d', '30d']

/**
 * 健康趋势默认时间窗口
 */
export const DEFAULT_HEALTH_TREND_WINDOW: HealthTrendWindow = '24h'

/**
 * 健康趋势每源默认最大采样点数（与后端默认值对齐）
 */
export const DEFAULT_HEALTH_TREND_LIMIT_PER_SOURCE = 60

/**
 * 健康趋势每源允许最小采样点数
 */
export const MIN_HEALTH_TREND_LIMIT_PER_SOURCE = 1

/**
 * 健康趋势每源允许最大采样点数
 */
export const MAX_HEALTH_TREND_LIMIT_PER_SOURCE = 200

/**
 * 全局容量水位汇总（与后端 CapacitySummary 对齐）
 */
export interface DashboardCapacitySummary {
  knownCapacityTotalBytes: number
  knownCapacityUsedBytes: number
  totalUsedBytes: number
  totalManagedFileBytes: number
  usagePercent: number | null
  unknownCapacitySourceCount: number
}

/**
 * 存储源五态健康计数（与后端 HealthCounts 对齐）
 */
export interface DashboardHealthCounts {
  online: number
  degraded: number
  offline: number
  unverified: number
  disabled: number
  total: number
}

/**
 * 全局存储结构统计（与后端 StorageStats 对齐）
 */
export interface DashboardStorageStats {
  activeFileCount: number
  activeDirectoryCount: number
  physicalObjectCount: number
  recycledTopLevelCount: number
  recycledFileCount: number
  recycledBytes: number
}

/**
 * 最新已完成查重任务简要信息（与后端 LatestCompletedTask 对齐）
 */
export interface DashboardLatestCompletedTask {
  id: number
  scopeSourceId: number | null
  scopeSourceName: string | null
  status: DedupTaskStatus
  scannedFiles: number
  duplicateGroups: number
  reclaimableBytes: number
  startedAt: string
  finishedAt: string | null
}

/**
 * 去重治理收益与清洗累计汇总（与后端 DedupSummary 对齐）
 */
export interface DashboardDedupSummary {
  hasRunningTask: boolean
  latestCompletedTask: DashboardLatestCompletedTask | null
  initialReclaimableBytes: number
  remainingReclaimableBytes: number
  resolvedReclaimableBytes: number
  pendingGroups: number
  resolvedGroups: number
  cleanBatchCount: number
  cleanItemCount: number
}

/**
 * 单存储源脱敏容量水位（与后端 SourceCapacity 对齐）
 */
export interface DashboardSourceCapacity {
  id: number
  name: string
  sourceType: StorageType
  priorityWeight: number
  healthStatus: HealthStatus
  lastLatencyMs: number | null
  lastProbedAt: string | null
  totalBytes: number
  usedBytes: number
  managedFileCount: number
  managedFileBytes: number
  capacityKnown: boolean
  usagePercent: number | null
  overQuota: boolean
}

/**
 * 多云全景监控总览脱敏响应对象（与后端 DashboardOverviewResponse 对齐）
 */
export interface DashboardOverviewResponse {
  generatedAt: string
  capacitySummary: DashboardCapacitySummary
  healthCounts: DashboardHealthCounts
  storageStats: DashboardStorageStats
  dedupSummary: DashboardDedupSummary
  sources: DashboardSourceCapacity[]
}

/**
 * 单个文件语义分类统计（与后端 CategoryStat 对齐）
 */
export interface DashboardCategoryStat {
  category: FileCategory
  label: string
  fileCount: number
  totalBytes: number
  countPercent: number
  sizePercent: number
}

/**
 * 扩展名维度统计明细（与后端 ExtensionStat 对齐）
 */
export interface DashboardExtensionStat {
  extension: string
  fileCount: number
  totalBytes: number
  countPercent: number
  sizePercent: number
}

/**
 * 文件类型分布脱敏响应对象（与后端 DashboardTypeDistributionResponse 对齐）
 */
export interface DashboardTypeDistributionResponse {
  storageSourceId: number | null
  storageSourceName: string | null
  totalFiles: number
  totalBytes: number
  categories: DashboardCategoryStat[]
  topExtensions: DashboardExtensionStat[]
}

/**
 * 单个健康采样点（与后端 HealthTrendPoint 对齐）
 */
export interface DashboardHealthTrendPoint {
  sampledAt: string
  probeStatus: HealthStatus
  latencyMs: number
  usedBytes: number
}

/**
 * 单存储源全窗口健康摘要与限流采样点序列（与后端 SourceHealthSeries 对齐）
 */
export interface DashboardSourceHealthSeries {
  storageSourceId: number
  storageSourceName: string
  sourceType: StorageType
  priorityWeight: number
  healthStatus: HealthStatus
  totalSampleCount: number
  onlineCount: number
  degradedCount: number
  offlineCount: number
  availabilityPercent: number | null
  avgLatencyMs: number | null
  maxLatencyMs: number | null
  truncated: boolean
  points: DashboardHealthTrendPoint[]
}

/**
 * 存储源健康状态与响应延迟趋势脱敏响应对象（与后端 DashboardHealthTrendResponse 对齐）
 */
export interface DashboardHealthTrendResponse {
  window: HealthTrendWindow
  from: string
  to: string
  limitPerSource: number
  degradedLatencyThresholdMs: number
  series: DashboardSourceHealthSeries[]
}

/**
 * 健康趋势查询参数（缺省字段由服务端按默认值处理）
 */
export interface DashboardHealthTrendQuery {
  window?: HealthTrendWindow
  storageSourceId?: number | null
  limitPerSource?: number
}

/**
 * 查询多云全景监控总览指标（容量水位、健康计数、VFS/回收站与去重收益）
 */
export function getDashboardOverview(): Promise<DashboardOverviewResponse> {
  return getJson<DashboardOverviewResponse>('/dashboard/overview')
}

/**
 * 查询全平台或指定存储源的文件类型分布与 Top 8 扩展名明细
 */
export function getDashboardTypeDistribution(
  storageSourceId?: number | null
): Promise<DashboardTypeDistributionResponse> {
  const params =
    storageSourceId !== undefined && storageSourceId !== null ? {storageSourceId} : undefined
  return getJson<DashboardTypeDistributionResponse>('/dashboard/type-distribution', {params})
}

/**
 * 查询指定时间窗口内各存储源健康摘要与限流延迟采样序列
 */
export function getDashboardHealthTrend(
  query?: DashboardHealthTrendQuery
): Promise<DashboardHealthTrendResponse> {
  const params: Record<string, string | number> = {}
  if (query?.window) {
    params.window = query.window
  }
  if (query?.storageSourceId !== undefined && query?.storageSourceId !== null) {
    params.storageSourceId = query.storageSourceId
  }
  if (query?.limitPerSource !== undefined) {
    params.limitPerSource = query.limitPerSource
  }
  return getJson<DashboardHealthTrendResponse>('/dashboard/health-trend', {
    params: Object.keys(params).length > 0 ? params : undefined
  })
}
