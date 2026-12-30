import type {
  DashboardCategoryStat,
  DashboardHealthTrendResponse,
  DashboardSourceCapacity
} from '@/api/dashboard'
import type {DashboardChartOption} from './echarts'
import {getCapacityLevel, getFileCategoryMeta, resolveCapacityUsagePercent} from './dashboard'
import {formatBytes} from './storageSource'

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
type PieDatum = {name: string; value: number; itemStyle: {color: string}; countPercent: number; sizePercent: number}
type TooltipRecord = {name?: string; value?: number; data?: Record<string, unknown>}

const TREND_SERIES_COLORS = ['#409EFF', '#67C23A', '#E6A23C', '#9B59B6', '#14B8A6', '#F56C6C', '#909399']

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
  if (datum.overQuota) {
    return `${record.name}<br/>超配额（已用 ${formatBytes(datum.usedBytes)} / 总容量 ${formatBytes(datum.totalBytes)}）`
  }
  if (!datum.capacityKnown) {
    return `${record.name}<br/>未设配额：已用 ${formatBytes(datum.usedBytes)} / 纳管 ${formatBytes(datum.managedFileBytes)}`
  }
  return `${record.name}<br/>${datum.value ?? 0}%（已用 ${formatBytes(datum.usedBytes)} / 总容量 ${formatBytes(datum.totalBytes)}）`
}

function formatTypeTooltip(params: unknown, metric: TypeDistributionMetric): string {
  const record = pickTooltipRecord(params)
  if (!record?.name) {
    return ''
  }
  const percent = metric === 'size' ? record.data?.sizePercent : record.data?.countPercent
  const amount = metric === 'size' ? formatBytes(record.value) : `${record.value ?? 0} 个文件`
  return `${record.name}<br/>${amount}（${percent ?? 0}%）`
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
    const datum: CapacityDatum & {itemStyle: {color: string; borderRadius: number[]}} = {
      value: percent == null ? 0 : Math.min(100, Math.max(0, percent)),
      itemStyle: {color: level.color, borderRadius: [6, 6, 0, 0]},
      capacityKnown: percent != null,
      overQuota: source.overQuota,
      totalBytes: source.totalBytes,
      usedBytes: source.usedBytes,
      managedFileBytes: source.managedFileBytes
    }
    return datum
  })
  return {
    tooltip: {trigger: 'axis', axisPointer: {type: 'shadow'}, formatter: formatCapacityTooltip},
    grid: {left: 16, right: 16, top: 24, bottom: 8, outerBoundsMode: 'same', outerBoundsContain: 'axisLabel'},
    xAxis: {
      type: 'category',
      data: names,
      axisLabel: {interval: 0, rotate: names.length > 6 ? 30 : 0}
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
 * 构建存储源响应延迟趋势折线图配置（按源分色，首个有采样源附带降级阈值 markLine）
 */
export function buildHealthTrendOption(
  response: DashboardHealthTrendResponse
): DashboardChartOption {
  const threshold = response.degradedLatencyThresholdMs
  const markLineIndex = response.series.findIndex((item) => item.points.length > 0)
  const series = response.series.map((item, index) => {
    const points: Array<[string, number]> = item.points.map((point) => [point.sampledAt, point.latencyMs])
    const markLine =
      index === markLineIndex
        ? {
            silent: true,
            symbol: 'none',
            lineStyle: {type: 'dashed' as const, color: '#F56C6C', width: 1},
            label: {formatter: `降级阈值 ${threshold} ms`, position: 'insideEndTop' as const},
            data: [{yAxis: threshold}]
          }
        : undefined
    return {
      name: item.storageSourceName || `存储源 #${item.storageSourceId}`,
      type: 'line' as const,
      smooth: true,
      showSymbol: item.points.length <= 1,
      lineStyle: {width: 2},
      itemStyle: {color: TREND_SERIES_COLORS[index % TREND_SERIES_COLORS.length]},
      data: points,
      ...(markLine ? {markLine} : {})
    }
  })
  return {
    tooltip: {trigger: 'axis'},
    legend: {show: response.series.length > 0, type: 'scroll', top: 0},
    grid: {left: 16, right: 20, top: 36, bottom: 12, outerBoundsMode: 'same', outerBoundsContain: 'axisLabel'},
    xAxis: {type: 'time', axisLabel: {hideOverlap: true}},
    yAxis: {type: 'value', min: 0, name: '延迟 (ms)', axisLabel: {formatter: '{value} ms'}},
    series
  }
}
