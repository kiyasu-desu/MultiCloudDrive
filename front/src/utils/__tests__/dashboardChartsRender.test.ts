import {describe, expect, it} from 'vitest'
import {SVGRenderer} from 'echarts/renderers'
import type {
  DashboardCategoryStat,
  DashboardHealthTrendResponse,
  DashboardSourceCapacity
} from '@/api/dashboard'
import {echarts, type DashboardChartOption} from '../echarts'
import {
  buildCapacityWaterlineOption,
  buildHealthTrendOption,
  buildTypeDistributionOption
} from '../dashboardCharts'

// 仅在测试文件内注册 SVGRenderer，绝不污染生产 echarts.ts 的 Canvas 按需注册
echarts.use([SVGRenderer])

function renderOptionToSvg(option: DashboardChartOption): string {
  const chart = echarts.init(null, null, {
    renderer: 'svg',
    ssr: true,
    width: 640,
    height: 320
  })
  try {
    chart.setOption({...option, animation: false})
    return chart.renderToSVGString()
  } finally {
    chart.dispose()
  }
}

describe('dashboard charts real ECharts 6 SVG smoke tests', () => {
  it('renders degraded threshold markLine even when all samples are well below threshold and first source is hidden', () => {
    const response: DashboardHealthTrendResponse = {
      window: '24h',
      from: '2026-12-29T02:00:00Z',
      to: '2026-12-30T02:00:00Z',
      limitPerSource: 60,
      degradedLatencyThresholdMs: 1500,
      series: [
        {
          storageSourceId: 1,
          storageSourceName: '本地主盘',
          sourceType: 'LOCAL',
          priorityWeight: 80,
          healthStatus: 'ONLINE',
          totalSampleCount: 2,
          onlineCount: 2,
          degradedCount: 0,
          offlineCount: 0,
          availabilityPercent: 100,
          avgLatencyMs: 60,
          maxLatencyMs: 80,
          truncated: false,
          points: [
            {sampledAt: '2026-12-29T10:00:00Z', probeStatus: 'ONLINE', latencyMs: 40, usedBytes: 100},
            {sampledAt: '2026-12-29T12:00:00Z', probeStatus: 'ONLINE', latencyMs: 80, usedBytes: 120}
          ]
        },
        {
          storageSourceId: 2,
          storageSourceName: '离线备份盘',
          sourceType: 'S3',
          priorityWeight: 50,
          healthStatus: 'OFFLINE',
          totalSampleCount: 1,
          onlineCount: 0,
          degradedCount: 0,
          offlineCount: 1,
          availabilityPercent: 0,
          avgLatencyMs: 5,
          maxLatencyMs: 5,
          truncated: false,
          points: [{sampledAt: '2026-12-29T14:00:00Z', probeStatus: 'OFFLINE', latencyMs: 5, usedBytes: 50}]
        }
      ]
    }
    const option = buildHealthTrendOption(response)
    const svg = renderOptionToSvg(option)

    expect(svg).toContain('<svg')
    expect(svg).toContain('降级阈值 1500 ms')
    expect(svg).toContain('#F56C6C')

    const hiddenFirstOption: DashboardChartOption = {
      ...option,
      legend: {
        ...(option.legend && !Array.isArray(option.legend) ? option.legend : {}),
        selected: {本地主盘: false}
      }
    }
    const hiddenFirstSvg = renderOptionToSvg(hiddenFirstOption)
    expect(hiddenFirstSvg).toContain('<svg')
    expect(hiddenFirstSvg).toContain('降级阈值 1500 ms')
  })

  it('renders capacity waterline and type distribution charts without runtime errors', () => {
    const sources: DashboardSourceCapacity[] = [
      {
        id: 1,
        name: '本地主盘',
        sourceType: 'LOCAL',
        priorityWeight: 80,
        healthStatus: 'ONLINE',
        lastLatencyMs: 10,
        lastProbedAt: '2026-12-30T00:00:00Z',
        totalBytes: 1000,
        usedBytes: 425,
        managedFileCount: 3,
        managedFileBytes: 300,
        capacityKnown: true,
        usagePercent: 42.5,
        overQuota: false
      },
      {
        id: 2,
        name: '未设配额对象存储',
        sourceType: 'S3',
        priorityWeight: 60,
        healthStatus: 'DEGRADED',
        lastLatencyMs: 50,
        lastProbedAt: '2026-12-30T00:00:00Z',
        totalBytes: 0,
        usedBytes: 128,
        managedFileCount: 1,
        managedFileBytes: 128,
        capacityKnown: false,
        usagePercent: null,
        overQuota: false
      },
      {
        id: 3,
        name: '超配额归档盘',
        sourceType: 'WEBDAV',
        priorityWeight: 40,
        healthStatus: 'OFFLINE',
        lastLatencyMs: 90,
        lastProbedAt: '2026-12-30T00:00:00Z',
        totalBytes: 100,
        usedBytes: 150,
        managedFileCount: 2,
        managedFileBytes: 150,
        capacityKnown: true,
        usagePercent: 100,
        overQuota: true
      }
    ]
    const categories: DashboardCategoryStat[] = [
      {category: 'DOCUMENT', label: '文档', fileCount: 2, totalBytes: 600, countPercent: 66.7, sizePercent: 60},
      {category: 'IMAGE', label: '图片', fileCount: 1, totalBytes: 400, countPercent: 33.3, sizePercent: 40}
    ]

    const capacitySvg = renderOptionToSvg(buildCapacityWaterlineOption(sources))
    expect(capacitySvg).toContain('<svg')
    expect(capacitySvg).toContain('未设配额')

    const typeSvg = renderOptionToSvg(buildTypeDistributionOption(categories, 'size'))
    expect(typeSvg).toContain('<svg')
    expect(typeSvg).toContain('文档')
  })
})
