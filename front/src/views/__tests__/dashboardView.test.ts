// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from 'vitest'
import {flushPromises, mount} from '@vue/test-utils'
import {defineComponent, h} from 'vue'
import type {
  DashboardHealthTrendResponse,
  DashboardOverviewResponse,
  DashboardSourceCapacity,
  DashboardSourceHealthSeries,
  DashboardTypeDistributionResponse
} from '@/api/dashboard'

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  init: vi.fn(),
  getOverview: vi.fn(),
  getTypeDistribution: vi.fn(),
  getHealthTrend: vi.fn()
}))

vi.mock('vue-router', () => ({useRouter: () => ({push: mocks.push})}))
vi.mock('@/utils/echarts', () => ({echarts: {init: mocks.init}}))
vi.mock('@/api/dashboard', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/dashboard')>()
  return {
    ...actual,
    getDashboardOverview: mocks.getOverview,
    getDashboardTypeDistribution: mocks.getTypeDistribution,
    getDashboardHealthTrend: mocks.getHealthTrend
  }
})

import {ApiError} from '@/api/http'
import DashboardView from '../DashboardView.vue'
import EChartCanvas from '@/components/dashboard/EChartCanvas.vue'
import HealthTrendCard from '@/components/dashboard/HealthTrendCard.vue'

const ElCardStub = defineComponent({
  name: 'ElCard',
  setup(_, {slots}) {
    return () =>
      h('section', {class: 'el-card-stub'}, [
        slots.header?.(),
        h('div', {class: 'el-card__body'}, slots.default?.())
      ])
  }
})

const ElTagStub = defineComponent({
  name: 'ElTag',
  setup(_, {slots}) {
    return () => h('span', {class: 'el-tag-stub'}, slots.default?.())
  }
})

