import {describe, expect, it, vi} from 'vitest'
import type {
  DashboardCategoryStat,
  DashboardHealthTrendResponse,
  DashboardSourceCapacity,
  DashboardSourceHealthSeries
} from '@/api/dashboard'

const echartsMocks = vi.hoisted(() => {
  const markers = {
    BarChart: {name: 'BarChart'},
    PieChart: {name: 'PieChart'},
    LineChart: {name: 'LineChart'},
    TooltipComponent: {name: 'TooltipComponent'},
    LegendComponent: {name: 'LegendComponent'},
    GridComponent: {name: 'GridComponent'},
    MarkLineComponent: {name: 'MarkLineComponent'},
    CanvasRenderer: {name: 'CanvasRenderer'}
  }
  return {use: vi.fn(), ...markers}
})

vi.mock('echarts/core', () => ({use: echartsMocks.use}))
vi.mock('echarts/charts', () => ({
  BarChart: echartsMocks.BarChart,
  PieChart: echartsMocks.PieChart,
  LineChart: echartsMocks.LineChart
}))
vi.mock('echarts/components', () => ({
  TooltipComponent: echartsMocks.TooltipComponent,
  LegendComponent: echartsMocks.LegendComponent,
  GridComponent: echartsMocks.GridComponent,
  MarkLineComponent: echartsMocks.MarkLineComponent
}))
vi.mock('echarts/renderers', () => ({CanvasRenderer: echartsMocks.CanvasRenderer}))

import {
  CAPACITY_LEVEL_META,
  FILE_CATEGORY_META,
  FILE_CATEGORY_ORDER,
  HEALTH_TREND_WINDOW_OPTIONS,
  getCapacityLevel,
  getFileCategoryMeta,
  resolveCapacityUsagePercent
} from '../dashboard'
import {
  buildCapacityWaterlineOption,
  buildHealthTrendOption,
  buildTypeDistributionOption
} from '../dashboardCharts'

function makeSource(overrides: Partial<DashboardSourceCapacity> = {}): DashboardSourceCapacity {
  return {
    name: '本地主盘',
    totalBytes: 1000,
    usedBytes: 425,
    managedFileBytes: 300,
    capacityKnown: true,
    usagePercent: 42.5,
    overQuota: false,
    ...overrides
  } as DashboardSourceCapacity
}

function makeSeries(overrides: Partial<DashboardSourceHealthSeries> = {}): DashboardSourceHealthSeries {
  return {
    storageSourceId: 1,
    storageSourceName: '无采样源',
    points: [],
    ...overrides
  } as DashboardSourceHealthSeries
}

function makeTrend(series: DashboardSourceHealthSeries[]): DashboardHealthTrendResponse {
  return {degradedLatencyThresholdMs: 1500, series} as DashboardHealthTrendResponse
}

