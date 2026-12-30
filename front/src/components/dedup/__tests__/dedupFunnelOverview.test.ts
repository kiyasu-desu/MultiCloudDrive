// @vitest-environment happy-dom
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'
import {flushPromises, mount} from '@vue/test-utils'
import {defineComponent, h} from 'vue'
import {ApiError} from '@/api/http'
import type {DedupTaskResponse} from '@/api/dedup'
import type {StorageSourceResponse} from '@/api/sources'
import {DEDUP_POLL_INTERVAL_MS} from '@/utils/dedup'

const apiMocks = vi.hoisted(() => ({
  triggerDedupScan: vi.fn(),
  listDedupTasks: vi.fn(),
  getDedupTask: vi.fn(),
  listDedupGroups: vi.fn(),
  cleanDedupItems: vi.fn(),
  listSources: vi.fn(),
  push: vi.fn(),
  messageSuccess: vi.fn(),
  messageWarning: vi.fn(),
  messageError: vi.fn()
}))

vi.mock('@/api/dedup', () => ({
  DEFAULT_DEDUP_TASK_LIST_LIMIT: 10,
  DEFAULT_DEDUP_GROUP_PAGE_SIZE: 10,
  MAX_DEDUP_CLEAN_BATCH_SIZE: 200,
  triggerDedupScan: apiMocks.triggerDedupScan,
  listDedupTasks: apiMocks.listDedupTasks,
  getDedupTask: apiMocks.getDedupTask,
  listDedupGroups: apiMocks.listDedupGroups,
  cleanDedupItems: apiMocks.cleanDedupItems
}))
vi.mock('@/api/sources', () => ({listSources: apiMocks.listSources}))
vi.mock('vue-router', () => ({useRouter: () => ({push: apiMocks.push})}))
vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal<typeof import('element-plus')>()
  return {
    ...actual,
    ElMessage: {
      success: apiMocks.messageSuccess,
      warning: apiMocks.messageWarning,
      error: apiMocks.messageError
    }
  }
})

import DedupFunnelOverview from '../DedupFunnelOverview.vue'
import DedupCenterView from '@/views/DedupCenterView.vue'

apiMocks.listDedupGroups.mockResolvedValue({
  task: null,
  summary: {
    totalGroups: 0,
    pendingGroups: 0,
    resolvedGroups: 0,
    initialReclaimableBytes: 0,
    remainingReclaimableBytes: 0
  },
  page: 1,
  pageSize: 10,
  total: 0,
  items: []
})

const ElButtonStub = defineComponent({
  name: 'ElButton',
  props: {disabled: Boolean, loading: Boolean, type: String, nativeType: String},
  emits: ['click'],
  setup(props, {slots, emit}) {
    return () =>
      h(
        'button',
        {
          type: props.nativeType ?? 'button',
          'data-loading': props.loading ? 'true' : 'false',
          disabled: props.disabled || props.loading,
          onClick: (e: MouseEvent) => {
            if (!props.disabled && !props.loading) emit('click', e)
          }
        },
        slots.default?.()
      )
  }
})

const ElCardStub = defineComponent({
  name: 'ElCard',
  setup(_, {slots}) {
    return () => h('div', {class: 'el-card-stub'}, [slots.header?.(), slots.default?.()])
  }
})

const ElSelectStub = defineComponent({
  name: 'ElSelect',
  props: {modelValue: [String, Number], disabled: Boolean, ariaLabel: String},
  emits: ['update:modelValue'],
  setup(props, {slots, emit}) {
    return () =>
      h(
        'select',
        {
          value: props.modelValue,
          disabled: props.disabled,
          'aria-label': props.ariaLabel,
          onChange: (e: Event) => {
            const raw = (e.target as HTMLSelectElement).value
            const num = Number(raw)
            emit('update:modelValue', raw !== '' && Number.isFinite(num) ? num : raw)
          }
        },
        slots.default?.()
      )
  }
})

const ElOptionStub = defineComponent({
  name: 'ElOption',
  props: {label: String, value: [String, Number], disabled: Boolean},
  setup(props) {
    return () => h('option', {value: props.value, disabled: props.disabled}, props.label)
  }
})

const ElTagStub = defineComponent({
  name: 'ElTag',
  setup(_, {slots}) {
    return () => h('span', {class: 'el-tag-stub'}, slots.default?.())
  }
})

const ElAlertStub = defineComponent({
  name: 'ElAlert',
  props: {title: String, description: String, type: String},
  setup(props, {slots}) {
    return () =>
      h('div', {'data-alert-type': props.type, class: 'el-alert-stub'}, [
        props.title ? h('strong', props.title) : null,
        props.description ? h('p', props.description) : null,
        slots.default?.()
      ])
  }
})

