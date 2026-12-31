// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from 'vitest'
import {flushPromises, mount} from '@vue/test-utils'
import {defineComponent, h, provide, inject, type InjectionKey, type Ref, ref, type Directive} from 'vue'
import type {RecycleItemResponse, RecycleListResponse} from '@/api/recycle'
import type {
  SnapshotBatchDetailResponse,
  SnapshotBatchPageResponse
} from '@/api/snapshots'
import type {VfsDirectoryItem} from '@/api/vfs'

const apiMocks = vi.hoisted(() => ({
  listRecycleItems: vi.fn(),
  restoreRecycleNodes: vi.fn(),
  purgeRecycleNodes: vi.fn(),
  emptyRecycleBin: vi.fn(),
  listSnapshotBatches: vi.fn(),
  getSnapshotBatchDetail: vi.fn(),
  rollbackSnapshotBatch: vi.fn(),
  listVfsDirectories: vi.fn(),
  messageSuccess: vi.fn(),
  messageWarning: vi.fn(),
  messageError: vi.fn()
}))

vi.mock('@/api/recycle', async () => {
  const actual = await vi.importActual<typeof import('@/api/recycle')>('@/api/recycle')
  return {
    ...actual,
    listRecycleItems: apiMocks.listRecycleItems,
    restoreRecycleNodes: apiMocks.restoreRecycleNodes,
    purgeRecycleNodes: apiMocks.purgeRecycleNodes,
    emptyRecycleBin: apiMocks.emptyRecycleBin
  }
})

vi.mock('@/api/snapshots', () => ({
  listSnapshotBatches: apiMocks.listSnapshotBatches,
  getSnapshotBatchDetail: apiMocks.getSnapshotBatchDetail,
  rollbackSnapshotBatch: apiMocks.rollbackSnapshotBatch
}))

vi.mock('@/api/vfs', () => ({
  listVfsDirectories: apiMocks.listVfsDirectories
}))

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

import RecycleBinPanel from '../RecycleBinPanel.vue'
import SnapshotDetailDrawer from '../SnapshotDetailDrawer.vue'
import SnapshotHistoryPanel from '../SnapshotHistoryPanel.vue'
import RecycleRestoreTargetDialog from '../RecycleRestoreTargetDialog.vue'

interface Deferred<T> {
  promise: Promise<T>
  resolve: (value: T) => void
  reject: (reason?: unknown) => void
}

function createDeferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return {promise, resolve, reject}
}

const TABLE_ROWS_KEY: InjectionKey<Ref<Record<string, unknown>[]>> = Symbol('table-rows')

const vLoadingStub: Directive<HTMLElement, boolean> = {
  mounted(el, binding) {
    el.dataset.loading = binding.value ? 'true' : 'false'
  },
  updated(el, binding) {
    el.dataset.loading = binding.value ? 'true' : 'false'
  }
}

const ElButtonStub = defineComponent({
  name: 'ElButton',
  props: {
    disabled: Boolean,
    loading: Boolean,
    type: String,
    nativeType: String,
    ariaLabel: String
  },
  emits: ['click'],
  setup(props, {slots, emit}) {
    return () =>
      h(
        'button',
        {
          type: props.nativeType ?? 'button',
          disabled: props.disabled || props.loading,
          'data-loading': props.loading ? 'true' : 'false',
          'aria-label': props.ariaLabel,
          onClick: (event: MouseEvent) => {
            if (!props.disabled && !props.loading) {
              emit('click', event)
            }
          }
        },
        slots.default?.()
      )
  }
})

const ElSelectStub = defineComponent({
  name: 'ElSelect',
  props: {
    modelValue: [String, Number],
    ariaLabel: String
  },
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
  props: {
    label: String,
    value: [String, Number]
  },
  setup(props) {
    return () => h('option', {value: props.value}, props.label)
  }
})

const ElInputStub = defineComponent({
  name: 'ElInput',
  props: {
    modelValue: String,
    placeholder: String,
    ariaLabel: String
  },
  emits: ['update:modelValue', 'input', 'clear'],
  setup(props, {emit}) {
    return () =>
      h('input', {
        value: props.modelValue ?? '',
        placeholder: props.placeholder,
        'aria-label': props.ariaLabel,
        onInput: (event: Event) => {
          const val = (event.target as HTMLInputElement).value
          emit('update:modelValue', val)
          emit('input', val)
        }
      })
  }
})