describe('dashboard metadata and safe lookups', () => {
  it('registers only the required ECharts modules through echarts/core', async () => {
    await import('../echarts')

    expect(echartsMocks.use).toHaveBeenCalledTimes(1)
    expect(echartsMocks.use.mock.calls[0][0]).toEqual([
      echartsMocks.BarChart,
      echartsMocks.PieChart,
      echartsMocks.LineChart,
      echartsMocks.TooltipComponent,
      echartsMocks.LegendComponent,
      echartsMocks.GridComponent,
      echartsMocks.MarkLineComponent,
      echartsMocks.CanvasRenderer
    ])
  })

  it('exposes 7 file categories in fixed order and falls back safely', () => {
    expect(FILE_CATEGORY_ORDER).toEqual(['DOCUMENT', 'IMAGE', 'VIDEO', 'AUDIO', 'ARCHIVE', 'CODE', 'OTHER'])
    expect(FILE_CATEGORY_ORDER.every((key) => Boolean(FILE_CATEGORY_META[key].color))).toBe(true)
    expect(getFileCategoryMeta('IMAGE')).toEqual(FILE_CATEGORY_META.IMAGE)
    expect(getFileCategoryMeta('UNKNOWN')).toEqual(FILE_CATEGORY_META.OTHER)
    expect(getFileCategoryMeta('toString')).toEqual(FILE_CATEGORY_META.OTHER)
    expect(getFileCategoryMeta(null)).toEqual(FILE_CATEGORY_META.OTHER)
  })

  it('classifies capacity levels across unknown, thresholds, derived percent and over-quota', () => {
    expect(getCapacityLevel({capacityKnown: false, totalBytes: 0, usagePercent: null})).toBe(CAPACITY_LEVEL_META.unknown)
    expect(getCapacityLevel({capacityKnown: true, totalBytes: 100, usedBytes: 74, usagePercent: 74.9})).toBe(CAPACITY_LEVEL_META.normal)
    expect(getCapacityLevel({capacityKnown: true, totalBytes: 100, usedBytes: 75, usagePercent: 75})).toBe(CAPACITY_LEVEL_META.warning)
    expect(getCapacityLevel({capacityKnown: true, totalBytes: 100, usedBytes: 90, usagePercent: 90})).toBe(CAPACITY_LEVEL_META.critical)
    expect(getCapacityLevel({capacityKnown: true, totalBytes: 100, usedBytes: 50, usagePercent: null})).toBe(CAPACITY_LEVEL_META.normal)
    expect(getCapacityLevel({capacityKnown: true, totalBytes: 100, usedBytes: 120, usagePercent: 100, overQuota: true})).toBe(CAPACITY_LEVEL_META.overQuota)
    expect(getCapacityLevel({capacityKnown: true, totalBytes: 100, usedBytes: 0, usagePercent: Number.NaN})).toBe(CAPACITY_LEVEL_META.normal)
    expect(resolveCapacityUsagePercent({totalBytes: 100, usedBytes: 80})).toBe(80)
  })

  it('exposes the 5 health trend windows in backend order', () => {
    expect(HEALTH_TREND_WINDOW_OPTIONS.map((item) => item.value)).toEqual(['1h', '6h', '24h', '7d', '30d'])
  })
})