const ElEmptyStub = defineComponent({
  name: 'ElEmpty',
  props: {description: String},
  setup(props, {slots}) {
    return () => h('div', {class: 'el-empty-stub'}, [h('p', props.description), slots.default?.()])
  }
})

const mountOptions = {
  global: {
    stubs: {
      ElButton: ElButtonStub,
      ElCard: ElCardStub,
      ElSelect: ElSelectStub,
      ElOption: ElOptionStub,
      ElTag: ElTagStub,
      ElAlert: ElAlertStub,
      ElEmpty: ElEmptyStub,
      ElInput: true,
      ElCheckbox: true,
      ElPagination: true,
      VfsPreviewDialog: true
    }
  }
}

function makeTask(overrides: Partial<DedupTaskResponse> = {}): DedupTaskResponse {
  return {
    id: 7,
    scopeSourceId: null,
    scopeSourceName: null,
    status: 'COMPLETED',
    scannedFiles: 100,
    l1Candidates: 40,
    l2Candidates: 15,
    duplicateGroups: 4,
    reclaimableBytes: 4096,
    errorMessage: null,
    startedAt: '2026-12-30T10:00:00Z',
    finishedAt: '2026-12-30T10:00:01.500Z',
    durationMs: 1500,
    ...overrides
  }
}

function makeSource(overrides: Partial<StorageSourceResponse> = {}): StorageSourceResponse {
  return {
    id: 1,
    name: '本地主盘',
    sourceType: 'LOCAL',
    basePath: '/data',
    totalBytes: 102400,
    usedBytes: 4096,
    quotaBytes: null,
    priorityWeight: 50,
    healthStatus: 'ONLINE',
    lastLatencyMs: 2,
    lastProbedAt: '2026-12-30T10:00:00Z',
    createdAt: '2026-12-30T00:00:00Z',
    updatedAt: '2026-12-30T00:00:00Z',
    endpoint: null,
    region: null,
    bucket: null,
    maskedAccessKey: null,
    pathStyleAccess: null,
    username: null,
    secretKeyConfigured: false,
    passwordConfigured: false,
    ...overrides
  }
}

function findButton(wrapper: ReturnType<typeof mount>, text: string) {
  const btn = wrapper.findAll('button').find((b) => b.text().trim() === text)
  expect(btn, `未找到按钮「${text}」`).toBeDefined()
  return btn!
}