const ElButtonStub = defineComponent({
  name: 'ElButton',
  props: {type: String, nativeType: String, loading: Boolean},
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
  props: {title: String},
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
          onChange: (event: Event) => emit('update:modelValue', (event.target as HTMLSelectElement).value)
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

function makeSource(overrides: Partial<DashboardSourceCapacity> = {}): DashboardSourceCapacity {
  return {
    id: 1,
    name: '本地主盘',
    sourceType: 'LOCAL',
    priorityWeight: 80,
    healthStatus: 'ONLINE',
    lastLatencyMs: 10,
    lastProbedAt: '2026-12-30T00:00:00Z',
    totalBytes: 1000,
    usedBytes: 500,
    managedFileCount: 5,
    managedFileBytes: 300,
    capacityKnown: true,
    usagePercent: 50,
    overQuota: false,
    ...overrides
  }
}

function makeOverview(overrides: Partial<DashboardOverviewResponse> = {}): DashboardOverviewResponse {
  return {
    generatedAt: '2026-12-30T00:00:00Z',
    capacitySummary: {
      knownCapacityTotalBytes: 1000, knownCapacityUsedBytes: 500, totalUsedBytes: 600,
      totalManagedFileBytes: 300, usagePercent: 50, unknownCapacitySourceCount: 0
    },
    healthCounts: {online: 1, degraded: 0, offline: 0, unverified: 0, disabled: 0, total: 1},
    storageStats: {
      activeFileCount: 5, activeDirectoryCount: 2, physicalObjectCount: 5,
      recycledTopLevelCount: 0, recycledFileCount: 0, recycledBytes: 0
    },
    dedupSummary: {
      hasRunningTask: false, latestCompletedTask: null, initialReclaimableBytes: 0,
      remainingReclaimableBytes: 0, resolvedReclaimableBytes: 0, pendingGroups: 0,
      resolvedGroups: 0, cleanBatchCount: 0, cleanItemCount: 0
    },
    sources: [makeSource()],
    ...overrides
  }
}

function makeTypeDistribution(
  overrides: Partial<DashboardTypeDistributionResponse> = {}
): DashboardTypeDistributionResponse {
  return {
    storageSourceId: null,
    storageSourceName: null,
    totalFiles: 1,
    totalBytes: 100,
    categories: [
      {category: 'DOCUMENT', label: '文档', fileCount: 1, totalBytes: 100, countPercent: 100, sizePercent: 100}
    ],
    topExtensions: [{extension: 'pdf', fileCount: 1, totalBytes: 100, countPercent: 100, sizePercent: 100}],
    ...overrides
  }
}

function makeSeries(overrides: Partial<DashboardSourceHealthSeries> = {}): DashboardSourceHealthSeries {
  return {
    storageSourceId: 1,
    storageSourceName: '本地主盘',
    sourceType: 'LOCAL',
    priorityWeight: 80,
    healthStatus: 'ONLINE',
    totalSampleCount: 1,
    onlineCount: 1,
    degradedCount: 0,
    offlineCount: 0,
    availabilityPercent: 100,
    avgLatencyMs: 100,
    maxLatencyMs: 100,
    truncated: false,
    points: [{sampledAt: '2026-12-30T00:00:00Z', probeStatus: 'ONLINE', latencyMs: 100, usedBytes: 10}],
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

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return {promise, resolve, reject}
}

function findButton(wrapper: ReturnType<typeof mount>, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text() === label)
  expect(button, `未找到按钮「${label}」`).toBeDefined()
  return button!
}

describe('DashboardView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.init.mockImplementation(() => ({setOption: vi.fn(), resize: vi.fn(), dispose: vi.fn()}))
  })

  it('loads three endpoints in parallel on mount and renders assembled sections', async () => {
    const overviewDeferred = deferred<DashboardOverviewResponse>()
    const typeDeferred = deferred<DashboardTypeDistributionResponse>()
    const trendDeferred = deferred<DashboardHealthTrendResponse>()
    mocks.getOverview.mockReturnValue(overviewDeferred.promise)
    mocks.getTypeDistribution.mockReturnValue(typeDeferred.promise)
    mocks.getHealthTrend.mockReturnValue(trendDeferred.promise)

    const wrapper = mount(DashboardView, mountOptions)
    expect(mocks.getOverview).toHaveBeenCalledTimes(1)
    expect(mocks.getTypeDistribution).toHaveBeenCalledWith(null)
    expect(mocks.getHealthTrend).toHaveBeenCalledWith({window: '24h', storageSourceId: null})
    await flushPromises()
    expect(wrapper.text()).toContain('正在加载全景总览数据…')

    overviewDeferred.resolve(makeOverview())
    typeDeferred.resolve(makeTypeDistribution())
    trendDeferred.resolve(makeTrend())
    await flushPromises()

    const text = wrapper.text()
    for (const title of ['存储源健康概览', '聚合容量水位', '多源容量水位', '文件类型分布', '存储源健康与延迟趋势']) {
      expect(text).toContain(title)
    }
    expect(text).toContain('本地主盘')
    expect(text).toContain('文档')
    expect(text).toContain('降级阈值 1500 ms')
    expect(wrapper.findAllComponents(EChartCanvas)).toHaveLength(3)
  })

  it('shows zero-source onboarding and navigates to cross-module shortcuts', async () => {
    mocks.getOverview.mockResolvedValue(makeOverview({sources: []}))
    mocks.getTypeDistribution.mockResolvedValue(
      makeTypeDistribution({totalFiles: 0, totalBytes: 0, categories: [], topExtensions: []})
    )
    mocks.getHealthTrend.mockResolvedValue(makeTrend({series: []}))

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()

    expect(wrapper.text()).toContain('接入首个存储源，开启多云全景监控')
    expect(wrapper.text()).toContain('当前尚未接入任何存储源')
    expect(wrapper.find('.dashboard-kpi-card').exists()).toBe(false)

    await findButton(wrapper, '前往存储源管理').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/sources')
    await findButton(wrapper, '进入 VFS 工作台').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/vfs')
    await findButton(wrapper, '查看查重中心').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/dedup')
  })

  it('isolates overview failure and retries locally while other sections still render', async () => {
    mocks.getOverview
      .mockRejectedValueOnce(new Error('总览服务异常'))
      .mockResolvedValueOnce(makeOverview())
    mocks.getTypeDistribution.mockResolvedValue(makeTypeDistribution())
    mocks.getHealthTrend.mockResolvedValue(makeTrend())

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()

    const alertCard = wrapper.find('[role="alert"]')
    const stateBody = alertCard.find('.el-card__body > .section-state-body')
    expect(stateBody.exists()).toBe(true)
    expect(stateBody.text()).toContain('全景总览加载失败：总览服务异常')
    expect(stateBody.find('button').text()).toBe('重试加载总览')
    expect(wrapper.text()).toContain('文件类型分布')
    expect(wrapper.text()).toContain('文档')
    expect(wrapper.text()).toContain('存储源健康与延迟趋势')
    expect(wrapper.text()).toContain('降级阈值 1500 ms')
    expect(wrapper.find('.dashboard-kpi-card').exists()).toBe(false)

    await findButton(wrapper, '重试加载总览').trigger('click')
    await flushPromises()

    expect(mocks.getOverview).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('全景总览加载失败')
    expect(wrapper.findAll('.dashboard-kpi-card')).toHaveLength(4)
  })

  it('retries a failed type distribution request locally', async () => {
    mocks.getOverview.mockResolvedValue(makeOverview())
    mocks.getTypeDistribution
      .mockRejectedValueOnce(new Error('类型服务异常'))
      .mockResolvedValueOnce(makeTypeDistribution())
    mocks.getHealthTrend.mockResolvedValue(makeTrend())

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()

    expect(wrapper.text()).toContain('文件类型分布加载失败：类型服务异常')
    await findButton(wrapper, '重试加载').trigger('click')
    await flushPromises()

    expect(mocks.getTypeDistribution).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('文件类型分布加载失败')
    expect(wrapper.text()).toContain('文档')
  })

  it('retries a failed health trend request locally', async () => {
    mocks.getOverview.mockResolvedValue(makeOverview())
    mocks.getTypeDistribution.mockResolvedValue(makeTypeDistribution())
    mocks.getHealthTrend
      .mockRejectedValueOnce(new Error('趋势服务异常'))
      .mockResolvedValueOnce(makeTrend())

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()

    expect(wrapper.text()).toContain('健康趋势加载失败：趋势服务异常')
    await findButton(wrapper, '重试加载').trigger('click')
    await flushPromises()

    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('健康趋势加载失败')
    expect(wrapper.text()).toContain('降级阈值 1500 ms')
  })

  it('refetches only the affected endpoint when type/trend filters change', async () => {
    mocks.getOverview.mockResolvedValue(
      makeOverview({sources: [makeSource(), makeSource({id: 2, name: '对象桶', sourceType: 'S3'})]})
    )
    mocks.getTypeDistribution.mockResolvedValue(makeTypeDistribution())
    mocks.getHealthTrend.mockResolvedValue(makeTrend())

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()
    expect(mocks.getOverview).toHaveBeenCalledTimes(1)
    expect(mocks.getTypeDistribution).toHaveBeenCalledTimes(1)
    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(1)

    await wrapper.find('select[aria-label="筛选存储源"]').setValue('2')
    expect(mocks.getTypeDistribution).toHaveBeenCalledTimes(2)
    expect(mocks.getTypeDistribution).toHaveBeenLastCalledWith(2)
    expect(mocks.getOverview).toHaveBeenCalledTimes(1)
    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(1)

    await wrapper.find('select[aria-label="筛选健康趋势存储源"]').setValue('2')
    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(2)
    expect(mocks.getHealthTrend).toHaveBeenLastCalledWith({window: '24h', storageSourceId: 2})
    expect(mocks.getOverview).toHaveBeenCalledTimes(1)
    expect(mocks.getTypeDistribution).toHaveBeenCalledTimes(2)

    await findButton(wrapper, '刷新看板').trigger('click')
    expect(mocks.getOverview).toHaveBeenCalledTimes(2)
    expect(mocks.getTypeDistribution).toHaveBeenCalledTimes(3)
    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(3)
  })

  it('discards stale health trend response after rapidly switching window', async () => {
    const firstTrend = deferred<DashboardHealthTrendResponse>()
    const secondTrend = deferred<DashboardHealthTrendResponse>()
    mocks.getOverview.mockResolvedValue(makeOverview())
    mocks.getTypeDistribution.mockResolvedValue(makeTypeDistribution())
    mocks.getHealthTrend.mockReturnValueOnce(firstTrend.promise).mockReturnValueOnce(secondTrend.promise)

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()
    await wrapper.find('select[aria-label="选择健康趋势时间窗口"]').setValue('7d')

    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(2)
    expect(mocks.getHealthTrend).toHaveBeenLastCalledWith({window: '7d', storageSourceId: null})

    secondTrend.resolve(makeTrend({window: '7d', series: [makeSeries({storageSourceName: '最新7天节点'})]}))
    await flushPromises()
    expect(wrapper.text()).toContain('最新7天节点')

    firstTrend.resolve(makeTrend({window: '24h', series: [makeSeries({storageSourceName: '陈旧24小时节点'})]}))
    await flushPromises()
    expect(wrapper.text()).toContain('最新7天节点')
    expect(wrapper.text()).not.toContain('陈旧24小时节点')
    expect(wrapper.findComponent(HealthTrendCard).props('selectedWindow')).toBe('7d')
  })

  it('ignores stale rejected type response after newer filter succeeds', async () => {
    const firstType = deferred<DashboardTypeDistributionResponse>()
    const secondType = deferred<DashboardTypeDistributionResponse>()
    mocks.getOverview.mockResolvedValue(
      makeOverview({sources: [makeSource(), makeSource({id: 2, name: '对象桶', sourceType: 'S3'})]})
    )
    mocks.getTypeDistribution.mockReturnValueOnce(firstType.promise).mockReturnValueOnce(secondType.promise)
    mocks.getHealthTrend.mockResolvedValue(makeTrend())

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()
    await wrapper.find('select[aria-label="筛选存储源"]').setValue('2')
    secondType.resolve(
      makeTypeDistribution({
        storageSourceId: 2,
        storageSourceName: '对象桶',
        categories: [
          {category: 'IMAGE', label: '图片', fileCount: 1, totalBytes: 100, countPercent: 100, sizePercent: 100}
        ]
      })
    )
    await flushPromises()
    expect(wrapper.text()).toContain('图片')

    firstType.reject(new Error('旧筛选请求失败'))
    await flushPromises()
    expect(wrapper.text()).toContain('图片')
    expect(wrapper.text()).not.toContain('文件类型分布加载失败')
  })

  it('resets deleted selected source filters to global view when overview refreshes', async () => {
    const typeInitial = makeTypeDistribution()
    const trendInitial = makeTrend()
    mocks.getOverview
      .mockResolvedValueOnce(
        makeOverview({sources: [makeSource(), makeSource({id: 2, name: '待删对象桶', sourceType: 'S3'})]})
      )
      .mockResolvedValueOnce(makeOverview({sources: [makeSource()]}))
    mocks.getTypeDistribution
      .mockResolvedValueOnce(typeInitial)
      .mockResolvedValueOnce(makeTypeDistribution({storageSourceId: 2, storageSourceName: '待删对象桶'}))
      .mockResolvedValueOnce(typeInitial)
      .mockResolvedValueOnce(typeInitial)
    mocks.getHealthTrend
      .mockResolvedValueOnce(trendInitial)
      .mockResolvedValueOnce(makeTrend({series: [makeSeries({storageSourceId: 2, storageSourceName: '待删对象桶'})]}))
      .mockResolvedValueOnce(trendInitial)
      .mockResolvedValueOnce(trendInitial)

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()
    await wrapper.find('select[aria-label="筛选存储源"]').setValue('2')
    await wrapper.find('select[aria-label="筛选健康趋势存储源"]').setValue('2')
    await flushPromises()

    await findButton(wrapper, '刷新看板').trigger('click')
    await flushPromises()

    expect(mocks.getTypeDistribution).toHaveBeenLastCalledWith(null)
    expect(mocks.getHealthTrend).toHaveBeenLastCalledWith({window: '24h', storageSourceId: null})
    expect((wrapper.find('select[aria-label="筛选存储源"]').element as HTMLSelectElement).value).toBe('ALL')
    expect((wrapper.find('select[aria-label="筛选健康趋势存储源"]').element as HTMLSelectElement).value).toBe('ALL')
  })

  it('auto-falls back to global view once on single-source 404 and does not loop on global 404', async () => {
    mocks.getOverview.mockResolvedValue(
      makeOverview({sources: [makeSource(), makeSource({id: 2, name: '已删对象桶', sourceType: 'S3'})]})
    )
    mocks.getTypeDistribution
      .mockResolvedValueOnce(makeTypeDistribution())
      .mockRejectedValueOnce(new ApiError(404, '存储源不存在'))
      .mockResolvedValueOnce(makeTypeDistribution())
    mocks.getHealthTrend
      .mockResolvedValueOnce(makeTrend())
      .mockRejectedValueOnce(new ApiError(404, '存储源不存在'))
      .mockResolvedValueOnce(makeTrend())

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()
    await wrapper.find('select[aria-label="筛选存储源"]').setValue('2')
    await wrapper.find('select[aria-label="筛选健康趋势存储源"]').setValue('2')
    await flushPromises()

    expect(mocks.getTypeDistribution).toHaveBeenCalledTimes(3)
    expect(mocks.getTypeDistribution).toHaveBeenLastCalledWith(null)
    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(3)
    expect(mocks.getHealthTrend).toHaveBeenLastCalledWith({window: '24h', storageSourceId: null})
    expect(wrapper.text()).not.toContain('文件类型分布加载失败')
    expect(wrapper.text()).not.toContain('健康趋势加载失败')
    expect((wrapper.find('select[aria-label="筛选存储源"]').element as HTMLSelectElement).value).toBe('ALL')
    expect((wrapper.find('select[aria-label="筛选健康趋势存储源"]').element as HTMLSelectElement).value).toBe('ALL')

    mocks.getTypeDistribution.mockRejectedValueOnce(new ApiError(404, '接口不存在'))
    mocks.getHealthTrend.mockRejectedValueOnce(new ApiError(404, '接口不存在'))
    await findButton(wrapper, '刷新看板').trigger('click')
    await flushPromises()

    expect(mocks.getTypeDistribution).toHaveBeenCalledTimes(4)
    expect(mocks.getHealthTrend).toHaveBeenCalledTimes(4)
    expect(wrapper.text()).toContain('文件类型分布加载失败：接口不存在')
    expect(wrapper.text()).toContain('健康趋势加载失败：接口不存在')
  })

  it('shows error state and recovers when refreshing after initial overview success fails', async () => {
    mocks.getOverview
      .mockResolvedValueOnce(makeOverview())
      .mockRejectedValueOnce(new Error('刷新总览超时'))
      .mockResolvedValueOnce(makeOverview())
    mocks.getTypeDistribution.mockResolvedValue(makeTypeDistribution())
    mocks.getHealthTrend.mockResolvedValue(makeTrend())

    const wrapper = mount(DashboardView, mountOptions)
    await flushPromises()
    expect(wrapper.findAll('.dashboard-kpi-card')).toHaveLength(4)

    await findButton(wrapper, '刷新看板').trigger('click')
    await flushPromises()
    expect(wrapper.find('[role="alert"] .el-card__body > .section-state-body').text()).toContain('刷新总览超时')

    await findButton(wrapper, '重试加载总览').trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('刷新总览超时')
    expect(wrapper.findAll('.dashboard-kpi-card')).toHaveLength(4)
  })

  it('stays safe when unmounted with pending requests', async () => {
    const overviewDeferred = deferred<DashboardOverviewResponse>()
    const typeDeferred = deferred<DashboardTypeDistributionResponse>()
    const trendDeferred = deferred<DashboardHealthTrendResponse>()
    mocks.getOverview.mockReturnValue(overviewDeferred.promise)
    mocks.getTypeDistribution.mockReturnValue(typeDeferred.promise)
    mocks.getHealthTrend.mockReturnValue(trendDeferred.promise)
    const consoleErrorSpy = vi.spyOn(console, 'error').mockImplementation(() => {})

    try {
      const wrapper = mount(DashboardView, mountOptions)
      expect(mocks.getOverview).toHaveBeenCalledTimes(1)
      wrapper.unmount()
      overviewDeferred.resolve(makeOverview())
      typeDeferred.reject(new Error('类型请求失败'))
      trendDeferred.resolve(makeTrend())
      await flushPromises()

      expect(consoleErrorSpy).not.toHaveBeenCalled()
    } finally {
      consoleErrorSpy.mockRestore()
    }
  })
})