describe('dashboard chart option builders', () => {
  it('builds capacity waterline option with unknown and over-quota bars highlighted', () => {
    const option = buildCapacityWaterlineOption([
      makeSource(),
      makeSource({name: '对象桶', capacityKnown: false, totalBytes: 0, usagePercent: null, usedBytes: 128}),
      makeSource({name: '归档盘', totalBytes: 100, usedBytes: 120, usagePercent: 100, overQuota: true}),
      makeSource({name: '推导盘', capacityKnown: undefined, totalBytes: 100, usedBytes: 90, usagePercent: null})
    ]) as Record<string, any>
    const bars = option.series[0].data as Record<string, any>[]

    expect(option.xAxis.data).toEqual(['本地主盘', '对象桶', '归档盘', '推导盘'])
    expect(bars.map((bar) => bar.value)).toEqual([42.5, 0, 100, 90])
    expect(bars.map((bar) => bar.itemStyle.color)).toEqual([
      CAPACITY_LEVEL_META.normal.color,
      CAPACITY_LEVEL_META.unknown.color,
      CAPACITY_LEVEL_META.overQuota.color,
      CAPACITY_LEVEL_META.critical.color
    ])
    expect(option.tooltip.formatter({name: '本地主盘', data: bars[0]})).toContain('42.5%')
    expect(option.tooltip.formatter({name: '对象桶', data: bars[1]})).toContain('未设配额')
    expect(option.tooltip.formatter({name: '归档盘', data: bars[2]})).toContain('超配额')
    expect(option.tooltip.formatter({name: '推导盘', data: bars[3]})).toContain('90%')
    expect(option.tooltip.formatter(null)).toBe('')
    expect(buildCapacityWaterlineOption([]).series).toEqual([expect.objectContaining({data: []})])
  })

  it('builds type distribution donut option for size and count metrics and filters zero values', () => {
    const categories = [
      {category: 'DOCUMENT', label: '文档', fileCount: 2, totalBytes: 6000, countPercent: 66.7, sizePercent: 60},
      {category: 'IMAGE', label: '图片', fileCount: 1, totalBytes: 4000, countPercent: 33.3, sizePercent: 40},
      {category: 'VIDEO', label: '视频', fileCount: 0, totalBytes: 0, countPercent: 0, sizePercent: 0}
    ] as DashboardCategoryStat[]
    const sizeOption = buildTypeDistributionOption(categories, 'size') as Record<string, any>
    const countOption = buildTypeDistributionOption(categories, 'count') as Record<string, any>

    expect(sizeOption.series[0].name).toBe('占用空间分布')
    expect(countOption.series[0].name).toBe('文件数量分布')
    expect(sizeOption.series[0].data.map((item: Record<string, any>) => item.value)).toEqual([6000, 4000])
    expect(countOption.series[0].data.map((item: Record<string, any>) => item.value)).toEqual([2, 1])
    expect(sizeOption.series[0].data[0].itemStyle.color).toBe(FILE_CATEGORY_META.DOCUMENT.color)
    const sizeTooltip = sizeOption.tooltip.formatter({name: '文档', value: 6000, data: {sizePercent: 60}})
    const countTooltip = countOption.tooltip.formatter({name: '文档', value: 2, data: {countPercent: 66.7}})
    expect(sizeTooltip).toContain('5.86 KB')
    expect(sizeTooltip).toContain('60%')
    expect(countTooltip).toContain('2 个')
    expect(countTooltip).toContain('66.7%')
    expect(buildTypeDistributionOption([], 'size').series).toEqual([expect.objectContaining({data: []})])
  })

  it('builds health trend option with degraded markLine on the first non-empty source', () => {
    const option = buildHealthTrendOption(
      makeTrend([
        makeSeries(),
        makeSeries({
          storageSourceId: 2,
          storageSourceName: '对象桶',
          points: [
            {sampledAt: '2026-12-30T00:00:00Z', probeStatus: 'ONLINE', latencyMs: 400, usedBytes: 10},
            {sampledAt: '2026-12-30T01:00:00Z', probeStatus: 'DEGRADED', latencyMs: 1500, usedBytes: 20}
          ]
        }),
        makeSeries({
          storageSourceId: 3,
          storageSourceName: '网盘桥接',
          points: [{sampledAt: '2026-12-30T02:00:00Z', probeStatus: 'ONLINE', latencyMs: 80, usedBytes: 5}]
        })
      ])
    ) as Record<string, any>
    const series = option.series as Record<string, any>[]

    expect(series.map((item) => item.name)).toEqual(['无采样源', '对象桶', '网盘桥接'])
    expect(series[0].data).toEqual([])
    expect(series[0].markLine).toBeUndefined()
    expect(series[1].data).toEqual([
      ['2026-12-30T00:00:00Z', 400],
      ['2026-12-30T01:00:00Z', 1500]
    ])
    expect(series[1].markLine.data[0].yAxis).toBe(1500)
    expect(series[1].markLine.label.formatter).toContain('1500 ms')
    expect(series[1].itemStyle.color).toBe('#67C23A')
    expect(series[2].markLine).toBeUndefined()
    expect(option.yAxis.min).toBe(0)
  })

  it('handles health trend responses with no series or only empty samples', () => {
    const emptyOption = buildHealthTrendOption(makeTrend([])) as Record<string, any>
    expect(emptyOption.series).toEqual([])
    expect(emptyOption.legend.show).toBe(false)

    const noSampleOption = buildHealthTrendOption(makeTrend([makeSeries({storageSourceName: ''})])) as Record<string, any>
    expect(noSampleOption.series[0].name).toBe('存储源 #1')
    expect(noSampleOption.series[0].markLine).toBeUndefined()
  })
})
