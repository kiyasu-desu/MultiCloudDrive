// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from 'vitest'
import {mount} from '@vue/test-utils'
import {defineComponent, h} from 'vue'
import type {DashboardOverviewResponse, DashboardSourceCapacity} from '@/api/dashboard'
import type {HealthStatus} from '@/api/sources'

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  init: vi.fn()
}))

vi.mock('vue-router', () => ({useRouter: () => ({push: mocks.push})}))
vi.mock('@/utils/echarts', () => ({echarts: {init: mocks.init}}))

import DashboardKpiCards from '../DashboardKpiCards.vue'
import CapacityWaterlineCard from '../CapacityWaterlineCard.vue'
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
  props: {link: Boolean, type: String, nativeType: String},
  emits: ['click'],
  setup(_, {slots, emit}) {
    return () => h('button', {type: 'button', onClick: () => emit('click')}, slots.default?.())
  }
})

const ElEmptyStub = defineComponent({
  name: 'ElEmpty',
  props: {description: String, imageSize: Number},
  setup(props) {
    return () => h('div', {class: 'el-empty-stub'}, props.description)
  }
})

const mountOptions = {
  global: {
    stubs: {
      ElCard: ElCardStub,
      ElTag: ElTagStub,
      ElButton: ElButtonStub,
      ElEmpty: ElEmptyStub
    }
  }
}

function makeOverview(overrides: Partial<DashboardOverviewResponse> = {}): DashboardOverviewResponse {
  return {
    generatedAt: '2026-12-30T00:00:00Z',
    capacitySummary: {
      knownCapacityTotalBytes: 1024 ** 3, knownCapacityUsedBytes: 512 * 1024 ** 2, totalUsedBytes: 700 * 1024 ** 2,
      totalManagedFileBytes: 400 * 1024 ** 2, usagePercent: 50, unknownCapacitySourceCount: 1
    },
    healthCounts: {online: 2, degraded: 1, offline: 1, unverified: 1, disabled: 0, total: 5},
    storageStats: {
      activeFileCount: 120, activeDirectoryCount: 12, physicalObjectCount: 130,
      recycledTopLevelCount: 3, recycledFileCount: 4, recycledBytes: 2048
    },
    dedupSummary: {
      hasRunningTask: false,
      latestCompletedTask: {
        id: 7, scopeSourceId: null, scopeSourceName: null, status: 'COMPLETED', scannedFiles: 100,
        duplicateGroups: 4, reclaimableBytes: 4096, startedAt: '2026-12-30T00:00:00Z', finishedAt: '2026-12-30T00:00:01Z'
      },
      initialReclaimableBytes: 4096, remainingReclaimableBytes: 2048, resolvedReclaimableBytes: 2048,
      pendingGroups: 2, resolvedGroups: 2, cleanBatchCount: 1, cleanItemCount: 3
    },
    sources: [],
    ...overrides
  }
}

function makeSource(overrides: Partial<DashboardSourceCapacity> = {}): DashboardSourceCapacity {
  return {
    id: 1,
    name: '本地主盘',
    sourceType: 'LOCAL',
    priorityWeight: 80,
    healthStatus: 'ONLINE',
    lastLatencyMs: 12,
    lastProbedAt: '2026-12-30T00:00:00Z',
    totalBytes: 1000,
    usedBytes: 425,
    managedFileCount: 3,
    managedFileBytes: 300,
    capacityKnown: true,
    usagePercent: 42.5,
    overQuota: false,
    ...overrides
  }
}