const ElCheckboxStub = defineComponent({
  name: 'ElCheckbox',
  props: {
    modelValue: Boolean,
    disabled: Boolean
  },
  emits: ['update:modelValue'],
  setup(props, {slots, emit}) {
    return () =>
      h('label', {}, [
        h('input', {
          type: 'checkbox',
          checked: props.modelValue,
          disabled: props.disabled,
          onChange: (event: Event) => {
            emit('update:modelValue', (event.target as HTMLInputElement).checked)
          }
        }),
        slots.default?.()
      ])
  }
})

const ElAlertStub = defineComponent({
  name: 'ElAlert',
  props: {
    title: String,
    description: String,
    type: String
  },
  setup(props, {slots}) {
    return () =>
      h('div', {'data-alert-type': props.type, class: 'el-alert-stub'}, [
        props.title ? h('strong', props.title) : null,
        props.description ? h('p', props.description) : null,
        slots.default?.()
      ])
  }
})

const ElDialogStub = defineComponent({
  name: 'ElDialog',
  props: {
    modelValue: Boolean,
    title: String
  },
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

const ElDrawerStub = defineComponent({
  name: 'ElDrawer',
  props: {
    modelValue: Boolean
  },
  emits: ['update:modelValue'],
  setup(props, {slots}) {
    return () =>
      props.modelValue
        ? h('div', {class: 'el-drawer-stub', role: 'dialog'}, [
            slots.header?.(),
            slots.default?.(),
            slots.footer?.()
          ])
        : null
  }
})

const ElTableStub = defineComponent({
  name: 'ElTable',
  props: {
    data: {
      type: Array,
      default: () => []
    }
  },
  setup(props, {slots, expose}) {
    const rowsRef = ref<Record<string, unknown>[]>(props.data as Record<string, unknown>[])
    provide(TABLE_ROWS_KEY, rowsRef)
    expose({clearSelection: vi.fn()})
    return () => {
      rowsRef.value = props.data as Record<string, unknown>[]
      return h('div', {class: 'el-table-stub'}, slots.default?.())
    }
  }
})

const ElTableColumnStub = defineComponent({
  name: 'ElTableColumn',
  props: {
    label: String,
    type: String
  },
  setup(props, {slots}) {
    const rowsRef = inject(TABLE_ROWS_KEY)
    return () => {
      if (props.type === 'selection' || !slots.default) {
        return null
      }
      const rows = rowsRef?.value ?? []
      return h(
        'div',
        {class: 'el-table-column-stub', 'data-label': props.label},
        rows.map((row) => h('div', {class: 'el-table-cell-stub'}, slots.default?.({row})))
      )
    }
  }
})

const ElTagStub = defineComponent({
  name: 'ElTag',
  setup(_, {slots}) {
    return () => h('span', {class: 'el-tag-stub'}, slots.default?.())
  }
})

const ElTooltipStub = defineComponent({
  name: 'ElTooltip',
  props: {
    content: String
  },
  setup(props, {slots}) {
    return () => h('span', {'data-tooltip': props.content}, slots.default?.())
  }
})

const ElEmptyStub = defineComponent({
  name: 'ElEmpty',
  props: {
    description: String
  },
  setup(props, {slots}) {
    return () => h('div', {class: 'el-empty-stub'}, [h('p', props.description), slots.default?.()])
  }
})

const ElPaginationStub = defineComponent({
  name: 'ElPagination',
  setup() {
    return () => h('div', {class: 'el-pagination-stub'})
  }
})

const ElIconStub = defineComponent({
  name: 'ElIcon',
  setup(_, {slots}) {
    return () => h('span', {class: 'el-icon-stub'}, slots.default?.())
  }
})

const ElTreeStub = defineComponent({
  name: 'ElTree',
  props: {
    data: {
      type: Array,
      default: () => []
    }
  },
  emits: ['node-click'],
  setup(props, {slots, expose}) {
    expose({filter: vi.fn()})
    return () => {
      const renderNodes = (nodes: Record<string, unknown>[]): ReturnType<typeof h>[] =>
        nodes.flatMap((node) => [
          h(
            'div',
            {class: 'el-tree-node-stub'},
            slots.default?.({node, data: node}) ?? [String(node.name ?? '')]
          ),
          ...(Array.isArray(node.children) ? renderNodes(node.children as Record<string, unknown>[]) : [])
        ])
      return h('div', {class: 'el-tree-stub'}, renderNodes(props.data as Record<string, unknown>[]))
    }
  }
})

const baseMountOptions = {
  global: {
    directives: {
      loading: vLoadingStub
    },
    stubs: {
      ElButton: ElButtonStub,
      ElSelect: ElSelectStub,
      ElOption: ElOptionStub,
      ElInput: ElInputStub,
      ElCheckbox: ElCheckboxStub,
      ElAlert: ElAlertStub,
      ElDialog: ElDialogStub,
      ElDrawer: ElDrawerStub,
      ElTable: ElTableStub,
      ElTableColumn: ElTableColumnStub,
      ElTag: ElTagStub,
      ElTooltip: ElTooltipStub,
      ElEmpty: ElEmptyStub,
      ElPagination: ElPaginationStub,
      ElIcon: ElIconStub,
      ElTree: ElTreeStub
    }
  }
}

function sampleRecycleItem(overrides: Partial<RecycleItemResponse> = {}): RecycleItemResponse {
  return {
    id: 1,
    nodeType: 'FILE',
    name: 'report.pdf',
    logicalPath: '/docs/report.pdf',
    fileSize: 1024,
    mimeType: 'application/pdf',
    storageSourceId: 10,
    storageSourceName: 'Local-A',
    storageSourceType: 'LOCAL',
    storageHealthStatus: 'ONLINE',
    originalParentId: 42,
    originalParentAvailable: true,
    deletedAt: '2026-12-29T10:00:00Z',
    createdAt: '2026-12-29T09:00:00Z',
    updatedAt: '2026-12-29T10:00:00Z',
    childCount: 0,
    fileCount: 1,
    totalSize: 1024,
    ...overrides
  }
}

function sampleRecycleList(items: RecycleItemResponse[]): RecycleListResponse {
  return {
    totalCount: items.length,
    dirCount: items.filter((i) => i.nodeType === 'DIR').length,
    fileCount: items.filter((i) => i.nodeType === 'FILE').length,
    totalBytes: items.reduce((sum, i) => sum + i.totalSize, 0),
    filteredCount: items.length,
    items
  }
}

function sampleSnapshotDetail(
  overrides: Partial<SnapshotBatchDetailResponse> = {}
): SnapshotBatchDetailResponse {
  return {
    batchId: 'batch-1',
    opType: 'SOFT_DELETE',
    status: 'COMMITTED',
    targetCount: 1,
    summary: '移入回收站：/work/report.pdf',
    rollbackable: true,
    nonRollbackReason: null,
    createdAt: '2026-12-29T10:00:00Z',
    rolledBackAt: null,
    items: [
      {
        snapshotId: 100,
        targetNodeId: 7,
        beforeState: {
          nodeType: 'FILE',
          parentId: 42,
          name: 'report.pdf',
          logicalPath: '/work/report.pdf',
          status: 'ACTIVE',
          originalParentId: null,
          deletedAt: null
        },
        afterState: {
          nodeType: 'FILE',
          parentId: 0,
          name: 'report.pdf',
          logicalPath: '/work/report.pdf',
          status: 'RECYCLED',
          originalParentId: 42,
          deletedAt: '2026-12-29T10:00:00Z'
        },
        currentState: {
          exists: true,
          nodeType: 'FILE',
          parentId: 0,
          name: 'report.pdf',
          logicalPath: '/work/report.pdf',
          status: 'RECYCLED',
          originalParentId: 42,
          deletedAt: '2026-12-29T10:00:00Z'
        }
      }
    ],
    ...overrides
  }
}

function sampleSnapshotPage(): SnapshotBatchPageResponse {
  return {
    page: 1,
    pageSize: 20,
    total: 0,
    items: []
  }
}

function findButtonByText(wrapper: ReturnType<typeof mount>, text: string) {
  const found = wrapper.findAll('button').find((btn) => btn.text().trim() === text)
  expect(found, `未找到文本为「${text}」的按钮`).toBeDefined()
  return found!
}

describe('recycle and snapshot Vue components', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('RecycleBinPanel enforces global mutation mutual exclusion, refreshes on empty failure, deduplicates reset, and handles unknown health status', async () => {
    const itemA = sampleRecycleItem({id: 1, name: 'a.txt'})
    const itemB = sampleRecycleItem({
      id: 2,
      name: 'b.txt',
      storageHealthStatus: 'MAINTENANCE' as unknown as RecycleItemResponse['storageHealthStatus']
    })
    apiMocks.listRecycleItems.mockResolvedValue(sampleRecycleList([itemA, itemB]))

    const pendingRestore = createDeferred<{
      batchId: string
      restoredCount: number
      cascadedDescendantCount: number
      fallbackToRootCount: number
      items: []
    }>()
    apiMocks.restoreRecycleNodes.mockReturnValueOnce(pendingRestore.promise)

    const wrapper = mount(RecycleBinPanel, baseMountOptions)
    await flushPromises()

    // 确认筛选栏以 div[role="search"] 渲染，避免 <search> 与 Search 图标同名冲突
    expect(wrapper.find('div[role="search"].filter-bar').exists()).toBe(true)
    expect(wrapper.find('search').exists()).toBe(false)
    expect(wrapper.find('div[role="search"].filter-bar input').exists()).toBe(true)

    // M3: 未知健康状态安全兜底渲染
    expect(wrapper.text()).toContain('未知')

    // I4: 发起单行还原后，清空回收站及其他行操作全部互斥禁用
    const restoreA = wrapper.find('button[aria-label="还原 a.txt"]')
    await restoreA.trigger('click')
    await flushPromises()

    expect(findButtonByText(wrapper, '清空回收站').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="指定目录还原 a.txt"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="彻底销毁 a.txt"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="还原 b.txt"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="指定目录还原 b.txt"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="彻底销毁 b.txt"]').attributes('disabled')).toBeDefined()

    pendingRestore.resolve({
      batchId: 'b-rst',
      restoredCount: 1,
      cascadedDescendantCount: 0,
      fallbackToRootCount: 0,
      items: []
    })
    await flushPromises()
    expect(findButtonByText(wrapper, '清空回收站').attributes('disabled')).toBeUndefined()

    // I3: 清空回收站失败（如 503）后重新拉取列表并触发 mutated
    apiMocks.emptyRecycleBin.mockRejectedValueOnce(new Error('服务不可用（503）'))
    const callsBeforeEmpty = apiMocks.listRecycleItems.mock.calls.length
    await findButtonByText(wrapper, '清空回收站').trigger('click')
    await wrapper.find('.el-dialog-stub input[type="checkbox"]').setValue(true)
    await findButtonByText(wrapper, '确认清空回收站').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('服务不可用（503）')
    expect(apiMocks.listRecycleItems).toHaveBeenCalledTimes(callsBeforeEmpty + 1)
    expect(wrapper.emitted('mutated')?.length).toBeGreaterThanOrEqual(2)

    await wrapper.find('.el-dialog-stub button').trigger('click')

    // I6: 非默认筛选下点击「重置筛选」仅发起 1 次额外请求
    const typeSelect = wrapper.find('select[aria-label="按节点类型筛选"]')
    const callsBeforeFilter = apiMocks.listRecycleItems.mock.calls.length
    await typeSelect.setValue('FILE')
    await flushPromises()
    expect(apiMocks.listRecycleItems).toHaveBeenCalledTimes(callsBeforeFilter + 1)

    await findButtonByText(wrapper, '重置筛选').trigger('click')
    await flushPromises()
    expect(apiMocks.listRecycleItems).toHaveBeenCalledTimes(callsBeforeFilter + 2)
  })

  it('SnapshotDetailDrawer renders recycle root label, clears stale detail on reopen failure, blocks rollback on refresh error, and shows path-only drift info', async () => {
    apiMocks.getSnapshotBatchDetail.mockResolvedValueOnce(sampleSnapshotDetail())

    const wrapper = mount(SnapshotDetailDrawer, {
      ...baseMountOptions,
      props: {
        modelValue: true,
        batchId: 'batch-1',
        rollbackBusy: false
      }
    })
    await flushPromises()

    // I5: RECYCLED 且 parentId=0 显示「回收站根视图」并展示原父目录与移入时间
    expect(wrapper.text()).toContain('回收站根视图')
    expect(wrapper.text()).toContain('原父目录')
    expect(wrapper.text()).toContain('#42')
    expect(wrapper.text()).toContain('移入时间')

    // I5: 刷新实时状态失败时禁用回滚按钮且不触发 request-rollback
    apiMocks.getSnapshotBatchDetail.mockRejectedValueOnce(new Error('刷新失败'))
    await findButtonByText(wrapper, '刷新实时状态').trigger('click')
    await flushPromises()

    const rollbackBtn = findButtonByText(wrapper, '一键回滚此批次')
    expect(rollbackBtn.attributes('disabled')).toBeDefined()
    await rollbackBtn.trigger('click')
    expect(wrapper.emitted('request-rollback')).toBeUndefined()

    // I5: 关闭后重开同一批次且请求失败时清空过期详情
    await wrapper.setProps({modelValue: false})
    apiMocks.getSnapshotBatchDetail.mockRejectedValueOnce(new Error('重开加载失败'))
    await wrapper.setProps({modelValue: true})
    await flushPromises()

    expect(wrapper.text()).toContain('重开加载失败')
    expect(wrapper.findAll('button').some((btn) => btn.text().trim() === '一键回滚此批次')).toBe(false)

    // M3: 仅上级目录路径变化且仍可回滚时展示提示告警
    apiMocks.getSnapshotBatchDetail.mockResolvedValueOnce(
      sampleSnapshotDetail({
        opType: 'RENAME',
        items: [
          {
            snapshotId: 101,
            targetNodeId: 8,
            beforeState: {
              nodeType: 'FILE',
              parentId: 5,
              name: 'old.txt',
              logicalPath: '/parent/old.txt',
              status: 'ACTIVE',
              originalParentId: null,
              deletedAt: null
            },
            afterState: {
              nodeType: 'FILE',
              parentId: 5,
              name: 'new.txt',
              logicalPath: '/parent/new.txt',
              status: 'ACTIVE',
              originalParentId: null,
              deletedAt: null
            },
            currentState: {
              exists: true,
              nodeType: 'FILE',
              parentId: 5,
              name: 'new.txt',
              logicalPath: '/parent-renamed/new.txt',
              status: 'ACTIVE',
              originalParentId: null,
              deletedAt: null
            }
          }
        ]
      })
    )
    await wrapper.setProps({batchId: 'batch-path-drift'})
    await flushPromises()
    expect(wrapper.text()).toContain('所在上级路径已变化（不影响回滚）')
  })

  it('SnapshotHistoryPanel issues only one reload request when resetting non-default filters', async () => {
    apiMocks.listSnapshotBatches.mockResolvedValue(sampleSnapshotPage())

    const wrapper = mount(SnapshotHistoryPanel, baseMountOptions)
    await flushPromises()
    expect(wrapper.find('div[role="search"].filter-bar').exists()).toBe(true)
    expect(wrapper.find('search').exists()).toBe(false)
    expect(wrapper.find('div[role="search"].filter-bar input').exists()).toBe(true)
    expect(apiMocks.listSnapshotBatches).toHaveBeenCalledTimes(1)

    const opSelect = wrapper.find('select[aria-label="按操作类型筛选"]')
    await opSelect.setValue('MOVE')
    await flushPromises()
    expect(apiMocks.listSnapshotBatches).toHaveBeenCalledTimes(2)

    await findButtonByText(wrapper, '重置筛选').trigger('click')
    await flushPromises()
    expect(apiMocks.listSnapshotBatches).toHaveBeenCalledTimes(3)
  })

  it('RecycleRestoreTargetDialog resets loading on close and discards stale directory tree responses', async () => {
    const staleReq = createDeferred<VfsDirectoryItem[]>()
    const freshReq = createDeferred<VfsDirectoryItem[]>()
    apiMocks.listVfsDirectories
      .mockReturnValueOnce(staleReq.promise)
      .mockReturnValueOnce(freshReq.promise)

    const wrapper = mount(RecycleRestoreTargetDialog, {
      ...baseMountOptions,
      props: {
        modelValue: false,
        items: [sampleRecycleItem()]
      }
    })

    await wrapper.setProps({modelValue: true})
    await flushPromises()
    expect(wrapper.find('.el-tree-stub').exists() || wrapper.find('[data-loading="true"]').exists()).toBe(true)

    // 中途关闭后重置 loading，重开后先放行过期请求再放行最新请求
    await wrapper.setProps({modelValue: false})
    await wrapper.setProps({modelValue: true})
    await flushPromises()

    staleReq.resolve([{id: 91, parentId: 0, name: 'stale-dir', logicalPath: '/stale-dir'}])
    await flushPromises()
    expect(wrapper.text()).not.toContain('stale-dir')

    freshReq.resolve([{id: 92, parentId: 0, name: 'fresh-dir', logicalPath: '/fresh-dir'}])
    await flushPromises()
    expect(wrapper.text()).toContain('fresh-dir')
    expect(wrapper.find('[data-loading="true"]').exists()).toBe(false)
  })
})
