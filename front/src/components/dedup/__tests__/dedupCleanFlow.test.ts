// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from 'vitest'
import {flushPromises, mount} from '@vue/test-utils'
import {defineComponent, h, nextTick} from 'vue'
import {ApiError} from '@/api/http'
import type {
  DedupCleanResponse,
  DedupGroupItemResponse,
  DedupGroupPageResponse,
  DedupGroupResponse,
  DedupTaskResponse
} from '@/api/dedup'
import type {StorageSourceResponse} from '@/api/sources'
import type {SnapshotRollbackResponse} from '@/api/snapshots'

const apiMocks = vi.hoisted(() => ({
  listDedupGroups: vi.fn(),
  cleanDedupItems: vi.fn(),
  listDedupTasks: vi.fn(),
  getDedupTask: vi.fn(),
  triggerDedupScan: vi.fn(),
  rollbackSnapshotBatch: vi.fn(),
  listSources: vi.fn(),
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
vi.mock('@/api/snapshots', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/snapshots')>()
  return {...actual, rollbackSnapshotBatch: apiMocks.rollbackSnapshotBatch}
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

import DedupCleanConfirmDialog from '../DedupCleanConfirmDialog.vue'
import DedupGroupListPanel from '../DedupGroupListPanel.vue'
import DedupCenterView from '@/views/DedupCenterView.vue'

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
          onClick: (event: MouseEvent) => {
            if (!props.disabled && !props.loading) emit('click', event)
          }
        },
        slots.default?.()
      )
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
          onChange: (event: Event) => {
            const raw = (event.target as HTMLSelectElement).value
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

const ElCardStub = defineComponent({
  name: 'ElCard',
  setup(_, {slots}) {
    return () => h('div', {class: 'el-card-stub'}, [slots.header?.(), slots.default?.()])
  }
})

const mountOptions = {
  global: {
    stubs: {
      ElButton: ElButtonStub,
      ElCard: ElCardStub,
      ElDialog: ElDialogStub,
      ElTag: ElTagStub,
      ElAlert: ElAlertStub,
      ElInput: true,
      ElSelect: true,
      ElOption: true,
      ElCheckbox: true,
      ElEmpty: true,
      ElPagination: true,
      VfsPreviewDialog: true
    }
  }
}

const interactiveMountOptions = {
  global: {
    stubs: {
      ElButton: ElButtonStub,
      ElCard: ElCardStub,
      ElDialog: ElDialogStub,
      ElTag: ElTagStub,
      ElAlert: ElAlertStub,
      ElInput: true,
      ElSelect: ElSelectStub,
      ElOption: ElOptionStub,
      ElCheckbox: ElCheckboxStub,
      ElEmpty: true,
      ElPagination: true,
      VfsPreviewDialog: true
    }
  }
}

function makeSource(overrides: Partial<StorageSourceResponse> = {}): StorageSourceResponse {
  return {
    id: 1,
    name: '本地主盘',
    sourceType: 'LOCAL',
    basePath: '/data',
    healthStatus: 'ONLINE',
    priorityWeight: 50,
    ...overrides
  } as StorageSourceResponse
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
    duplicateGroups: 2,
    reclaimableBytes: 12288,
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
    fingerprint: 'a'.repeat(64),
    fileSize: 4096,
    fileCount: 3,
    activeFileCount: 3,
    reclaimableBytes: 8192,
    remainingReclaimableBytes: 8192,
    groupStatus: 'PENDING',
    items: [],
    ...overrides
  }
}

function makePage(overrides: Partial<DedupGroupPageResponse> = {}): DedupGroupPageResponse {
  return {
    task: makeTask(),
    summary: {
      totalGroups: 2,
      pendingGroups: 2,
      resolvedGroups: 0,
      initialReclaimableBytes: 12288,
      remainingReclaimableBytes: 12288
    },
    page: 1,
    pageSize: 10,
    total: 2,
    items: [makeCleanableGroup(), makeSecondGroup()],
    ...overrides
  }
}

function makeCleanableGroup(): DedupGroupResponse {
  return makeGroup({
    id: 101,
    items: [
      makeItem({itemId: 1, recommended: true, fileName: 'a.pdf', logicalPath: '/a.pdf'}),
      makeItem({itemId: 2, fileName: 'a-copy1.pdf', logicalPath: '/bak/a-copy1.pdf'}),
      makeItem({itemId: 3, fileName: 'a-copy2.pdf', logicalPath: '/bak/a-copy2.pdf'})
    ]
  })
}

function makeSecondGroup(): DedupGroupResponse {
  return makeGroup({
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
}

function makeCleanResponse(overrides: Partial<DedupCleanResponse> = {}): DedupCleanResponse {
  return {
    taskId: 11,
    batchId: '11111111-2222-3333-4444-555555555555',
    cleanedCount: 3,
    affectedGroupCount: 2,
    estimatedReclaimableBytes: 12288,
    ...overrides
  }
}

function makeRollbackResponse(overrides: Partial<SnapshotRollbackResponse> = {}): SnapshotRollbackResponse {
  return {
    batchId: '11111111-2222-3333-4444-555555555555',
    opType: 'DEDUP_CLEAN',
    restoredCount: 3,
    cascadedDescendantCount: 0,
    fallbackToRootCount: 0,
    rolledBackAt: '2026-12-30T10:05:00Z',
    ...overrides
  }
}

function createDeferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return {promise, resolve, reject}
}

function findButton(wrapper: ReturnType<typeof mount>, text: string) {
  const button = wrapper.findAll('button').find((item) => item.text().trim() === text)
  expect(button, `未找到按钮「${text}」`).toBeDefined()
  return button!
}

describe('DedupCleanConfirmDialog 二次确认弹窗', () => {
  it('renders cross-group and single-group summaries, warning copy and submit lock states', async () => {
    const wrapper = mount(DedupCleanConfirmDialog, {
      ...mountOptions,
      props: {
        modelValue: true,
        selectedCount: 3,
        affectedGroupCount: 2,
        estimatedReclaimableBytes: 12288
      }
    })

    const text = wrapper.text()
    expect(text).toContain('确认跨组清理冗余副本')
    expect(text).toContain('即将跨 2 个冗余簇清理 3 个冗余副本')
    expect(text).toContain('12 KB')
    expect(text).toContain('仅移入虚拟回收站，可通过操作快照一键撤销')
    expect(text).toContain('DEDUP_CLEAN')

    await findButton(wrapper, '确认安全清理').trigger('click')
    expect(wrapper.emitted('confirm')).toHaveLength(1)
    await findButton(wrapper, '取消').trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([[false]])

    await wrapper.setProps({submitting: true})
    expect(findButton(wrapper, '确认安全清理').attributes('disabled')).toBeDefined()
    expect(findButton(wrapper, '取消').attributes('disabled')).toBeDefined()
    await findButton(wrapper, '确认安全清理').trigger('click')
    expect(wrapper.emitted('confirm')).toHaveLength(1)

    await wrapper.setProps({
      submitting: false,
      disabled: true,
      error: '选中副本已被其他操作变更',
      affectedGroupCount: 1,
      selectedCount: 2,
      modelValue: true
    })
    expect(wrapper.text()).toContain('确认清理冗余副本')
    expect(wrapper.text()).toContain('即将从单个冗余簇清理 2 个冗余副本')
    expect(wrapper.find('[data-alert-type="error"]').text()).toContain('选中副本已被其他操作变更')
    expect(findButton(wrapper, '确认安全清理').attributes('disabled')).toBeDefined()
  })
})

describe('DedupGroupListPanel 安全清洗与互斥交互', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    apiMocks.listDedupGroups.mockReset()
    apiMocks.cleanDedupItems.mockReset()
    apiMocks.listDedupTasks.mockReset()
    apiMocks.getDedupTask.mockReset()
    apiMocks.triggerDedupScan.mockReset()
    apiMocks.rollbackSnapshotBatch.mockReset()
    apiMocks.listSources.mockReset()
  })

  it('cleans cross-group selected items after confirmation, emits busy state and refreshes list', async () => {
    apiMocks.listDedupGroups.mockResolvedValue(makePage())
    const deferred = createDeferred<DedupCleanResponse>()
    apiMocks.cleanDedupItems.mockReturnValueOnce(deferred.promise)

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    await findButton(wrapper, '智能选中本页非推荐项').trigger('click')
    await flushPromises()
    await findButton(wrapper, '安全清理选中项（3）').trigger('click')

    const dialog = wrapper.findComponent({name: 'DedupCleanConfirmDialog'})
    expect(dialog.exists()).toBe(true)
    expect(dialog.props()).toEqual(
      expect.objectContaining({
        modelValue: true,
        selectedCount: 3,
        affectedGroupCount: 2,
        estimatedReclaimableBytes: 12288
      })
    )

    await findButton(wrapper, '确认安全清理').trigger('click')
    await nextTick()
    expect(apiMocks.cleanDedupItems).toHaveBeenCalledWith({itemIds: [2, 3, 5]})
    expect(wrapper.emitted('clean-busy-change')).toEqual([[true]])
    expect(dialog.props('submitting')).toBe(true)

    deferred.resolve(makeCleanResponse())
    await flushPromises()
    await flushPromises()

    expect(apiMocks.messageSuccess).toHaveBeenCalledWith(
      '已安全清理 3 个冗余副本（涉及 2 组），预计可释放 12 KB'
    )
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)
    expect(wrapper.emitted('clean-busy-change')).toEqual([[true], [false]])
    expect(wrapper.findComponent({name: 'DedupCleanConfirmDialog'}).exists()).toBe(false)
    expect(wrapper.find('.selection-bar').exists()).toBe(false)
  })

  it('cleans non-recommended copies of a single group without altering cross-group selection', async () => {
    apiMocks.listDedupGroups.mockResolvedValue(makePage())
    apiMocks.cleanDedupItems.mockResolvedValue(
      makeCleanResponse({cleanedCount: 1, affectedGroupCount: 1, estimatedReclaimableBytes: 4096})
    )

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    await wrapper
      .find('button[aria-label="清理冗余簇 #102 的非推荐副本"]')
      .trigger('click')
    const dialog = wrapper.findComponent({name: 'DedupCleanConfirmDialog'})
    expect(dialog.exists()).toBe(true)
    expect(dialog.props()).toEqual(
      expect.objectContaining({
        selectedCount: 1,
        affectedGroupCount: 1,
        estimatedReclaimableBytes: 4096
      })
    )
    expect(wrapper.find('.selection-bar').exists()).toBe(false)

    apiMocks.cleanDedupItems.mockClear()
    await findButton(wrapper, '确认安全清理').trigger('click')
    await flushPromises()
    await flushPromises()

    expect(apiMocks.cleanDedupItems).toHaveBeenCalledWith({itemIds: [5]})
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)
    expect(wrapper.find('.selection-bar').exists()).toBe(false)
  })

  it('truncates smart selection at 200 items and locks actions while scanning', async () => {
    const manyCopies = Array.from({length: 201}, (_, index) =>
      makeItem({
        itemId: index + 2,
        fileName: `copy-${index + 2}.pdf`,
        logicalPath: `/bak/copy-${index + 2}.pdf`
      })
    )
    const bigGroup = makeGroup({
      id: 201,
      fileCount: 202,
      activeFileCount: 202,
      reclaimableBytes: 201 * 4096,
      remainingReclaimableBytes: 201 * 4096,
      items: [makeItem({itemId: 1, recommended: true}), ...manyCopies]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [bigGroup]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: [], scanning: false}
    })
    await flushPromises()

    await findButton(wrapper, '智能选中本页非推荐项').trigger('click')
    await flushPromises()
    expect(apiMocks.messageWarning).toHaveBeenCalledWith(
      expect.stringContaining('单次批量清理最多支持 200 项')
    )
    expect(wrapper.find('.selection-bar').text()).toContain('已选 200 项')
    expect(findButton(wrapper, '安全清理选中项（200）').attributes('disabled')).toBeUndefined()

    await wrapper.setProps({scanning: true})
    expect(findButton(wrapper, '安全清理选中项（200）').attributes('disabled')).toBeDefined()
    expect(findButton(wrapper, '智能选中本页非推荐项').attributes('disabled')).toBeDefined()
    expect(
      wrapper.find('button[aria-label="清理冗余簇 #201 的非推荐副本"]').attributes('disabled')
    ).toBeDefined()
    expect(
      wrapper.find('button[aria-label="清理冗余簇 #201 的非推荐副本"]').attributes('title')
    ).toContain('查重扫描执行中')

    await wrapper.setProps({scanning: false})
    expect(findButton(wrapper, '安全清理选中项（200）').attributes('disabled')).toBeUndefined()
  })

  it('disables single-group cleanup for resolved groups and keeps dialog confirm locked while scanning', async () => {
    const resolvedGroup = makeGroup({
      id: 103,
      fileCount: 2,
      activeFileCount: 1,
      groupStatus: 'RESOLVED',
      remainingReclaimableBytes: 0,
      items: [
        makeItem({itemId: 21}),
        makeItem({itemId: 22, nodeStatus: 'RECYCLED', actionStatus: 'CLEANED'})
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [resolvedGroup]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()
    const groupButton = wrapper.find('button[aria-label="清理冗余簇 #103 的非推荐副本"]')
    expect(groupButton.attributes('disabled')).toBeDefined()
    expect(groupButton.attributes('title')).toContain('仅剩 1 份活跃副本')
    wrapper.unmount()

    const activeGroup = makeCleanableGroup()
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [activeGroup]}))
    const dialogWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: [], scanning: false}
    })
    await flushPromises()
    await dialogWrapper
      .find('button[aria-label="清理冗余簇 #101 的非推荐副本"]')
      .trigger('click')
    expect(dialogWrapper.findComponent({name: 'DedupCleanConfirmDialog'}).props('disabled')).toBe(false)
    await dialogWrapper.setProps({scanning: true})
    expect(dialogWrapper.findComponent({name: 'DedupCleanConfirmDialog'}).props('disabled')).toBe(true)
    expect(findButton(dialogWrapper, '确认安全清理').attributes('disabled')).toBeDefined()
  })

  it('shows inline rollback error, blocks duplicate undo while busy, supports fallback warning and dismiss', async () => {
    apiMocks.listDedupGroups.mockResolvedValue(makePage())
    apiMocks.cleanDedupItems.mockResolvedValue(makeCleanResponse())

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: [], scanning: false}
    })
    await flushPromises()
    await wrapper.find('button[aria-label="清理冗余簇 #102 的非推荐副本"]').trigger('click')
    await findButton(wrapper, '确认安全清理').trigger('click')
    await flushPromises()
    await flushPromises()

    const banner = wrapper.find('.undo-banner')
    expect(banner.exists()).toBe(true)
    expect(banner.text()).toContain('批次 11111111')
    expect(banner.find('.el-tag-stub').attributes('title')).toBe(
      '11111111-2222-3333-4444-555555555555'
    )

    await wrapper.setProps({scanning: true})
    expect(findButton(wrapper, '立即撤销').attributes('disabled')).toBeDefined()
    await wrapper.setProps({scanning: false})
    expect(findButton(wrapper, '立即撤销').attributes('disabled')).toBeUndefined()

    apiMocks.rollbackSnapshotBatch.mockRejectedValueOnce(new Error('批次节点状态已变化，暂不可回滚'))
    await findButton(wrapper, '立即撤销').trigger('click')
    await flushPromises()
    expect(wrapper.find('.undo-banner-error').text()).toContain('批次节点状态已变化，暂不可回滚')
    expect(wrapper.find('.undo-banner').exists()).toBe(true)
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)
    expect(findButton(wrapper, '立即撤销').attributes('disabled')).toBeUndefined()

    apiMocks.rollbackSnapshotBatch.mockResolvedValueOnce(makeRollbackResponse({fallbackToRootCount: 1}))
    await findButton(wrapper, '立即撤销').trigger('click')
    await flushPromises()
    await flushPromises()
    expect(apiMocks.messageWarning).toHaveBeenCalledWith(
      '已回滚查重清理操作（3 项），1 项因原父目录失效已回退至根目录 /'
    )
    expect(wrapper.find('.undo-banner').exists()).toBe(false)
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(3)
    wrapper.unmount()

    apiMocks.cleanDedupItems.mockResolvedValueOnce(makeCleanResponse())
    apiMocks.listDedupGroups.mockClear()
    const dismissWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()
    await findButton(dismissWrapper, '智能选中本页非推荐项').trigger('click')
    await flushPromises()
    await findButton(dismissWrapper, '安全清理选中项（3）').trigger('click')
    await findButton(dismissWrapper, '确认安全清理').trigger('click')
    await flushPromises()
    await flushPromises()
    expect(dismissWrapper.find('.undo-banner').exists()).toBe(true)
    apiMocks.rollbackSnapshotBatch.mockClear()
    await dismissWrapper.find('button[aria-label="关闭撤销提示"]').trigger('click')
    expect(dismissWrapper.find('.undo-banner').exists()).toBe(false)
    expect(apiMocks.rollbackSnapshotBatch).not.toHaveBeenCalled()
  })

  it('always emits clean-busy-change false when unmounted mid-clean or mid-undo', async () => {
    apiMocks.listDedupGroups.mockResolvedValue(makePage())
    const cleanDeferred = createDeferred<DedupCleanResponse>()
    apiMocks.cleanDedupItems.mockReturnValueOnce(cleanDeferred.promise)

    const cleanBusySpy = vi.fn()
    const cleanWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: [], onCleanBusyChange: cleanBusySpy}
    })
    await flushPromises()
    await cleanWrapper.find('button[aria-label="清理冗余簇 #102 的非推荐副本"]').trigger('click')
    await findButton(cleanWrapper, '确认安全清理').trigger('click')
    await nextTick()
    expect(cleanBusySpy.mock.calls).toEqual([[true]])
    cleanWrapper.unmount()
    expect(cleanBusySpy.mock.calls).toEqual([[true], [false]])
    cleanDeferred.resolve(makeCleanResponse())
    await flushPromises()
    expect(cleanBusySpy.mock.calls).toEqual([[true], [false]])

    apiMocks.cleanDedupItems.mockResolvedValueOnce(makeCleanResponse())
    const undoDeferred = createDeferred<SnapshotRollbackResponse>()
    apiMocks.rollbackSnapshotBatch.mockReturnValueOnce(undoDeferred.promise)
    const undoBusySpy = vi.fn()
    const undoWrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: [], onCleanBusyChange: undoBusySpy}
    })
    await flushPromises()
    await undoWrapper.find('button[aria-label="清理冗余簇 #102 的非推荐副本"]').trigger('click')
    await findButton(undoWrapper, '确认安全清理').trigger('click')
    await flushPromises()
    await flushPromises()

    undoBusySpy.mockClear()
    await findButton(undoWrapper, '立即撤销').trigger('click')
    await nextTick()
    expect(undoBusySpy.mock.calls).toEqual([[true]])
    undoWrapper.unmount()
    expect(undoBusySpy.mock.calls).toEqual([[true], [false]])
    undoDeferred.resolve(makeRollbackResponse())
    await flushPromises()
    expect(undoBusySpy.mock.calls).toEqual([[true], [false]])
  })

  it('keeps dialog open with inline 409 error, releases busy state, and allows retry/cancel', async () => {
    apiMocks.listDedupGroups.mockResolvedValue(makePage())
    apiMocks.cleanDedupItems.mockRejectedValueOnce(new ApiError(409, '每个冗余簇至少保留 1 份活跃副本'))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()
    await wrapper.find('button[aria-label="清理冗余簇 #102 的非推荐副本"]').trigger('click')
    await findButton(wrapper, '确认安全清理').trigger('click')
    await flushPromises()

    const dialog = wrapper.findComponent({name: 'DedupCleanConfirmDialog'})
    expect(dialog.exists()).toBe(true)
    expect(dialog.text()).toContain('每个冗余簇至少保留 1 份活跃副本')
    expect(wrapper.emitted('clean-busy-change')).toEqual([[true], [false]])
    expect(dialog.props('submitting')).toBe(false)
    expect(findButton(wrapper, '确认安全清理').attributes('disabled')).toBeUndefined()

    await findButton(wrapper, '取消').trigger('click')
    await nextTick()
    expect(wrapper.findComponent({name: 'DedupCleanConfirmDialog'}).exists()).toBe(false)
    wrapper.unmount()
  })

  it('warns when single-group cleanup truncates above 200 items', async () => {
    const extraCopies = Array.from({length: 204}, (_, index) =>
      makeItem({
        itemId: index + 2,
        fileName: `copy-${index + 2}.pdf`,
        logicalPath: `/bak/copy-${index + 2}.pdf`
      })
    )
    const hugeGroup = makeGroup({
      id: 301,
      fileCount: 205,
      activeFileCount: 205,
      reclaimableBytes: 204 * 4096,
      remainingReclaimableBytes: 204 * 4096,
      items: [makeItem({itemId: 1, recommended: true}), ...extraCopies]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [hugeGroup]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...mountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    await wrapper.find('button[aria-label="清理冗余簇 #301 的非推荐副本"]').trigger('click')
    expect(apiMocks.messageWarning).toHaveBeenCalledWith(
      expect.stringContaining('剩余 4 项请分批清理')
    )
    const dialog = wrapper.findComponent({name: 'DedupCleanConfirmDialog'})
    expect(dialog.exists()).toBe(true)
    expect(dialog.props('selectedCount')).toBe(200)
    wrapper.unmount()
  })

  it('displays upper-bound estimate hint in selection bar and confirm dialog for partially selected shared-object groups', async () => {
    const sharedGroup = makeGroup({
      id: 401,
      fileSize: 4096,
      fileCount: 3,
      activeFileCount: 3,
      reclaimableBytes: 4096,
      remainingReclaimableBytes: 4096,
      items: [
        makeItem({itemId: 1, groupId: 401, recommended: true, fileName: 's-a.pdf', logicalPath: '/s-a.pdf'}),
        makeItem({itemId: 2, groupId: 401, fileName: 's-b.pdf', logicalPath: '/s-b.pdf'}),
        makeItem({itemId: 3, groupId: 401, fileName: 's-c.pdf', logicalPath: '/s-c.pdf'})
      ]
    })
    apiMocks.listDedupGroups.mockResolvedValue(makePage({total: 1, items: [sharedGroup]}))

    const wrapper = mount(DedupGroupListPanel, {
      ...interactiveMountOptions,
      props: {taskId: 11, sources: []}
    })
    await flushPromises()

    await wrapper.find('tr[data-item-id="2"] input[type="checkbox"]').setValue(true)
    await flushPromises()
    expect(wrapper.find('.selection-bar').text()).toContain('至多可释放')
    expect(wrapper.find('.selection-bar').text()).toContain('含共享物理对象')

    await findButton(wrapper, '安全清理选中项（1）').trigger('click')
    const dialog = wrapper.findComponent({name: 'DedupCleanConfirmDialog'})
    expect(dialog.props('isUpperBoundEstimate')).toBe(true)
    expect(dialog.text()).toContain('至多可释放空间')
    expect(dialog.text()).toContain('含共享物理对象')

    await findButton(wrapper, '取消').trigger('click')
    await wrapper.find('tr[data-item-id="3"] input[type="checkbox"]').setValue(true)
    await flushPromises()
    expect(wrapper.find('.selection-bar').text()).toContain('预计可释放')
    expect(wrapper.find('.selection-bar').text()).not.toContain('至多可释放')
    wrapper.unmount()
  })
})

