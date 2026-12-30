// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from 'vitest'
import {mount} from '@vue/test-utils'
import {defineComponent, h} from 'vue'
import type {
  DashboardHealthTrendResponse,
  DashboardSourceHealthSeries
} from '@/api/dashboard'
import type {HealthStatus} from '@/api/sources'

const mocks = vi.hoisted(() => ({
  init: vi.fn()
}))

vi.mock('@/utils/echarts', () => ({echarts: {init: mocks.init}}))

import HealthTrendCard from '../HealthTrendCard.vue'
import EChartCanvas from '../EChartCanvas.vue'

const chartInstance = {setOption: vi.fn(), resize: vi.fn(), dispose: vi.fn()}

const ElCardStub = defineComponent({
  name: 'ElCard',
  setup(_, {slots}) {
    return () => h('section', {class: 'el-card-stub'}, [slots.header?.(), slots.default?.()])
  }
})

const ElTagStub = defineComponent({
  name: 'ElTag',
  props: {type: String},
  setup(props, {slots}) {
    return () => h('span', {class: 'el-tag-stub', 'data-type': props.type}, slots.default?.())
  }
})

const ElButtonStub = defineComponent({
  name: 'ElButton',
  props: {type: String, nativeType: String},
  emits: ['click'],
  setup(_, {slots, emit}) {
    return () => h('button', {type: 'button', onClick: () => emit('click')}, slots.default?.())
  }
})

const ElEmptyStub = defineComponent({
  name: 'ElEmpty',
  props: {description: String, imageSize: Number},
  setup(props, {slots}) {
    return () => h('div', {class: 'el-empty-stub'}, [h('p', props.description), slots.default?.()])
  }
})

const ElAlertStub = defineComponent({
  name: 'ElAlert',
  props: {title: String, type: String},
  setup(props) {
    return () => h('div', {class: 'el-alert-stub'}, props.title)
  }
})

const ElSelectStub = defineComponent({
  name: 'ElSelect',
  props: {modelValue: [String, Number], ariaLabel: String},
  emits: ['update:modelValue'],
  setup(props, {slots, emit}) {
    return () =>
      h(
        'select',
        {
          value: props.modelValue,
          'aria-label': props.ariaLabel,
          onChange: (event: Event) => {
            emit('update:modelValue', (event.target as HTMLSelectElement).value)
          }
        },
        slots.default?.()
      )
  }
})

const ElOptionStub = defineComponent({
  name: 'ElOption',
  props: {label: String, value: [String, Number]},
  setup(props) {
    return () => h('option', {value: props.value}, props.label)
  }
})

const mountOptions = {
  global: {
    stubs: {
      ElCard: ElCardStub,
      ElTag: ElTagStub,
      ElButton: ElButtonStub,
      ElEmpty: ElEmptyStub,
      ElAlert: ElAlertStub,
      ElSelect: ElSelectStub,
      ElOption: ElOptionStub
    }
  }
}

function makeSeries(overrides: Partial<DashboardSourceHealthSeries> = {}): DashboardSourceHealthSeries {
  return {
    storageSourceId: 1,
    storageSourceName: '本地主盘',
    sourceType: 'LOCAL',
    priorityWeight: 80,
    healthStatus: 'ONLINE',
    totalSampleCount: 2,
    onlineCount: 1,
    degradedCount: 1,
    offlineCount: 0,
    availabilityPercent: 100,
    avgLatencyMs: 950,
    maxLatencyMs: 1500,
    truncated: false,
    points: [
      {sampledAt: '2026-12-30T00:00:00Z', probeStatus: 'ONLINE', latencyMs: 400, usedBytes: 10},
      {sampledAt: '2026-12-30T01:00:00Z', probeStatus: 'DEGRADED', latencyMs: 1500, usedBytes: 20}
    ],
    ...overrides
  }
}

function makeTrend(overrides: Partial<DashboardHealthTrendResponse> = {}): DashboardHealthTrendResponse {
  return {
    window: '24h',
    from: '2026-12-29T02:00:00Z',
    to: '2026-12-30T02:00:00Z',
    limitPerSource: 60,
    degradedLatencyThresholdMs: 1500,
    series: [makeSeries()],
    ...overrides
  }
}

const sourceOptions = [
  {id: 1, name: '本地主盘'},
  {id: 2, name: '对象桶'}
]

