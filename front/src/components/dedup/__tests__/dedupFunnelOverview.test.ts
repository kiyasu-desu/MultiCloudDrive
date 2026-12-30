// @vitest-environment happy-dom
import {describe, expect, it} from 'vitest'
import {mount} from '@vue/test-utils'
import {defineComponent, h} from 'vue'
import type {DedupTaskResponse} from '@/api/dedup'
import type {StorageSourceResponse} from '@/api/sources'
import DedupFunnelOverview from '../DedupFunnelOverview.vue'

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
      ElEmpty: ElEmptyStub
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
})
