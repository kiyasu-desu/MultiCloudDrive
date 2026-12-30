// @vitest-environment happy-dom
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'
import {flushPromises, mount} from '@vue/test-utils'
import {defineComponent, h, nextTick} from 'vue'
import type {
  DedupGroupItemResponse,
  DedupGroupPageResponse,
  DedupGroupResponse,
  DedupTaskResponse
} from '@/api/dedup'
import type {StorageSourceResponse} from '@/api/sources'

const apiMocks = vi.hoisted(() => ({
  listDedupGroups: vi.fn(),
  cleanDedupItems: vi.fn(),
  listDedupTasks: vi.fn(),
  getDedupTask: vi.fn(),
  triggerDedupScan: vi.fn(),
  listSources: vi.fn(),
  fetchTextPreview: vi.fn(),
  push: vi.fn(),
  messageSuccess: vi.fn(),
  messageWarning: vi.fn(),
  messageError: vi.fn(),
  messageInfo: vi.fn()
}))

vi.mock('@/api/dedup', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/dedup')>()
  return {
    ...actual,
    listDedupGroups: apiMocks.listDedupGroups,
    cleanDedupItems: apiMocks.cleanDedupItems,
    listDedupTasks: apiMocks.listDedupTasks,
    getDedupTask: apiMocks.getDedupTask,
    triggerDedupScan: apiMocks.triggerDedupScan
  }
})
vi.mock('@/utils/vfsPreview', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/utils/vfsPreview')>()
  return {
    ...actual,
    fetchTextPreview: apiMocks.fetchTextPreview
  }
})
vi.mock('@/api/sources', () => ({listSources: apiMocks.listSources}))
vi.mock('vue-router', () => ({useRouter: () => ({push: apiMocks.push})}))

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal<typeof import('element-plus')>()
  return {
    ...actual,
    ElMessage: {
      success: apiMocks.messageSuccess,
      warning: apiMocks.messageWarning,
      error: apiMocks.messageError,
      info: apiMocks.messageInfo
    }
  }
})

import DedupGroupListPanel from '../DedupGroupListPanel.vue'
import DedupCenterView from '@/views/DedupCenterView.vue'
import {DEDUP_POLL_INTERVAL_MS} from '@/utils/dedup'

const ElCardStub = defineComponent({
  name: 'ElCard',
  setup(_, {slots}) {
    return () => h('div', {class: 'el-card-stub'}, [slots.header?.(), slots.default?.()])
  }
})

const ElButtonStub = defineComponent({
  name: 'ElButton',
  props: {disabled: Boolean, loading: Boolean, type: String, nativeType: String, link: Boolean},
  emits: ['click'],
  setup(props, {slots, emit}) {
    return () =>
      h(
        'button',
        {
          type: props.nativeType ?? 'button',
          disabled: props.disabled || props.loading,
          onClick: (event: MouseEvent) => {
            if (!props.disabled && !props.loading) emit('click', event)
          }
        },
        slots.default?.()
      )
  }
})