describe('DedupFunnelOverview', () => {
  it('renders funnel stage metrics, filter rates, and determinate progress bars', () => {
    const wrapper = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: makeTask(),
        tasks: [makeTask()],
        sources: [makeSource()],
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: false,
        startingScan: false,
        loadingTasks: false
      }
    })

    const text = wrapper.text()
    expect(text).toContain('100')
    expect(text).toContain('60')
    expect(text).toContain('60%')
    expect(text).toContain('25')
    expect(text).toContain('62.5%')
    expect(text).toContain('85%')
    expect(text).toContain('4')
    expect(text).toContain('4 KB')
    expect(text).toContain('1.5 s')

    const stageBars = wrapper.findAll('progress.stage-progress')
    expect(stageBars).toHaveLength(2)
    expect(stageBars[0].attributes('value')).toBe('40')
    expect(stageBars[1].attributes('value')).toBe('15')
  })

  it('disables DISABLED sources, emits scope/task/scan events, and locks scan button when running', async () => {
    const sources = [
      makeSource({id: 1, name: '本地主盘', healthStatus: 'ONLINE'}),
      makeSource({id: 2, name: '停用备份', healthStatus: 'DISABLED'})
    ]
    const tasks = [makeTask({id: 7}), makeTask({id: 6, scopeSourceId: 1, scopeSourceName: '本地主盘'})]

    const wrapper = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: tasks[0],
        tasks,
        sources,
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: false,
        startingScan: false,
        loadingTasks: false
      }
    })

    const scopeSelect = wrapper.find('select[aria-label="选择查重扫描范围"]')
    const options = scopeSelect.findAll('option')
    expect(options[2].attributes('disabled')).toBeDefined()

    await scopeSelect.setValue('1')
    await scopeSelect.setValue('ALL')
    expect(wrapper.emitted('update:selectedScopeSourceId')).toEqual([[1], [null]])

    const taskSelect = wrapper.find('select[aria-label="切换历史查重任务"]')
    await taskSelect.setValue('6')
    expect(wrapper.emitted('update:selectedTaskId')).toEqual([[6]])

    await findButton(wrapper, '开始精确查重').trigger('click')
    expect(wrapper.emitted('start-scan')).toHaveLength(1)

    await wrapper.setProps({hasRunningTask: true})
    expect(findButton(wrapper, '扫描执行中…').attributes('disabled')).toBeDefined()
  })

  it('renders running indeterminate progress, partial warning alert, failure alert, and empty state', () => {
    const running = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: makeTask({status: 'RUNNING', finishedAt: null, durationMs: null}),
        tasks: [],
        sources: [],
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: true,
        startingScan: false,
        loadingTasks: false
      }
    })
    const scanBar = running.find('progress.scan-progress')
    expect(scanBar.exists()).toBe(true)
    expect(scanBar.attributes('value')).toBeUndefined()

    const warned = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: makeTask({status: 'COMPLETED', errorMessage: '跳过 2 个离线源对象'}),
        tasks: [],
        sources: [],
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: false,
        startingScan: false,
        loadingTasks: false
      }
    })
    expect(warned.find('[data-alert-type="warning"]').text()).toContain('跳过 2 个离线源对象')

    const failed = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: makeTask({status: 'FAILED', errorMessage: '远端存储读取失败'}),
        tasks: [],
        sources: [],
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: false,
        startingScan: false,
        loadingTasks: false
      }
    })
    expect(failed.find('[data-alert-type="error"]').text()).toContain('远端存储读取失败')

    const empty = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: null,
        tasks: [],
        sources: [],
        selectedScopeSourceId: null,
        selectedTaskId: null,
        hasRunningTask: false,
        startingScan: false,
        loadingTasks: false
      }
    })
    expect(empty.find('.el-empty-stub').exists()).toBe(true)
  })

  it('shows placeholder instead of fake 100% filter rates for incomplete RUNNING and FAILED stages', () => {
    const runningL2 = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: makeTask({
          status: 'RUNNING',
          scannedFiles: 400,
          l1Candidates: 120,
          l2Candidates: 0,
          duplicateGroups: 0,
          reclaimableBytes: 0,
          finishedAt: null,
          durationMs: null
        }),
        tasks: [],
        sources: [],
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: true,
        startingScan: false,
        loadingTasks: false
      }
    })

    expect(runningL2.text()).not.toContain('100%')
    expect(runningL2.text()).toContain('70%')
    expect(runningL2.text()).toContain('L2 计算中…')
    expect(runningL2.text()).toContain('等待 L2 分段快哈希完成')
    expect(runningL2.text()).toContain('等待 L3 精确核验完成')
    const l2Bars = runningL2.findAll('progress.stage-progress')
    expect(l2Bars).toHaveLength(2)
    expect(l2Bars[0].attributes('value')).toBe('30')
    expect(l2Bars[1].attributes('value')).toBeUndefined()

    const failedL2 = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: makeTask({
          status: 'FAILED',
          scannedFiles: 400,
          l1Candidates: 120,
          l2Candidates: 0,
          duplicateGroups: 0,
          reclaimableBytes: 0,
          errorMessage: '读取超时'
        }),
        tasks: [],
        sources: [],
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: false,
        startingScan: false,
        loadingTasks: false
      }
    })

    expect(failedL2.text()).not.toContain('100%')
    expect(failedL2.text()).toContain('L2 阶段未完成')
    expect(failedL2.text()).toContain('任务异常中断，未生成冗余簇结果')
    expect(failedL2.findAll('progress.stage-progress')).toHaveLength(1)
  })

  it('locks task/scope/refresh controls during mutationBusy without showing loading spinner on scan button', () => {
    const wrapper = mount(DedupFunnelOverview, {
      ...mountOptions,
      props: {
        task: makeTask(),
        tasks: [makeTask()],
        sources: [makeSource()],
        selectedScopeSourceId: null,
        selectedTaskId: 7,
        hasRunningTask: false,
        startingScan: false,
        mutationBusy: true,
        loadingTasks: false
      }
    })

    const scanBtn = findButton(wrapper, '开始精确查重')
    expect(scanBtn.attributes('disabled')).toBeDefined()
    expect(scanBtn.attributes('data-loading')).toBe('false')
    expect(wrapper.find('select[aria-label="选择查重扫描范围"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('select[aria-label="切换历史查重任务"]').attributes('disabled')).toBeDefined()
    expect(findButton(wrapper, '刷新状态').attributes('disabled')).toBeDefined()
  })
})

