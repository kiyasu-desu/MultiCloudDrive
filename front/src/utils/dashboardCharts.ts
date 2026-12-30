import type {
  DashboardCategoryStat,
  DashboardHealthTrendResponse,
  DashboardSourceCapacity
} from '@/api/dashboard'
import type {HealthStatus} from '@/api/sources'
import type {DashboardChartOption} from './echarts'
import {getCapacityLevel, getFileCategoryMeta, resolveCapacityUsagePercent} from './dashboard'
import {formatBytes, formatDateTime, formatLatency, getHealthStatusMeta} from './storageSource'

/**
 * 文件类型分布统计维度
 */
export type TypeDistributionMetric = 'size' | 'count'

type CapacityDatum = {
  value: number
  capacityKnown: boolean
  overQuota: boolean
  totalBytes: number
  usedBytes: number
  managedFileBytes: number
}
type CapacityBarDatum = CapacityDatum & {
  itemStyle: {color: string; borderRadius: number[]}
  label?: {show: boolean; position: 'top'; formatter: string; color: string; fontSize: number}
}
type PieDatum = {name: string; value: number; itemStyle: {color: string}; countPercent: number; sizePercent: number}
type HealthTrendPointDatum = {
  value: [string, number]
  probeStatus: HealthStatus
  usedBytes: number
  symbol?: 'diamond' | 'circle'
  symbolSize?: number
  itemStyle?: {color: string}
}
type TooltipRecord = {
  name?: string
  seriesName?: string
  value?: unknown
  data?: Record<string, unknown>
}

const DEGRADED_THRESHOLD_SERIES_NAME = '__degraded_threshold__'
const TREND_SERIES_COLORS = ['#409EFF', '#67C23A', '#E6A23C', '#9B59B6', '#14B8A6', '#F56C6C', '#909399']

/**
 * 转义 HTML 特殊字符，防止 ECharts 自定义 Tooltip 字符串触发 DOM XSS
 */
