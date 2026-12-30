import {HEALTH_TREND_WINDOWS, type FileCategory, type HealthTrendWindow} from '@/api/dashboard'
import type {SelectOption, StatusBadgeMeta} from './recycleSnapshot'
import {calcUsagePercent} from './storageSource'

/**
 * 容量水位偏高预警阈值（百分比）
 */
export const CAPACITY_WARNING_THRESHOLD_PERCENT = 75

/**
 * 容量水位高水位告警阈值（百分比）
 */
export const CAPACITY_CRITICAL_THRESHOLD_PERCENT = 90

/**
 * 文件类型语义分类展示元信息
 */
export interface FileCategoryMeta {
  value: FileCategory
  label: string
  color: string
}

/**
 * 7 大文件类型语义分类固定展示顺序
 */
export const FILE_CATEGORY_ORDER: readonly FileCategory[] = ['DOCUMENT', 'IMAGE', 'VIDEO', 'AUDIO', 'ARCHIVE', 'CODE', 'OTHER']

/**
 * 文件类型语义分类中文标签与色板
 */
export const FILE_CATEGORY_META: Record<FileCategory, FileCategoryMeta> = {
  DOCUMENT: {value: 'DOCUMENT', label: '文档', color: '#409EFF'},
  IMAGE: {value: 'IMAGE', label: '图片', color: '#67C23A'},
  VIDEO: {value: 'VIDEO', label: '视频', color: '#E6A23C'},
  AUDIO: {value: 'AUDIO', label: '音频', color: '#9B59B6'},
  ARCHIVE: {value: 'ARCHIVE', label: '压缩包', color: '#F56C6C'},
  CODE: {value: 'CODE', label: '代码', color: '#14B8A6'},
  OTHER: {value: 'OTHER', label: '其他', color: '#909399'}
}

/**
 * 安全获取文件类型语义分类元信息，缺失或未知枚举回退至 OTHER
 */
export function getFileCategoryMeta(category: string | null | undefined): FileCategoryMeta {
  if (!category || !Object.prototype.hasOwnProperty.call(FILE_CATEGORY_META, category)) {
    return FILE_CATEGORY_META.OTHER
  }
  return FILE_CATEGORY_META[category as FileCategory]
}

/**
 * 容量水位警戒分级标识
 */
export type CapacityLevel = 'unknown' | 'normal' | 'warning' | 'critical' | 'overQuota'

/**
 * 容量水位警戒分级展示元信息
 */
export interface CapacityLevelMeta extends StatusBadgeMeta {
  level: CapacityLevel
  color: string
}

/**
 * 容量水位警戒分级元信息字典
 */
export const CAPACITY_LEVEL_META: Record<CapacityLevel, CapacityLevelMeta> = {
  unknown: {level: 'unknown', label: '未设配额', tagType: 'info', color: '#909399'},
  normal: {level: 'normal', label: '水位正常', tagType: 'success', color: '#67C23A'},
  warning: {level: 'warning', label: '水位预警', tagType: 'warning', color: '#E6A23C'},
  critical: {level: 'critical', label: '高水位告警', tagType: 'danger', color: '#F56C6C'},
  overQuota: {level: 'overQuota', label: '超配额预警', tagType: 'danger', color: '#C45656'}
}

/**
 * 容量水位分级判定输入（仅需容量相关字段）
 */
export interface CapacityLevelInput {
  capacityKnown?: boolean | null
  totalBytes?: number | null
  usedBytes?: number | null
  usagePercent?: number | null
  overQuota?: boolean | null
}

/**
 * 解析单源有效容量使用率（容量未知时返回 null，缺省 usagePercent 时按字节推导）
 */
export function resolveCapacityUsagePercent(input: CapacityLevelInput): number | null {
  const capacityKnown = input.capacityKnown ?? (typeof input.totalBytes === 'number' && input.totalBytes > 0)
  if (!capacityKnown) {
    return null
  }
  if (typeof input.usagePercent === 'number' && Number.isFinite(input.usagePercent)) {
    return input.usagePercent
  }
  const {totalBytes, usedBytes} = input
  if (typeof totalBytes !== 'number' || !Number.isFinite(totalBytes) || totalBytes <= 0) {
    return null
  }
  if (typeof usedBytes !== 'number' || !Number.isFinite(usedBytes) || usedBytes < 0) {
    return null
  }
  return calcUsagePercent(usedBytes, totalBytes)
}

/**
 * 格式化平均响应延迟（保留 1 位小数并去除尾随 .0，非法或空值返回 '--'）
 */
export function formatAverageLatency(latencyMs: number | null | undefined): string {
  if (latencyMs == null || !Number.isFinite(latencyMs) || latencyMs < 0) {
    return '--'
  }
  const rounded = Math.round(latencyMs * 10) / 10
  const formatted = Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(1)
  return `${formatted} ms`
}

/**
 * 判定单源容量水位警戒分级（未设配额、超配额、预警、告警与正常）
 */
export function getCapacityLevel(input: CapacityLevelInput): CapacityLevelMeta {
  if (input.overQuota === true) {
    return CAPACITY_LEVEL_META.overQuota
  }
  const percent = resolveCapacityUsagePercent(input)
  if (percent == null) {
    return CAPACITY_LEVEL_META.unknown
  }
  if (percent >= CAPACITY_CRITICAL_THRESHOLD_PERCENT) {
    return CAPACITY_LEVEL_META.critical
  }
  return percent >= CAPACITY_WARNING_THRESHOLD_PERCENT
    ? CAPACITY_LEVEL_META.warning
    : CAPACITY_LEVEL_META.normal
}

/**
 * 健康趋势时间窗口下拉选项
 */
const HEALTH_TREND_WINDOW_LABELS: Record<HealthTrendWindow, string> = {
  '1h': '最近 1 小时', '6h': '最近 6 小时', '24h': '最近 24 小时', '7d': '最近 7 天', '30d': '最近 30 天'
}

export const HEALTH_TREND_WINDOW_OPTIONS: SelectOption<HealthTrendWindow>[] = HEALTH_TREND_WINDOWS.map(
  (value) => ({value, label: HEALTH_TREND_WINDOW_LABELS[value]})
)