describe('HealthTrendCard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.init.mockReturnValue(chartInstance)
  })

  it('renders filters, latency chart with degraded markLine and per-node summary', () => {
    const wrapper = mount(HealthTrendCard, {
      props: {trend: makeTrend(), sourceOptions, selectedWindow: '24h', selectedSourceId: null},
      ...mountOptions
    })
    const text = wrapper.text()

    expect(text).toContain('存储源健康与延迟趋势')
    expect(text).toContain('降级阈值 1500 ms')
    expect(wrapper.find('div[role="search"]').attributes('aria-label')).toBe('健康趋势筛选')
    expect(wrapper.find('caption').text()).toBe('各存储源健康趋势可用率与延迟摘要')
    const selects = wrapper.findAll('select')
    expect(selects).toHaveLength(2)
    expect(selects[0].attributes('aria-label')).toBe('选择健康趋势时间窗口')
    expect(selects[0].element.value).toBe('24h')
    expect(wrapper.findAll('option').slice(0, 5).map((option) => option.text())).toEqual([
      '最近 1 小时',
      '最近 6 小时',
      '最近 24 小时',
      '最近 7 天',
      '最近 30 天'
    ])
    expect(selects[1].attributes('aria-label')).toBe('筛选健康趋势存储源')
    expect(selects[1].element.value).toBe('ALL')
    expect(wrapper.findAll('option').map((option) => option.text())).toContain('全部存储源')

    const chart = wrapper.findComponent(EChartCanvas)
    expect(chart.exists()).toBe(true)
    expect(chart.props('ariaLabel')).toBe('存储源延迟趋势折线图（最近 24 小时）')
    const option = chart.props('option') as {
      series: Array<{name?: string; markLine?: {data: Array<{yAxis: number}>}; data: unknown[]}>
    }
    expect(option.series[0].data).toHaveLength(2)
    expect(option.series.find((item) => item.markLine)?.markLine?.data[0].yAxis).toBe(1500)

    const rowText = wrapper.find('tbody tr').text()
    expect(rowText).toContain('本地主盘')
    expect(rowText).toContain('本地磁盘')
    expect(rowText).toContain('在线')
    expect(rowText).toContain('降级')
    expect(rowText).toContain('100%')
    expect(rowText).toContain('在线 1 / 降级 1 / 离线 0')
    expect(rowText).toContain('平均 950 ms')
    expect(rowText).toContain('峰值 1500 ms')
    expect(rowText).toContain('共 2 条')
    expect(wrapper.find('.el-alert-stub').exists()).toBe(false)
  })

  it('emits window/source changes and reflects controlled props', async () => {
    const wrapper = mount(HealthTrendCard, {
      props: {trend: makeTrend(), sourceOptions, selectedWindow: '24h', selectedSourceId: null},
      ...mountOptions
    })
    const selects = wrapper.findAll('select')

    await selects[0].setValue('7d')
    expect(wrapper.emitted('update:selectedWindow')?.[0]).toEqual(['7d'])
    await selects[0].setValue('bogus')
    expect(wrapper.emitted('update:selectedWindow')).toHaveLength(1)
    await selects[1].setValue('2')
    expect(wrapper.emitted('update:selectedSourceId')?.[0]).toEqual([2])
    await selects[1].setValue('ALL')
    expect(wrapper.emitted('update:selectedSourceId')?.[1]).toEqual([null])

    await wrapper.setProps({selectedWindow: '1h', selectedSourceId: 2, loading: true})
    expect(wrapper.findAll('select')[0].element.value).toBe('1h')
    expect(wrapper.findAll('select')[1].element.value).toBe('2')
    expect(wrapper.findComponent(EChartCanvas).props('ariaLabel')).toBe('存储源延迟趋势折线图（最近 1 小时）')
    expect(wrapper.text()).toContain('刷新中…')
  })

  it('shows truncation warning banner and row truncation badge', () => {
    const wrapper = mount(HealthTrendCard, {
      props: {
        trend: makeTrend({
          limitPerSource: 30,
          series: [makeSeries(), makeSeries({storageSourceId: 2, storageSourceName: '对象桶', sourceType: 'S3', truncated: true})]
        }),
        sourceOptions
      },
      ...mountOptions
    })

    const banner = wrapper.find('.el-alert-stub')
    expect(banner.exists()).toBe(true)
    expect(banner.attributes('role')).toBe('alert')
    expect(banner.text()).toContain('每源 30 条上限')
    expect(banner.text()).toContain('最新 30 条采样点')
    expect(banner.text()).toContain('对象桶')
    expect(banner.text()).not.toContain('本地主盘')
    expect(banner.text()).toContain('可用率与延迟摘要仍按全窗口聚合')

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0].text()).not.toContain('采样已截断')
    expect(rows[1].text()).toContain('采样已截断')
  })

  it('shows empty sample guidance and falls back safely for unknown health enum', () => {
    const wrapper = mount(HealthTrendCard, {
      props: {
        trend: makeTrend({
          series: [
            makeSeries({
              storageSourceName: '待探活源',
              healthStatus: 'MYSTERY' as HealthStatus,
              totalSampleCount: 0,
              onlineCount: 0,
              degradedCount: 0,
              offlineCount: 0,
              availabilityPercent: null,
              avgLatencyMs: null,
              maxLatencyMs: null,
              points: []
            })
          ]
        }),
        sourceOptions
      },
      ...mountOptions
    })
    const text = wrapper.text()

    expect(wrapper.findComponent(EChartCanvas).exists()).toBe(false)
    expect(text).toContain('所选时间窗口内暂无探活采样记录，请等待下一轮探活或切换更长时间窗口。')
    const rowText = wrapper.find('tbody tr').text()
    expect(rowText).toContain('待探活源')
    expect(rowText).toContain('当前窗口暂无采样，等待探活或切换更长窗口')
    expect(rowText).toContain('未知')
    expect(rowText).toContain('无采样')
    expect(rowText).toContain('平均 --')
    expect(rowText).toContain('峰值 --')
    expect(wrapper.findAll('tbody tr')[0].findAll('td')[2].text()).toContain('--')
    expect(text).not.toContain('NaN')
  })

  it('handles loading, failure retry, unloaded and zero-source states', async () => {
    const loadingWrapper = mount(HealthTrendCard, {
      props: {trend: null, loading: true},
      ...mountOptions
    })
    expect(loadingWrapper.find('[role="status"]').text()).toContain('正在加载健康趋势数据…')
    expect(loadingWrapper.findComponent(EChartCanvas).exists()).toBe(false)

    const errorWrapper = mount(HealthTrendCard, {
      props: {trend: null, error: '服务不可用'},
      ...mountOptions
    })
    expect(errorWrapper.find('[role="alert"]').text()).toContain('健康趋势加载失败：服务不可用')
    const retryButton = errorWrapper.findAll('button').find((button) => button.text() === '重试加载')
    expect(retryButton).toBeDefined()
    await retryButton!.trigger('click')
    expect(errorWrapper.emitted('retry')).toHaveLength(1)

    const unloadedWrapper = mount(HealthTrendCard, {
      props: {trend: null},
      ...mountOptions
    })
    expect(unloadedWrapper.text()).toContain('暂无健康趋势数据')

    const emptySourceWrapper = mount(HealthTrendCard, {
      props: {trend: makeTrend({series: []})},
      ...mountOptions
    })
    expect(emptySourceWrapper.text()).toContain('尚未接入存储源，暂无健康趋势数据')
    expect(emptySourceWrapper.findComponent(EChartCanvas).exists()).toBe(false)
  })

  it('preserves one decimal place for average latency and keeps source type and status inline', () => {
    const wrapper = mount(HealthTrendCard, {
      props: {
        trend: makeTrend({
          series: [
            makeSeries({storageSourceId: 1, storageSourceName: '慢速源', avgLatencyMs: 12.4, maxLatencyMs: 20}),
            makeSeries({storageSourceId: 2, storageSourceName: '极速源', avgLatencyMs: 0.4, maxLatencyMs: 1})
          ]
        }),
        sourceOptions
      },
      ...mountOptions
    })

    const tableRows = wrapper.findAll('tbody tr')
    expect(tableRows[0].text()).toContain('平均 12.4 ms')
    expect(tableRows[0].text()).toContain('峰值 20 ms')
    expect(tableRows[1].text()).toContain('平均 0.4 ms')
    expect(tableRows[1].text()).toContain('峰值 1 ms')
    const metaLine = tableRows[0].find('.source-meta-line')
    expect(metaLine.exists()).toBe(true)
    expect(metaLine.text()).toContain('本地磁盘 · 当前')
    expect(metaLine.text()).toContain('在线')
  })
})