export function escapeHtml(value: unknown): string {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function pickTooltipRecord(params: unknown): TooltipRecord | null {
  const record = (Array.isArray(params) ? params[0] : params) as TooltipRecord | null | undefined
  return record && typeof record === 'object' ? record : null
}

function formatCapacityTooltip(params: unknown): string {
  const record = pickTooltipRecord(params)
  const datum = record?.data as Partial<CapacityDatum> | undefined
  if (!record?.name || !datum) {
    return ''
  }
  const safeName = escapeHtml(record.name)
  if (datum.overQuota) {
    return `${safeName}<br/>超配额（已用 ${formatBytes(datum.usedBytes)} / 总容量 ${formatBytes(datum.totalBytes)}）`
  }
  if (!datum.capacityKnown) {
    return `${safeName}<br/>未设配额：已用 ${formatBytes(datum.usedBytes)} / 纳管 ${formatBytes(datum.managedFileBytes)}`
  }
  return `${safeName}<br/>${datum.value ?? 0}%（已用 ${formatBytes(datum.usedBytes)} / 总容量 ${formatBytes(datum.totalBytes)}）`
}

function formatTypeTooltip(params: unknown, metric: TypeDistributionMetric): string {
  const record = pickTooltipRecord(params)
  if (!record?.name) {
    return ''
  }
  const safeName = escapeHtml(record.name)
  const numericValue = typeof record.value === 'number' ? record.value : null
  const percent = metric === 'size' ? record.data?.sizePercent : record.data?.countPercent
  const amount = metric === 'size' ? formatBytes(numericValue) : `${numericValue ?? 0} 个文件`
  return `${safeName}<br/>${amount}（${percent ?? 0}%）`
}

function extractTooltipTuple(item: TooltipRecord): unknown[] | null {
  if (Array.isArray(item.value)) {
    return item.value
  }
  if (item.data && Array.isArray(item.data.value)) {
    return item.data.value
  }
  return null
}

function formatHealthTrendTooltip(params: unknown): string {
  const rawList = Array.isArray(params) ? params : params ? [params] : []
  const items = rawList.filter((entry): entry is TooltipRecord => {
    if (!entry || typeof entry !== 'object') {
      return false
    }
    return (entry as TooltipRecord).seriesName !== DEGRADED_THRESHOLD_SERIES_NAME
  })
  if (items.length === 0) {
    return ''
  }
  const firstTuple = extractTooltipTuple(items[0])
  const rawTime = firstTuple && typeof firstTuple[0] === 'string' ? firstTuple[0] : null
  const lines = [escapeHtml(formatDateTime(rawTime))]
  for (const item of items) {
    const tuple = extractTooltipTuple(item)
    const rawLatency = tuple ? Number(tuple[1]) : Number.NaN
    const latencyText = formatLatency(Number.isFinite(rawLatency) ? rawLatency : null)
    const safeSeriesName = escapeHtml(item.seriesName || '')
    const rawStatus = item.data?.probeStatus
    if (typeof rawStatus === 'string' && rawStatus) {
      const statusLabel = escapeHtml(getHealthStatusMeta(rawStatus).label)
      lines.push(`${safeSeriesName}：${latencyText}（${statusLabel}）`)
    } else {
      lines.push(`${safeSeriesName}：${latencyText}`)
    }
  }
  return lines.join('<br/>')
}

/**
 * 构建多源容量水位柱状图配置（未设配额显示 0 并独立着色，超配额按警戒色标记）
 */
export function buildCapacityWaterlineOption(
  sources: ReadonlyArray<DashboardSourceCapacity>
): DashboardChartOption {
  const names = sources.map((source) => source.name)
  const bars = sources.map((source) => {
    const level = getCapacityLevel(source)
    const percent = resolveCapacityUsagePercent(source)
    const datum: CapacityBarDatum = {
      value: percent == null ? 0 : Math.min(100, Math.max(0, percent)),
      itemStyle: {color: level.color, borderRadius: [6, 6, 0, 0]},
      capacityKnown: percent != null,
      overQuota: source.overQuota,
      totalBytes: source.totalBytes,
      usedBytes: source.usedBytes,
      managedFileBytes: source.managedFileBytes,
      ...(percent == null
        ? {
            label: {
              show: true,
              position: 'top' as const,
              formatter: '未设配额',
              color: '#909399',
              fontSize: 11
            }
          }
        : {})
    }
    return datum
  })
  return {
    tooltip: {trigger: 'axis', axisPointer: {type: 'shadow'}, formatter: formatCapacityTooltip},
    grid: {left: 16, right: 16, top: 24, bottom: 8, outerBoundsMode: 'same', outerBoundsContain: 'axisLabel'},
    xAxis: {
      type: 'category',
      data: names,
      axisLabel: {interval: 0, rotate: names.length > 6 ? 30 : 0, width: 96, overflow: 'truncate' as const}
    },
    yAxis: {type: 'value', min: 0, max: 100, axisLabel: {formatter: '{value}%'}},
    series: [{name: '容量使用率', type: 'bar', barMaxWidth: 44, data: bars}]
  }
}

/**
 * 构建 7 大文件类型分布环形图配置（支持按占用空间或按文件数量切换，过滤零值分类）
 */
export function buildTypeDistributionOption(
  categories: ReadonlyArray<DashboardCategoryStat>,
  metric: TypeDistributionMetric = 'size'
): DashboardChartOption {
  const data: PieDatum[] = categories
    .map((stat) => {
      const meta = getFileCategoryMeta(stat.category)
      const rawValue = metric === 'size' ? stat.totalBytes : stat.fileCount
      return {
        name: stat.label || meta.label,
        value: Number.isFinite(rawValue) && rawValue > 0 ? rawValue : 0,
        itemStyle: {color: meta.color},
        countPercent: stat.countPercent,
        sizePercent: stat.sizePercent
      }
    })
    .filter((item) => item.value > 0)
  return {
    tooltip: {trigger: 'item', formatter: (params: unknown) => formatTypeTooltip(params, metric)},
    legend: {type: 'scroll', bottom: 0, icon: 'circle'},
    series: [
      {
        name: metric === 'size' ? '占用空间分布' : '文件数量分布',
        type: 'pie',
        radius: ['54%', '76%'],
        center: ['50%', '44%'],
        avoidLabelOverlap: true,
        itemStyle: {borderRadius: 4, borderColor: '#ffffff', borderWidth: 1},
        label: {formatter: '{b} {d}%'},
        data
      }
    ]
  }
}

/**
 * 构建存储源响应延迟趋势折线图配置（独立静默降级阈值参考线、异常点高亮与时间窗轴对齐）
 */
export function buildHealthTrendOption(
  response: DashboardHealthTrendResponse
): DashboardChartOption {
  const threshold = response.degradedLatencyThresholdMs
  const hasThreshold = typeof threshold === 'number' && Number.isFinite(threshold) && threshold > 0
  const hasSamples = response.series.some((item) => item.points.length > 0)
  const sourceLegendNames = response.series.map(
    (item) => item.storageSourceName || `存储源 #${item.storageSourceId}`
  )
  const series: NonNullable<DashboardChartOption['series']> = response.series.map((item, index) => {
    const hasAbnormal = item.points.some(
      (point) => point.probeStatus === 'OFFLINE' || point.probeStatus === 'DEGRADED'
    )
    const points: HealthTrendPointDatum[] = item.points.map((point) => {
      const base: HealthTrendPointDatum = {
        value: [point.sampledAt, point.latencyMs],
        probeStatus: point.probeStatus,
        usedBytes: point.usedBytes
      }
      if (point.probeStatus === 'OFFLINE') {
        return {...base, symbol: 'diamond', symbolSize: 9, itemStyle: {color: '#F56C6C'}}
      }
      if (point.probeStatus === 'DEGRADED') {
        return {...base, symbol: 'circle', symbolSize: 7, itemStyle: {color: '#E6A23C'}}
      }
      if (item.points.length > 1 && hasAbnormal) {
        return {...base, symbolSize: 0}
      }
      return base
    })
    return {
      name: sourceLegendNames[index],
      type: 'line' as const,
      smooth: true,
      showSymbol: item.points.length <= 1 || hasAbnormal,
      lineStyle: {width: 2},
      itemStyle: {color: TREND_SERIES_COLORS[index % TREND_SERIES_COLORS.length]},
      data: points
    }
  })

  if (hasThreshold && hasSamples) {
    series.push({
      name: DEGRADED_THRESHOLD_SERIES_NAME,
      type: 'line' as const,
      silent: true,
      showSymbol: false,
      tooltip: {show: false},
      data: [],
      markLine: {
        silent: true,
        symbol: 'none',
        lineStyle: {type: 'dashed' as const, color: '#F56C6C', width: 1},
        label: {formatter: `降级阈值 ${threshold} ms`, position: 'insideEndTop' as const},
        data: [{yAxis: threshold}]
      }
    })
  }

  const fromMs = response.from ? Date.parse(response.from) : Number.NaN
  const toMs = response.to ? Date.parse(response.to) : Number.NaN
  const hasValidWindow = Number.isFinite(fromMs) && Number.isFinite(toMs) && fromMs < toMs

  return {
    tooltip: {trigger: 'axis', formatter: formatHealthTrendTooltip},
    legend: {show: sourceLegendNames.length > 0, type: 'scroll', top: 0, data: sourceLegendNames},
    grid: {left: 16, right: 20, top: 56, bottom: 12, outerBoundsMode: 'same', outerBoundsContain: 'all'},
    xAxis: {
      type: 'time',
      axisLabel: {hideOverlap: true},
      ...(hasValidWindow ? {min: fromMs, max: toMs} : {})
    },
    yAxis: {
      type: 'value',
      min: 0,
      name: '延迟 (ms)',
      axisLabel: {formatter: '{value} ms'},
      ...(hasThreshold
        ? {
            max: ({max}: {max: number}) =>
              Math.ceil((Math.max(Number.isFinite(max) && max > 0 ? max : 0, threshold) * 11) / 10)
          }
        : {})
    },
    series
  }
}