const ElInputStub = defineComponent({
  name: 'ElInput',
  props: {modelValue: String, placeholder: String, ariaLabel: String},
  emits: ['update:modelValue', 'input', 'clear'],
  setup(props, {emit}) {
    return () =>
      h('input', {
        value: props.modelValue ?? '',
        placeholder: props.placeholder,
        'aria-label': props.ariaLabel,
        onInput: (event: Event) => {
          const value = (event.target as HTMLInputElement).value
          emit('update:modelValue', value)
          emit('input', value)
        },
        onKeyup: (event: KeyboardEvent) => {
          if (event.key === 'Enter') emit('clear')
        }
      })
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

const ElCheckboxStub = defineComponent({
  name: 'ElCheckbox',
  props: {modelValue: Boolean, disabled: Boolean, title: String, ariaLabel: String},
  emits: ['update:modelValue', 'change'],
  setup(props, {emit}) {
    return () =>
      h('label', {class: 'el-checkbox-stub', title: props.title}, [
        h('input', {
          type: 'checkbox',
          checked: props.modelValue,
          disabled: props.disabled,
          'aria-label': props.ariaLabel,
          onChange: (event: Event) => {
            const checked = (event.target as HTMLInputElement).checked
            emit('update:modelValue', checked)
            emit('change', checked)
          }
        })
      ])
  }
})

const ElPaginationStub = defineComponent({
  name: 'ElPagination',
  props: {
    currentPage: Number,
    pageSize: Number,
    pageSizes: Array,
    total: Number
  },
  emits: ['current-change', 'size-change'],
  setup(props) {
    return () =>
      h('div', {
        class: 'el-pagination-stub',
        'data-page': props.currentPage,
        'data-page-size': props.pageSize,
        'data-total': props.total
      })
  }
})

const ElDialogStub = defineComponent({
  name: 'ElDialog',
  props: {modelValue: Boolean, title: String},
  emits: ['update:modelValue'],
  setup(props, {slots}) {
    return () =>
      props.modelValue
        ? h('div', {class: 'el-dialog-stub', role: 'dialog'}, [
            props.title ? h('h4', props.title) : null,
            slots.default?.(),
            slots.footer?.()
          ])
        : null
  }
})

const VfsPreviewDialogStub = defineComponent({
  name: 'VfsPreviewDialog',
  props: {modelValue: Boolean, node: Object},
  emits: ['update:modelValue'],
  setup(props) {
    return () =>
      props.modelValue && props.node
        ? h(
            'div',
            {
              class: 'vfs-preview-dialog-stub',
              'data-node-id': String((props.node as {id?: number}).id)
            },
            String((props.node as {logicalPath?: string}).logicalPath ?? '')
          )
        : null
  }
})

const mountOptions = {
  global: {
    stubs: {
      ElButton: ElButtonStub,
      ElCard: ElCardStub,
      ElInput: ElInputStub,
      ElSelect: ElSelectStub,
      ElOption: ElOptionStub,
      ElTag: ElTagStub,
      ElCheckbox: ElCheckboxStub,
      ElAlert: ElAlertStub,
      ElEmpty: ElEmptyStub,
      ElPagination: ElPaginationStub,
      ElDialog: ElDialogStub,
      VfsPreviewDialog: VfsPreviewDialogStub
    }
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

function makeTask(overrides: Partial<DedupTaskResponse> = {}): DedupTaskResponse {
  return {
    id: 11,
    scopeSourceId: null,
    scopeSourceName: null,
    status: 'COMPLETED',
    scannedFiles: 100,
    l1Candidates: 40,
    l2Candidates: 15,
    duplicateGroups: 5,
    reclaimableBytes: 20480,
    errorMessage: null,
    startedAt: '2026-12-30T10:00:00Z',
    finishedAt: '2026-12-30T10:00:01Z',
    durationMs: 1000,
    ...overrides
  }
}

function makeItem(overrides: Partial<DedupGroupItemResponse> = {}): DedupGroupItemResponse {
  return {
    itemId: 1,
    groupId: 101,
    virtualNodeId: 501,
    parentId: 10,
    fileName: 'report.pdf',
    logicalPath: '/docs/report.pdf',
    fileSize: 4096,
    mimeType: 'application/pdf',
    nodeStatus: 'ACTIVE',
    storageSourceId: 1,
    storageSourceName: '本地主盘',
    storageSourceType: 'LOCAL',
    storageHealthStatus: 'ONLINE',
    recommended: false,
    actionStatus: 'PENDING',
    createdAt: '2026-12-29T10:00:00Z',
    updatedAt: '2026-12-30T09:00:00Z',
    ...overrides
  }
}

function makeGroup(overrides: Partial<DedupGroupResponse> = {}): DedupGroupResponse {
  return {
    id: 101,
    taskId: 11,
    matchType: 'EXACT_SHA256',
    fingerprint: 'a'.repeat(24) + 'b'.repeat(24) + 'c'.repeat(16),
    fileSize: 4096,
    fileCount: 3,
    activeFileCount: 2,
    reclaimableBytes: 8192,
    remainingReclaimableBytes: 4096,
    groupStatus: 'PENDING',
    items: [
      makeItem({itemId: 1, virtualNodeId: 501, recommended: true}),
      makeItem({
        itemId: 2,
        virtualNodeId: 502,
        fileName: 'report-copy.pdf',
        logicalPath: '/bak/report-copy.pdf',
        storageSourceId: 2,
        storageSourceName: 'S3 备份',
        storageSourceType: 'S3',
        storageHealthStatus: 'DEGRADED',
        actionStatus: 'KEPT'
      })
    ],
    ...overrides
  }
}

function makePage(overrides: Partial<DedupGroupPageResponse> = {}): DedupGroupPageResponse {
  return {
    task: makeTask(),
    summary: {
      totalGroups: 5,
      pendingGroups: 3,
      resolvedGroups: 2,
      initialReclaimableBytes: 20480,
      remainingReclaimableBytes: 12288
    },
    page: 1,
    pageSize: 10,
    total: 5,
    items: [makeGroup()],
    ...overrides
  }
}

function findButton(wrapper: ReturnType<typeof mount>, text: string) {
  const button = wrapper.findAll('button').find((item) => item.text().trim() === text)
  expect(button, `未找到按钮「${text}」`).toBeDefined()
  return button!
}

describe('DedupGroupListPanel 列表与筛选', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    apiMocks.listDedupGroups.mockReset()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('renders task summary, group metrics, short fingerprint tooltip and member badges', async () => {
    const group = makeGroup({
      items: [
        makeItem({itemId: 1, recommended: true, storageHealthStatus: 'BROKEN' as never}),
        makeItem({
          itemId: 2,
          virtualNodeId: 502,
          fileName: 'report-copy.pdf',
          logicalPath: '/bak/report-copy.pdf',
          nodeStatus: 'RECYCLED',
          storageSourceId: 2,
          storageSourceName: 'S3 备份',
          storageSourceType: 'S3',
          storageHealthStatus: 'DEGRADED',
          actionStatus: 'CLEANED'
        })
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({items: [group]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: [makeSource()]}
    })
    await flushPromises()

    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(1)
    expect(apiMocks.listDedupGroups).toHaveBeenCalledWith(
      expect.objectContaining({
        taskId: 11,
        keyword: undefined,
        storageSourceId: undefined,
        status: 'ALL',
        sortBy: 'reclaimableBytes',
        sortOrder: 'desc',
        page: 1,
        pageSize: 10
      })
    )

    const text = wrapper.text()
    expect(text).toContain('冗余簇总数')
    expect(text).toContain('剩余可释放空间')
    expect(text).toContain('12 KB')
    expect(text).toContain('20 KB')
    expect(text).toContain('SHA-256 精确匹配')
    expect(text).toContain('待处理')
    expect(text).toContain('单文件 4 KB')
    expect(text).toContain('活跃副本 2 / 3 份')
    expect(text).toContain('剩余可释放 4 KB')
    expect(text).toContain('推荐保留')
    expect(text).toContain('本地主盘')
    expect(text).toContain('S3 备份')
    expect(text).toContain('本地磁盘')
    expect(text).toContain('未知')
    expect(text).toContain('回收站中')
    expect(text).toContain('已移入回收站')

    const fingerprint = wrapper.find('.fingerprint')
    expect(fingerprint.attributes('title')).toBe(group.fingerprint)
    expect(fingerprint.text()).toContain(`${group.fingerprint.slice(0, 12)}...${group.fingerprint.slice(-6)}`)
  })

  it('debounces keyword search, resets pagination on filter changes and avoids duplicate reset requests', async () => {
    vi.useFakeTimers()
    apiMocks.listDedupGroups.mockResolvedValue(makePage())

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {
        taskId: 11,
        sources: [makeSource(), makeSource({id: 2, name: 'S3 备份', sourceType: 'S3'})]
      }
    })
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(1)

    await wrapper.find('select[aria-label="按冗余簇状态筛选"]').setValue('PENDING')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)
    expect(apiMocks.listDedupGroups.mock.calls[1][0]).toEqual(
      expect.objectContaining({status: 'PENDING', page: 1})
    )

    await wrapper.find('select[aria-label="按存储源筛选冗余簇"]').setValue('2')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(3)
    expect(apiMocks.listDedupGroups.mock.calls[2][0]).toEqual(
      expect.objectContaining({storageSourceId: 2, page: 1})
    )

    await wrapper.find('select[aria-label="冗余簇排序方式"]').setValue('fileSize-asc')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(4)
    expect(apiMocks.listDedupGroups.mock.calls[3][0]).toEqual(
      expect.objectContaining({sortBy: 'fileSize', sortOrder: 'asc', page: 1})
    )

    const keywordInput = wrapper.find('input[aria-label="按文件名、逻辑路径或指纹搜索冗余簇"]')
    await keywordInput.setValue('  report  ')
    await vi.advanceTimersByTimeAsync(200)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(4)
    await vi.advanceTimersByTimeAsync(60)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(5)
    expect(apiMocks.listDedupGroups.mock.calls[4][0]).toEqual(
      expect.objectContaining({keyword: 'report', page: 1})
    )

    await findButton(wrapper, '重置筛选').trigger('click')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(6)
    expect(apiMocks.listDedupGroups.mock.calls[5][0]).toEqual(
      expect.objectContaining({
        keyword: undefined,
        storageSourceId: undefined,
        status: 'ALL',
        sortBy: 'reclaimableBytes',
        sortOrder: 'desc',
        page: 1
      })
    )
    expect((keywordInput.element as HTMLInputElement).value).toBe('')
  })

  it('supports pagination changes and recovers when current page becomes empty', async () => {
    apiMocks.listDedupGroups
      .mockResolvedValueOnce(makePage({total: 25, page: 1, pageSize: 10}))
      .mockResolvedValueOnce(makePage({total: 25, page: 2, pageSize: 10}))
      .mockResolvedValueOnce(makePage({total: 25, page: 1, pageSize: 20}))
      .mockResolvedValueOnce(makePage({total: 25, page: 4, pageSize: 20, items: []}))
      .mockResolvedValueOnce(makePage({total: 25, page: 2, pageSize: 20}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    const pagination = wrapper.findComponent({name: 'ElPagination'})
    pagination.vm.$emit('current-change', 2)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)
    expect(apiMocks.listDedupGroups.mock.calls[1][0]).toEqual(expect.objectContaining({page: 2}))

    pagination.vm.$emit('size-change', 20)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(3)
    expect(apiMocks.listDedupGroups.mock.calls[2][0]).toEqual(
      expect.objectContaining({page: 1, pageSize: 20})
    )

    pagination.vm.$emit('current-change', 4)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(5)
    expect(apiMocks.listDedupGroups.mock.calls[4][0]).toEqual(expect.objectContaining({page: 2}))
    expect(wrapper.findAll('.group-card')).toHaveLength(1)
  })

  it('renders empty states for missing completed task, filtered empty result, and retries on error', async () => {
    apiMocks.listDedupGroups.mockResolvedValueOnce({
      ...makePage(),
      task: null,
      summary: {
        totalGroups: 0,
        pendingGroups: 0,
        resolvedGroups: 0,
        initialReclaimableBytes: 0,
        remainingReclaimableBytes: 0
      },
      total: 0,
      items: []
    })
    const noTaskWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: null, sources: []}
    })
    await flushPromises()
    expect(noTaskWrapper.find('.el-empty-stub').text()).toContain('暂无已完成查重任务')
    expect(apiMocks.listDedupGroups.mock.calls[0][0]).toEqual(
      expect.objectContaining({taskId: undefined})
    )
    noTaskWrapper.unmount()
    apiMocks.listDedupGroups.mockClear()

    apiMocks.listDedupGroups
      .mockResolvedValueOnce(makePage({total: 0, items: []}))
      .mockResolvedValueOnce(makePage({total: 0, items: []}))
    const filteredWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()
    expect(filteredWrapper.find('.el-empty-stub').text()).toContain('未发现可展示的重复文件冗余簇')
    await filteredWrapper.find('select[aria-label="按冗余簇状态筛选"]').setValue('RESOLVED')
    await flushPromises()
    expect(filteredWrapper.find('.el-empty-stub').text()).toContain('没有匹配的冗余簇')
    expect(findButton(filteredWrapper, '重置筛选')).toBeDefined()
    filteredWrapper.unmount()
    apiMocks.listDedupGroups.mockClear()

    apiMocks.listDedupGroups
      .mockRejectedValueOnce(new Error('后端暂不可用'))
      .mockResolvedValueOnce(makePage())
    const errorWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()
    expect(errorWrapper.find('[data-alert-type="error"]').text()).toContain('后端暂不可用')
    await findButton(errorWrapper, '重新加载').trigger('click')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)
    expect(errorWrapper.findAll('.group-card')).toHaveLength(1)
  })
})