describe('DedupCenterView polling lifecycle', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.useFakeTimers()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('resumes polling for a running task on mount and stops after COMPLETED', async () => {
    const running = makeTask({id: 7, status: 'RUNNING', scannedFiles: 10, l1Candidates: 4, finishedAt: null, durationMs: null})
    const progressing = makeTask({id: 7, status: 'RUNNING', scannedFiles: 50, l1Candidates: 20, finishedAt: null, durationMs: null})
    const done = makeTask({id: 7, status: 'COMPLETED', scannedFiles: 100, l1Candidates: 40, duplicateGroups: 4})
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValueOnce([running]).mockResolvedValueOnce([done])
    apiMocks.getDedupTask.mockResolvedValueOnce(progressing).mockResolvedValueOnce(done)

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()
    expect(wrapper.find('progress.scan-progress').exists()).toBe(true)

    await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
    await flushPromises()
    expect(apiMocks.getDedupTask).toHaveBeenCalledTimes(1)
    expect(apiMocks.getDedupTask).toHaveBeenCalledWith(7)
    expect(wrapper.text()).toContain('50')

    await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
    await flushPromises()
    expect(apiMocks.getDedupTask).toHaveBeenCalledTimes(2)
    expect(apiMocks.listDedupTasks).toHaveBeenCalledTimes(2)
    expect(apiMocks.messageSuccess).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(5000)
    await flushPromises()
    expect(apiMocks.getDedupTask).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('triggers scoped scan and handles FAILED terminal state', async () => {
    const sources = [makeSource({id: 1}), makeSource({id: 2, name: 'S3 备份', sourceType: 'S3'})]
    const created = makeTask({id: 12, scopeSourceId: 2, scopeSourceName: 'S3 备份', status: 'RUNNING', finishedAt: null, durationMs: null})
    const failed = makeTask({id: 12, scopeSourceId: 2, scopeSourceName: 'S3 备份', status: 'FAILED', errorMessage: '网络超时'})
    apiMocks.listSources.mockResolvedValue(sources)
    apiMocks.listDedupTasks.mockResolvedValueOnce([]).mockResolvedValueOnce([failed])
    apiMocks.triggerDedupScan.mockResolvedValueOnce(created)
    apiMocks.getDedupTask.mockResolvedValueOnce(failed)

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()

    await wrapper.find('select[aria-label="选择查重扫描范围"]').setValue('2')
    await findButton(wrapper, '开始精确查重').trigger('click')
    await flushPromises()
    expect(apiMocks.triggerDedupScan).toHaveBeenCalledWith({scopeSourceId: 2})

    await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
    await flushPromises()
    expect(apiMocks.messageError).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[data-alert-type="error"]').text()).toContain('网络超时')

    await vi.advanceTimersByTimeAsync(5000)
    await flushPromises()
    expect(apiMocks.getDedupTask).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('clears pending poll timer on unmount without leaking requests', async () => {
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValue([makeTask({id: 7, status: 'RUNNING', finishedAt: null, durationMs: null})])

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()
    wrapper.unmount()

    await vi.advanceTimersByTimeAsync(10_000)
    await flushPromises()
    expect(apiMocks.getDedupTask).not.toHaveBeenCalled()
  })

  it('resyncs running tasks when triggerDedupScan returns 409 Conflict', async () => {
    const running = makeTask({id: 9, status: 'RUNNING', finishedAt: null, durationMs: null})
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValueOnce([]).mockResolvedValueOnce([running])
    apiMocks.triggerDedupScan.mockRejectedValueOnce(new ApiError(409, '当前已有正在执行的查重任务'))

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()
    await findButton(wrapper, '开始精确查重').trigger('click')
    await flushPromises()

    expect(apiMocks.messageWarning).toHaveBeenCalledWith('当前已有正在执行的查重任务')
    expect(apiMocks.listDedupTasks).toHaveBeenCalledTimes(2)
    expect(apiMocks.listSources).toHaveBeenCalledTimes(2)
    expect(wrapper.find('progress.scan-progress').exists()).toBe(true)
    wrapper.unmount()
  })

  it('prevents stale listDedupTasks response from overwriting a newly started RUNNING task', async () => {
    const oldDone = makeTask({id: 5, status: 'COMPLETED'})
    const newRunning = makeTask({id: 12, status: 'RUNNING', scannedFiles: 10, l1Candidates: 0, l2Candidates: 0, finishedAt: null, durationMs: null})
    let resolveStaleRefresh!: (value: DedupTaskResponse[]) => void
    const staleRefreshPromise = new Promise<DedupTaskResponse[]>((resolve) => {
      resolveStaleRefresh = resolve
    })

    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValueOnce([oldDone]).mockReturnValueOnce(staleRefreshPromise)
    apiMocks.triggerDedupScan.mockResolvedValueOnce(newRunning)
    apiMocks.getDedupTask.mockResolvedValueOnce(newRunning)

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()

    await findButton(wrapper, '刷新状态').trigger('click')
    await findButton(wrapper, '开始精确查重').trigger('click')
    await flushPromises()
    expect(wrapper.find('progress.scan-progress').exists()).toBe(true)
    expect(findButton(wrapper, '刷新数据').attributes('disabled')).toBeUndefined()

    resolveStaleRefresh([oldDone])
    await flushPromises()

    expect(wrapper.text()).toContain('任务 #12')
    expect(wrapper.find('progress.scan-progress').exists()).toBe(true)

    await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
    await flushPromises()
    expect(apiMocks.getDedupTask).toHaveBeenCalledWith(12)
    wrapper.unmount()
  })

  it('refreshes group panel when staying on same COMPLETED task and avoids double request when task switches', async () => {
    const task11 = makeTask({id: 11, status: 'COMPLETED'})
    const task12 = makeTask({id: 12, status: 'COMPLETED'})
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks
      .mockResolvedValueOnce([task11])
      .mockResolvedValueOnce([task11])
      .mockResolvedValueOnce([task12])
    apiMocks.listDedupGroups.mockClear()

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(1)

    await findButton(wrapper, '刷新数据').trigger('click')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)

    await findButton(wrapper, '刷新数据').trigger('click')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(3)
    expect(apiMocks.listDedupGroups).toHaveBeenLastCalledWith(
      expect.objectContaining({taskId: 12})
    )
    wrapper.unmount()
  })

  it('stops polling after 3 consecutive failures and resumes after clicking refresh', async () => {
    const running = makeTask({id: 7, status: 'RUNNING', finishedAt: null, durationMs: null})
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValue([running])
    apiMocks.getDedupTask.mockRejectedValue(new Error('网络波动'))

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()

    for (let i = 0; i < 3; i += 1) {
      await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
      await flushPromises()
    }
    expect(apiMocks.getDedupTask).toHaveBeenCalledTimes(3)
    expect(wrapper.text()).toContain('已停止自动轮询')

    await vi.advanceTimersByTimeAsync(5000)
    await flushPromises()
    expect(apiMocks.getDedupTask).toHaveBeenCalledTimes(3)

    apiMocks.getDedupTask.mockResolvedValueOnce(makeTask({id: 7, status: 'COMPLETED'}))
    await findButton(wrapper, '刷新状态').trigger('click')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
    await flushPromises()
    expect(apiMocks.getDedupTask).toHaveBeenCalledTimes(4)
    wrapper.unmount()
  })

  it('refreshes sources on terminal poll state and clears selectedScopeSourceId when source becomes DISABLED', async () => {
    const onlineS2 = makeSource({id: 2, name: 'S3 备份', sourceType: 'S3', healthStatus: 'ONLINE'})
    const disabledS2 = makeSource({id: 2, name: 'S3 备份', sourceType: 'S3', healthStatus: 'DISABLED'})
    const running = makeTask({id: 9, status: 'RUNNING', finishedAt: null, durationMs: null})
    const done = makeTask({id: 9, status: 'COMPLETED'})

    apiMocks.listSources
      .mockResolvedValueOnce([makeSource({id: 1}), onlineS2])
      .mockResolvedValueOnce([makeSource({id: 1}), disabledS2])
    apiMocks.listDedupTasks.mockResolvedValueOnce([done]).mockResolvedValueOnce([done])
    apiMocks.triggerDedupScan.mockRejectedValueOnce(new ApiError(409, '存储源已停用'))

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()

    const scopeSelect = wrapper.find('select[aria-label="选择查重扫描范围"]')
    await scopeSelect.setValue('2')
    await findButton(wrapper, '开始精确查重').trigger('click')
    await flushPromises()

    expect(apiMocks.listSources).toHaveBeenCalledTimes(2)
    expect((scopeSelect.element as HTMLSelectElement).value).toBe('ALL')

    apiMocks.triggerDedupScan.mockResolvedValueOnce(running)
    apiMocks.getDedupTask.mockResolvedValueOnce(done)
    apiMocks.listSources.mockResolvedValueOnce([makeSource({id: 1}), disabledS2])
    apiMocks.listDedupTasks.mockResolvedValueOnce([done])
    await findButton(wrapper, '开始精确查重').trigger('click')
    await flushPromises()
    expect(apiMocks.triggerDedupScan).toHaveBeenLastCalledWith(undefined)

    await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
    await flushPromises()
    expect(apiMocks.listSources).toHaveBeenCalledTimes(3)
    wrapper.unmount()
  })
})