describe('DashboardKpiCards', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.init.mockReturnValue(chartInstance)
  })

  it('renders four KPI groups from overview data and navigates to dedup center', async () => {
    const overview = makeOverview({
      dedupSummary: {
        ...makeOverview().dedupSummary,
        hasRunningTask: true
      }
    })
    const wrapper = mount(DashboardKpiCards, {props: {overview}, ...mountOptions})
    const text = wrapper.text()

    for (const title of ['存储源健康概览', '聚合容量水位', '活跃文件与回收站占用', '去重治理收益']) {
      expect(text).toContain(title)
    }
    expect(text).toContain('5个源')
    expect(wrapper.find('[role="group"]').exists()).toBe(true)
    expect(text).toContain('在线 2')
    expect(text).toContain('待探活 1')
    expect(text).toContain('50%')
    expect(text).toContain('512 MB')
    expect(text).toContain('1 GB')
    expect(text).toContain('1 个未设配额源未计入全局使用率')
    expect(text).toContain('120个活跃文件')
    expect(text).toContain('回收站 3 项（4 个文件，占用 2 KB）')
    expect(text).toContain('查重进行中')
    expect(text).toContain('待处理簇 2 / 已解决 2')
    expect(text).toContain('累计已清洗 1 批 3 项')
    expect(text).toContain('最新任务 #7 · 全库跨源')

    const dedupButton = wrapper.findAll('button').find((button) => button.text().includes('前往查重中心'))
    expect(dedupButton).toBeDefined()
    await dedupButton!.trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/dedup')
  })

  it('shows unknown capacity and empty dedup history without NaN', () => {
    const overview = makeOverview({
      capacitySummary: {
        knownCapacityTotalBytes: 0,
        knownCapacityUsedBytes: 0,
        totalUsedBytes: 1024,
        totalManagedFileBytes: 512,
        usagePercent: null,
        unknownCapacitySourceCount: 2
      },
      dedupSummary: {
        hasRunningTask: false,
        latestCompletedTask: null,
        initialReclaimableBytes: 0,
        remainingReclaimableBytes: 0,
        resolvedReclaimableBytes: 0,
        pendingGroups: 0,
        resolvedGroups: 0,
        cleanBatchCount: 0,
        cleanItemCount: 0
      }
    })
    const wrapper = mount(DashboardKpiCards, {props: {overview}, ...mountOptions})
    const text = wrapper.text()

    expect(text).toContain('未设配额')
    expect(text).toContain('暂无已设配额源')
    expect(text).toContain('2 个未设配额源未计入全局使用率')
    expect(text).toContain('暂无已完成查重任务')
    expect(text).not.toContain('NaN')
    expect(text).not.toContain('查重进行中')
  })

  it('renders placeholders safely when overview is null', () => {
    const wrapper = mount(DashboardKpiCards, {props: {overview: null}, ...mountOptions})

    expect(wrapper.findAll('.dashboard-kpi-card')).toHaveLength(4)
    expect(wrapper.findAll('.kpi-value').map((item) => item.text().trim())).toEqual(['--', '--', '--', '--'])
    expect(wrapper.text()).toContain('暂无存储源健康统计')
    expect(wrapper.text()).not.toContain('NaN')
  })
})

describe('CapacityWaterlineCard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.init.mockReturnValue(chartInstance)
  })

  it('renders chart, quota warnings and status table with unknown enum fallback', async () => {
    const sources = [
      makeSource(),
      makeSource({
        id: 2,
        name: '对象桶',
        sourceType: 'S3',
        priorityWeight: 60,
        healthStatus: 'MYSTERY' as HealthStatus,
        totalBytes: 0,
        usedBytes: 128,
        managedFileCount: 1,
        managedFileBytes: 64,
        capacityKnown: false,
        usagePercent: null
      }),
      makeSource({
        id: 3,
        name: '归档盘',
        priorityWeight: 40,
        healthStatus: 'DEGRADED',
        totalBytes: 100,
        usedBytes: 120,
        managedFileCount: 2,
        managedFileBytes: 100,
        capacityKnown: true,
        usagePercent: 100,
        overQuota: true
      }),
      makeSource({id: 4, name: '推导盘', capacityKnown: undefined, usagePercent: null, totalBytes: 1000, usedBytes: 900})
    ]
    const wrapper = mount(CapacityWaterlineCard, {props: {sources}, ...mountOptions})
    const text = wrapper.text()

    expect(text).toContain('多源容量水位')
    expect(text).toContain('超配额 1')
    expect(text).toContain('未设配额 1')

    const chartOption = wrapper.findComponent(EChartCanvas).props('option') as {
      xAxis: {data: string[]}
    }
    expect(chartOption.xAxis.data).toEqual(['本地主盘', '对象桶', '归档盘', '推导盘'])
    expect(text).toContain('本地磁盘')
    expect(text).toContain('S3 / MinIO')
    expect(text).toContain('42.5%')
    expect(text).toContain('水位正常')
    expect(text).toContain('已用 128 B · 纳管 64 B')
    expect(text).toContain('100%')
    expect(text).toContain('超配额预警')
    expect(text).toContain('已用 120 B / 总容量 100 B')
    expect(text).toContain('3 个 · 300 B')
    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(4)
    expect(rows[1].text()).toContain('未知')
    expect(rows[1].text()).toContain('未设配额')
    expect(rows[2].text()).toContain('降级')
    expect(rows[3].text()).toContain('高水位告警')
    expect(rows[3].text()).toContain('90%')

    await wrapper.setProps({sources: [sources[0]]})
    const updatedOption = wrapper.findComponent(EChartCanvas).props('option') as {
      xAxis: {data: string[]}
    }
    expect(updatedOption.xAxis.data).toEqual(['本地主盘'])
    expect(wrapper.findAll('tbody tr')).toHaveLength(1)
  })

  it('shows an empty state without initializing charts when no sources exist', () => {
    const wrapper = mount(CapacityWaterlineCard, {props: {sources: []}, ...mountOptions})

    expect(wrapper.text()).toContain('暂无存储源容量水位数据')
    expect(wrapper.findComponent(EChartCanvas).exists()).toBe(false)
    expect(mocks.init).not.toHaveBeenCalled()
  })
})