describe('DedupCenterView 清洗与扫描互斥', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    apiMocks.listDedupGroups.mockReset()
    apiMocks.cleanDedupItems.mockReset()
    apiMocks.listDedupTasks.mockReset()
    apiMocks.getDedupTask.mockReset()
    apiMocks.triggerDedupScan.mockReset()
    apiMocks.rollbackSnapshotBatch.mockReset()
    apiMocks.listSources.mockReset()
  })

  it('locks scan trigger while cleanup request is in flight and unlocks after completion', async () => {
    const task = makeTask()
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValue([task])
    apiMocks.listDedupGroups.mockResolvedValue(makePage({task}))
    const deferred = createDeferred<DedupCleanResponse>()
    apiMocks.cleanDedupItems.mockReturnValueOnce(deferred.promise)

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()

    await findButton(wrapper, '智能选中本页非推荐项').trigger('click')
    await flushPromises()
    await findButton(wrapper, '安全清理选中项（3）').trigger('click')
    expect(findButton(wrapper, '开始精确查重').attributes('disabled')).toBeUndefined()

    await findButton(wrapper, '确认安全清理').trigger('click')
    await nextTick()
    expect(findButton(wrapper, '开始精确查重').attributes('disabled')).toBeDefined()

    deferred.resolve(makeCleanResponse())
    await flushPromises()
    await flushPromises()
    expect(findButton(wrapper, '开始精确查重').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('shows clean undo banner with batchId, navigation shortcuts and rollback refresh', async () => {
    const task = makeTask()
    const batchId = 'ABCDEF12-3456-7890-ABCD-EF1234567890'
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValue([task])
    apiMocks.listDedupGroups.mockResolvedValue(makePage({task}))
    apiMocks.cleanDedupItems.mockResolvedValue(makeCleanResponse({batchId}))
    const undoDeferred = createDeferred<SnapshotRollbackResponse>()
    apiMocks.rollbackSnapshotBatch.mockReturnValueOnce(undoDeferred.promise)

    const wrapper = mount(DedupCenterView, mountOptions)
    await flushPromises()
    await findButton(wrapper, '智能选中本页非推荐项').trigger('click')
    await flushPromises()
    await findButton(wrapper, '安全清理选中项（3）').trigger('click')
    await findButton(wrapper, '确认安全清理').trigger('click')
    await flushPromises()
    await flushPromises()

    const banner = wrapper.find('.undo-banner')
    expect(banner.exists()).toBe(true)
    expect(banner.text()).toContain('已安全清理 3 个冗余副本（涉及 2 组），预计可释放 12 KB')
    expect(banner.text()).toContain('批次 ABCDEF12')
    expect(banner.find('.el-tag-stub').attributes('title')).toBe(batchId)
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(2)

    await findButton(wrapper, '前往回收站').trigger('click')
    expect(apiMocks.push).toHaveBeenCalledWith({path: '/recycle', query: {tab: 'recycle'}})
    await findButton(wrapper, '查看操作快照').trigger('click')
    expect(apiMocks.push).toHaveBeenCalledWith({path: '/recycle', query: {tab: 'snapshots'}})

    await findButton(wrapper, '立即撤销').trigger('click')
    expect(apiMocks.rollbackSnapshotBatch).toHaveBeenCalledWith(batchId)
    expect(findButton(wrapper, '开始精确查重').attributes('disabled')).toBeDefined()
    expect(findButton(wrapper, '开始精确查重').attributes('data-loading')).toBe('false')

    undoDeferred.resolve(makeRollbackResponse({batchId}))
    await flushPromises()
    await flushPromises()
    expect(apiMocks.messageSuccess).toHaveBeenCalledWith('已回滚查重清理操作（3 项）')
    expect(wrapper.find('.undo-banner').exists()).toBe(false)
    expect(apiMocks.listDedupGroups).toHaveBeenCalledTimes(3)
    expect(findButton(wrapper, '开始精确查重').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('disables history task selector while undo is in flight and keeps scan button non-spinning', async () => {
    const task11 = makeTask({id: 11, status: 'COMPLETED'})
    const task9 = makeTask({id: 9, status: 'FAILED', errorMessage: '历史失败'})
    apiMocks.listSources.mockResolvedValue([makeSource()])
    apiMocks.listDedupTasks.mockResolvedValue([task11, task9])
    apiMocks.listDedupGroups.mockResolvedValue(makePage({task: task11}))
    apiMocks.cleanDedupItems.mockResolvedValue(makeCleanResponse())
    const undoDeferred = createDeferred<SnapshotRollbackResponse>()
    apiMocks.rollbackSnapshotBatch.mockReturnValueOnce(undoDeferred.promise)

    const wrapper = mount(DedupCenterView, interactiveMountOptions)
    await flushPromises()

    await wrapper.find('button[aria-label="清理冗余簇 #102 的非推荐副本"]').trigger('click')
    await findButton(wrapper, '确认安全清理').trigger('click')
    await flushPromises()
    await flushPromises()

    await findButton(wrapper, '立即撤销').trigger('click')
    await nextTick()

    expect(wrapper.find('select[aria-label="切换历史查重任务"]').attributes('disabled')).toBeDefined()
    expect(findButton(wrapper, '开始精确查重').attributes('disabled')).toBeDefined()
    expect(findButton(wrapper, '开始精确查重').attributes('data-loading')).toBe('false')

    undoDeferred.resolve(makeRollbackResponse())
    await flushPromises()
    await flushPromises()
    expect(wrapper.find('select[aria-label="切换历史查重任务"]').attributes('disabled')).toBeUndefined()
    expect(findButton(wrapper, '开始精确查重').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })
})