describe('DedupGroupListPanel 智能勾选、防全删守卫与在线预览', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    apiMocks.listDedupGroups.mockReset()
  })

  it('smart selects non-recommended active items on current page and emits selection summary', async () => {
    const firstGroup = makeGroup({
      id: 101,
      fileCount: 3,
      activeFileCount: 3,
      reclaimableBytes: 8192,
      remainingReclaimableBytes: 8192,
      items: [
        makeItem({itemId: 1, recommended: true, fileName: 'a.pdf', logicalPath: '/a.pdf'}),
        makeItem({itemId: 2, fileName: 'a-copy1.pdf', logicalPath: '/bak/a-copy1.pdf'}),
        makeItem({itemId: 3, fileName: 'a-copy2.pdf', logicalPath: '/bak/a-copy2.pdf'})
      ]
    })
    const secondGroup = makeGroup({
      id: 102,
      fileCount: 2,
      activeFileCount: 2,
      reclaimableBytes: 4096,
      remainingReclaimableBytes: 4096,
      items: [
        makeItem({itemId: 4, groupId: 102, recommended: true, fileName: 'b.pdf', logicalPath: '/b.pdf'}),
        makeItem({itemId: 5, groupId: 102, fileName: 'b-copy.pdf', logicalPath: '/bak/b-copy.pdf'})
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(
      makePage({total: 2, summary: {...makePage().summary, totalGroups: 2}, items: [firstGroup, secondGroup]})
    )

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    await findButton(wrapper, '智能选中本页非推荐项').trigger('click')
    await flushPromises()

    const checkbox = (itemId: number) =>
      wrapper.find(`tr[data-item-id="${itemId}"] input[type="checkbox"]`)
    expect((checkbox(1).element as HTMLInputElement).checked).toBe(false)
    expect((checkbox(2).element as HTMLInputElement).checked).toBe(true)
    expect((checkbox(3).element as HTMLInputElement).checked).toBe(true)
    expect((checkbox(4).element as HTMLInputElement).checked).toBe(false)
    expect((checkbox(5).element as HTMLInputElement).checked).toBe(true)

    const selectionBar = wrapper.find('.selection-bar')
    expect(selectionBar.text()).toContain('已选 3 项')
    expect(selectionBar.text()).toContain('涉及 2 个冗余簇')
    expect(selectionBar.text()).toContain('12 KB')

    const emitted = wrapper.emitted('selection-change')!
    expect(emitted[emitted.length - 1][0]).toEqual(
      expect.objectContaining({
        itemIds: [2, 3, 5],
        summary: expect.objectContaining({
          selectedCount: 3,
          affectedGroupCount: 2,
          estimatedReclaimableBytes: 12288,
          canSubmit: true
        })
      })
    )

    await findButton(wrapper, '取消勾选').trigger('click')
    await flushPromises()
    expect(wrapper.find('.selection-bar').exists()).toBe(false)
    const afterClear = wrapper.emitted('selection-change')!
    expect(afterClear[afterClear.length - 1][0]).toEqual(
      expect.objectContaining({itemIds: [], summary: expect.objectContaining({selectedCount: 0})})
    )

    await findButton(wrapper, '智能选中本页非推荐项').trigger('click')
    await flushPromises()
    expect(wrapper.find('.selection-bar').exists()).toBe(true)
    await wrapper.find('select[aria-label="按冗余簇状态筛选"]').setValue('PENDING')
    await flushPromises()
    expect(wrapper.find('.selection-bar').exists()).toBe(false)
  })

  it('locks the last unselected active copy per group and disables non-active rows', async () => {
    const group = makeGroup({
      fileCount: 3,
      activeFileCount: 2,
      items: [
        makeItem({itemId: 1, recommended: true}),
        makeItem({itemId: 2, fileName: 'copy.pdf', logicalPath: '/bak/copy.pdf'}),
        makeItem({
          itemId: 3,
          fileName: 'old.pdf',
          logicalPath: '/bak/old.pdf',
          nodeStatus: 'RECYCLED',
          actionStatus: 'CLEANED'
        })
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [group]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    const checkbox = (itemId: number) =>
      wrapper.find(`tr[data-item-id="${itemId}"] input[type="checkbox"]`)
    const recycledLabel = wrapper.find('tr[data-item-id="3"] .el-checkbox-stub')
    expect(checkbox(3).attributes('disabled')).toBeDefined()
    expect(recycledLabel.attributes('title')).toContain('回收站')
    expect(checkbox(1).attributes('disabled')).toBeUndefined()
    expect(checkbox(2).attributes('disabled')).toBeUndefined()

    await checkbox(2).setValue(true)
    await flushPromises()
    expect((checkbox(2).element as HTMLInputElement).checked).toBe(true)
    const lastCopyLabel = wrapper.find('tr[data-item-id="1"] .el-checkbox-stub')
    expect(checkbox(1).attributes('disabled')).toBeDefined()
    expect(lastCopyLabel.attributes('title')).toContain('至少保留 1 份活跃副本')
    expect(checkbox(2).attributes('disabled')).toBeUndefined()

    await checkbox(2).setValue(false)
    await flushPromises()
    expect(checkbox(1).attributes('disabled')).toBeUndefined()
    expect(wrapper.find('.selection-bar').exists()).toBe(false)
    wrapper.unmount()

    const singleActiveGroup = makeGroup({
      fileCount: 2,
      activeFileCount: 1,
      groupStatus: 'RESOLVED',
      remainingReclaimableBytes: 0,
      items: [
        makeItem({itemId: 11}),
        makeItem({itemId: 12, nodeStatus: 'PURGED', actionStatus: 'CLEANED'})
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(
      makePage({total: 1, items: [singleActiveGroup]})
    )
    const resolvedWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 12, sources: []}
    })
    await flushPromises()
    const activeCheckbox = resolvedWrapper.find('tr[data-item-id="11"] input[type="checkbox"]')
    expect(activeCheckbox.attributes('disabled')).toBeDefined()
    expect(
      resolvedWrapper.find('tr[data-item-id="11"] .el-checkbox-stub').attributes('title')
    ).toContain('仅剩 1 份活跃副本')
    expect(
      resolvedWrapper.find('tr[data-item-id="12"] .el-checkbox-stub').attributes('title')
    ).toContain('彻底销毁')
  })

  it('opens VfsPreviewDialog with mapped node for previewable active copy and disables blocked ones', async () => {
    const group = makeGroup({
      fileSize: 4096,
      items: [
        makeItem({itemId: 1, virtualNodeId: 501, fileSize: null, storageHealthStatus: 'ONLINE'}),
        makeItem({
          itemId: 2,
          virtualNodeId: 502,
          fileName: 'offline.pdf',
          storageHealthStatus: 'OFFLINE'
        }),
        makeItem({
          itemId: 3,
          virtualNodeId: 503,
          fileName: 'recycled.pdf',
          nodeStatus: 'RECYCLED',
          actionStatus: 'CLEANED'
        }),
        makeItem({
          itemId: 4,
          virtualNodeId: 504,
          fileName: 'disabled.pdf',
          storageHealthStatus: 'DISABLED'
        })
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [group]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    const previewButton = (itemId: number) =>
      wrapper
        .find(`tr[data-item-id="${itemId}"]`)
        .findAll('button')
        .find((button) => button.text().trim() === '预览')!

    expect(previewButton(1).attributes('disabled')).toBeUndefined()
    expect(previewButton(2).attributes('disabled')).toBeDefined()
    expect(previewButton(2).attributes('title')).toContain('当前离线')
    expect(previewButton(3).attributes('disabled')).toBeDefined()
    expect(previewButton(3).attributes('title')).toContain('回收站')
    expect(previewButton(4).attributes('disabled')).toBeDefined()
    expect(previewButton(4).attributes('title')).toContain('已停用')

    await previewButton(1).trigger('click')
    await flushPromises()
    const dialog = wrapper.findComponent({name: 'VfsPreviewDialog'})
    expect(dialog.exists()).toBe(true)
    expect(dialog.props('modelValue')).toBe(true)
    expect(dialog.props('node')).toEqual({
      id: 501,
      parentId: 10,
      nodeType: 'FILE',
      name: 'report.pdf',
      logicalPath: '/docs/report.pdf',
      fileSize: 4096,
      mimeType: 'application/pdf',
      storageSourceId: 1,
      storageSourceName: '本地主盘',
      storageSourceType: 'LOCAL',
      storageHealthStatus: 'ONLINE',
      createdAt: '2026-12-29T10:00:00Z',
      updatedAt: '2026-12-30T09:00:00Z'
    })
    expect(wrapper.find('.vfs-preview-dialog-stub').text()).toContain('/docs/report.pdf')

    dialog.vm.$emit('update:modelValue', false)
    await nextTick()
    expect(wrapper.find('.vfs-preview-dialog-stub').exists()).toBe(false)
  })

  it('loads text preview content in real VfsPreviewDialog across repeated opens for txt and json', async () => {
    apiMocks.fetchTextPreview.mockReset()
    apiMocks.fetchTextPreview
      .mockResolvedValueOnce({content: 'hello text file', loadedBytes: 15, totalBytes: 15, truncated: false, httpStatus: 206})
      .mockResolvedValueOnce({content: '{"ok":true}', loadedBytes: 11, totalBytes: 11, truncated: false, httpStatus: 206})

    const group = makeGroup({
      fileSize: 128,
      items: [
        makeItem({
          itemId: 1,
          virtualNodeId: 601,
          fileName: 'notes.txt',
          logicalPath: '/docs/notes.txt',
          mimeType: 'text/plain',
          fileSize: 15
        }),
        makeItem({
          itemId: 2,
          virtualNodeId: 602,
          fileName: 'config.json',
          logicalPath: '/docs/config.json',
          mimeType: 'application/json',
          fileSize: 11
        })
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [group]}))

    const wrapper = mount(DedupGroupListPanel, {
      global: {
        stubs: {
          ElButton: ElButtonStub,
          ElCard: ElCardStub,
          ElInput: ElInputStub,
          ElSelect: ElSelectStub,
          ElOption: ElOptionStub,
          ElTag: ElTagStub,
          ElCheckbox: ElCheckboxStub,
          ElAlert: ElAlertStub,
          ElEmpty: ElEmptyStub,
          ElPagination: ElPaginationStub,
          ElDialog: ElDialogStub,
          ElIcon: true
        }
      },
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    const previewBtn = (itemId: number) =>
      wrapper
        .find(`tr[data-item-id="${itemId}"]`)
        .findAll('button')
        .find((button) => button.text().trim() === '预览')!

    await previewBtn(1).trigger('click')
    await flushPromises()
    expect(apiMocks.fetchTextPreview).toHaveBeenCalledTimes(1)
    expect(apiMocks.fetchTextPreview.mock.calls[0][0]).toBe(601)
    expect(wrapper.text()).toContain('hello text file')

    const dialog = wrapper.findComponent({name: 'VfsPreviewDialog'})
    dialog.vm.$emit('update:modelValue', false)
    await flushPromises()

    await previewBtn(2).trigger('click')
    await flushPromises()
    expect(apiMocks.fetchTextPreview).toHaveBeenCalledTimes(2)
    expect(apiMocks.fetchTextPreview.mock.calls[1][0]).toBe(602)
    expect(wrapper.text()).toContain('{"ok":true}')
    wrapper.unmount()
  })

  it('avoids duplicate requests on Element Plus clear->input sequence and cancels pending debounce on filter/page change', async () => {
    vi.useFakeTimers()
    apiMocks.listDedupGroups.mockResolvedValue(
      makePage({
        total: 30,
        pageSize: 10,
        items: [makeGroup({id: 1})]
      })
    )

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()
    apiMocks.listDedupGroups.mockClear()

    // 模拟 Element Plus ElInput 真实清空顺序：update:modelValue('') -> clear -> input('')
    const elInput = wrapper.findComponent({name: 'ElInput'})
    elInput.vm.$emit('update:modelValue', 'report')
    elInput.vm.$emit('input', 'report')
    await vi.advanceTimersByTimeAsync(260)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(1)
    apiMocks.listDedupGroups.mockClear()

    elInput.vm.$emit('update:modelValue', '')
    elInput.vm.$emit('clear')
    elInput.vm.$emit('input', '')
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(1)
    apiMocks.listDedupGroups.mockClear()

    // 输入关键词后 250ms 内切换翻页，不得重发或把页码拉回第 1 页
    elInput.vm.$emit('update:modelValue', 'draft')
    elInput.vm.$emit('input', 'draft')
    const pagination = wrapper.findComponent({name: 'ElPagination'})
    pagination.vm.$emit('current-change', 2)
    await flushPromises()
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(1)
    expect(apiMocks.listDedupGroups.mock.calls[0][0]).toEqual(
      expect.objectContaining({page: 2, keyword: 'draft'})
    )
    wrapper.unmount()
  })

  it('clears stale items/selection/dialog/undo banner on taskId change and hides old list on failure', async () => {
    const group11 = makeGroup({
      id: 111,
      items: [
        makeItem({itemId: 1, recommended: true, fileName: 'task11-a.pdf', logicalPath: '/task11-a.pdf'}),
        makeItem({itemId: 2, fileName: 'task11-b.pdf', logicalPath: '/task11-b.pdf'})
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValueOnce(makePage({task: makeTask({id: 11}), total: 1, items: [group11]}))
    apiMocks.cleanDedupItems.mockResolvedValueOnce({
      taskId: 11,
      batchId: '11111111-2222-3333-4444-555555555555',
      cleanedCount: 1,
      affectedGroupCount: 1,
      estimatedReclaimableBytes: 4096
    })
    apiMocks.listDedupGroups.mockResolvedValueOnce(makePage({task: makeTask({id: 11}), total: 1, items: [group11]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    await wrapper.find('button[aria-label="清理冗余簇 #111 的非推荐副本"]').trigger('click')
    await findButton(wrapper, '确认安全清理').trigger('click')
    await flushPromises()
    await flushPromises()
    expect(wrapper.find('.undo-banner').exists()).toBe(true)

    await wrapper.find('button[aria-label="清理冗余簇 #111 的非推荐副本"]').trigger('click')
    expect(wrapper.findComponent({name: 'DedupCleanConfirmDialog'}).exists()).toBe(true)

    let rejectTask12!: (reason?: unknown) => void
    apiMocks.listDedupGroups.mockReturnValueOnce(
      new Promise<DedupGroupPageResponse>((_, reject) => {
        rejectTask12 = reject
      })
    )

    await wrapper.setProps({taskId: 12})
    await nextTick()
    expect(wrapper.findComponent({name: 'DedupCleanConfirmDialog'}).exists()).toBe(false)
    expect(wrapper.find('.undo-banner').exists()).toBe(false)
    expect(wrapper.findAll('.group-card')).toHaveLength(0)

    rejectTask12(new Error('任务 #12 查询失败'))
    await flushPromises()
    expect(wrapper.text()).toContain('任务 #12 查询失败')
    expect(wrapper.findAll('.group-card')).toHaveLength(0)
    expect(wrapper.find('.group-list').exists()).toBe(false)
    expect(wrapper.find('.undo-banner').exists()).toBe(false)
    wrapper.unmount()
  })

  it('disables checkboxes and cleanup actions while list groups request is loading', async () => {
    const group = makeGroup({
      id: 101,
      items: [
        makeItem({itemId: 1, recommended: true}),
        makeItem({itemId: 2, fileName: 'copy.pdf', logicalPath: '/bak/copy.pdf'})
      ]
    })
    let resolveRefresh!: (value: DedupGroupPageResponse) => void
    apiMocks.listDedupGroups
      .mockResolvedValueOnce(makePage({total: 1, items: [group]}))
      .mockReturnValueOnce(
        new Promise<DedupGroupPageResponse>((resolve) => {
          resolveRefresh = resolve
        })
      )

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    await wrapper.find('tr[data-item-id="2"] input[type="checkbox"]').setValue(true)
    await flushPromises()
    await findButton(wrapper, '刷新列表').trigger('click')
    await nextTick()

    expect(wrapper.find('tr[data-item-id="2"] input[type="checkbox"]').attributes('disabled')).toBeDefined()
    expect(findButton(wrapper, '安全清理选中项（1）').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="清理冗余簇 #101 的非推荐副本"]').attributes('disabled')).toBeDefined()

    resolveRefresh(makePage({total: 1, items: [group]}))
    await flushPromises()
    wrapper.unmount()
  })
})

describe('DedupCenterView 冗余簇面板集成', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    apiMocks.listDedupGroups.mockReset()
    apiMocks.listDedupTasks.mockReset()
    apiMocks.getDedupTask.mockReset()
    apiMocks.triggerDedupScan.mockReset()
    apiMocks.listSources.mockReset()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('mounts completed task group panel and reloads groups when switching historical task', async () => {
    const latestTask = makeTask({id: 12, duplicateGroups: 1})
    const olderTask = makeTask({id: 11, duplicateGroups: 2})
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValue([latestTask, olderTask])
    apiMocks.listDedupGroups.mockResolvedValue(makePage({task: latestTask}))

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()

    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(1)
    expect(apiMocks.listDedupGroups.mock.calls[0][0]).toEqual(
      expect.objectContaining({taskId: 12})
    )
    expect(wrapper.find('.dedup-group-panel').exists()).toBe(true)
    expect(wrapper.findAll('.group-card')).toHaveLength(1)

    await wrapper.find('select[aria-label="切换历史查重任务"]').setValue('11')
    await flushPromises()
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)
    expect(apiMocks.listDedupGroups.mock.calls[1][0]).toEqual(
      expect.objectContaining({taskId: 11, page: 1})
    )
    wrapper.unmount()
  })

  it('keeps placeholder while task is RUNNING and mounts group panel after polling completes', async () => {
    vi.useFakeTimers()
    const runningTask = makeTask({id: 7, status: 'RUNNING', finishedAt: null, durationMs: null})
    const doneTask = makeTask({id: 7, status: 'COMPLETED'})
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValueOnce([runningTask]).mockResolvedValueOnce([doneTask])
    apiMocks.getDedupTask.mockResolvedValueOnce(doneTask)
    apiMocks.listDedupGroups.mockResolvedValue(makePage({task: doneTask}))

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()
    expect(wrapper.find('.dedup-group-panel').exists()).toBe(false)
    expect(wrapper.text()).toContain('正在后台扫描中')
    expect(apiMocks.listDedupGroups).not.toHaveBeenCalled()

    await vi.advanceTimersByTimeAsync(DEDUP_POLL_INTERVAL_MS)
    await flushPromises()
    await flushPromises()

    expect(apiMocks.getDedupTask).toHaveBeenCalledWith(7)
    expect(apiMocks.messageSuccess).toHaveBeenCalledTimes(1)
    expect(apiMocks.listDedupGroups).toHaveBeenCalledWith(
      expect.objectContaining({taskId: 7})
    )
    expect(wrapper.find('.dedup-group-panel').exists()).toBe(true)
    expect(wrapper.findAll('.group-card')).toHaveLength(1)
    wrapper.unmount()
  })

  it('hides group panel and shows failure placeholder when selected task is FAILED', async () => {
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValue([
      makeTask({id: 15, status: 'FAILED', errorMessage: '远端存储读取失败', finishedAt: null, durationMs: null})
    ])

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()

    expect(wrapper.find('.dedup-group-panel').exists()).toBe(false)
    expect(wrapper.text()).toContain('未生成冗余簇对比结果')
    expect(apiMocks.listDedupGroups).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
