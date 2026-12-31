// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from 'vitest'
import {flushPromises, mount} from '@vue/test-utils'
import {defineComponent, h, reactive} from 'vue'
import type {StorageSourceResponse} from '@/api/sources'
import type {VfsChildrenResponse} from '@/api/vfs'

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  routeQuery: {} as Record<string, string>,
  listSources: vi.fn(),
  listVfsChildren: vi.fn(),
  softDeleteNodes: vi.fn(),
  rollbackSnapshotBatch: vi.fn()
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({query: mocks.routeQuery}),
  useRouter: () => ({push: mocks.push})
}))

vi.mock('element-plus', () => ({
  ElMessage: {
    success: vi.fn(),
    warning: vi.fn(),
    error: vi.fn(),
    info: vi.fn()
  },
  ElMessageBox: {
    confirm: vi.fn()
  }
}))

vi.mock('@/api/sources', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/sources')>()
  return {
    ...actual,
    listSources: mocks.listSources,
    getSource: vi.fn(),
    probeSource: vi.fn(),
    updateSourceStatus: vi.fn(),
    deleteSource: vi.fn()
  }
})

vi.mock('@/api/vfs', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/vfs')>()
  return {
    ...actual,
    listVfsChildren: mocks.listVfsChildren,
    createVfsDirectory: vi.fn(),
    renameVfsNode: vi.fn()
  }
})

vi.mock('@/api/recycle', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/recycle')>()
  return {
    ...actual,
    softDeleteNodes: mocks.softDeleteNodes
  }
})

vi.mock('@/api/snapshots', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/snapshots')>()
  return {
    ...actual,
    rollbackSnapshotBatch: mocks.rollbackSnapshotBatch
  }
})

import StorageSourcesView from '../StorageSourcesView.vue'
import VfsWorkspaceView from '../VfsWorkspaceView.vue'

const vLoadingStub = {
  mounted(el: HTMLElement, binding: {value: boolean}) {
    el.dataset.loading = String(Boolean(binding.value))
  },
  updated(el: HTMLElement, binding: {value: boolean}) {
    el.dataset.loading = String(Boolean(binding.value))
  }
}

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

const ElInputStub = defineComponent({
  name: 'ElInput',
  props: {
    modelValue: String,
    placeholder: String,
    clearable: Boolean,
    prefixIcon: [Object, Function]
  },
  emits: ['update:modelValue', 'input', 'clear'],
  setup(props, {emit, attrs}) {
    return () =>
      h('input', {
        class: 'el-input-stub',
        value: props.modelValue ?? '',
        placeholder: props.placeholder,
        'aria-label': attrs['aria-label'] as string | undefined,
        onInput: (event: Event) => {
          const val = (event.target as HTMLInputElement).value
          emit('update:modelValue', val)
          emit('input', val)
        }
      })
  }
})

const ElSelectStub = defineComponent({
  name: 'ElSelect',
  props: {
    modelValue: [String, Number]
  },
  emits: ['update:modelValue'],
  setup(props, {slots, emit, attrs}) {
    return () =>
      h(
        'select',
        {
          class: 'el-select-stub',
          value: props.modelValue ?? '',
          'aria-label': attrs['aria-label'] as string | undefined,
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
    value: [String, Number],
    label: String
  },
  setup(props) {
    return () => h('option', {value: props.value}, props.label)
  }
})

const ElButtonStub = defineComponent({
  name: 'ElButton',
  props: {
    type: String,
    nativeType: String,
    loading: Boolean,
    disabled: Boolean,
    link: Boolean,
    plain: Boolean,
    size: String,
    icon: [Object, Function]
  },
  emits: ['click'],
  setup(props, {slots, emit, attrs}) {
    return () =>
      h(
        'button',
        {
          type: 'button',
          disabled: props.disabled,
          'aria-label': attrs['aria-label'] as string | undefined,
          onClick: () => emit('click')
        },
        slots.default?.()
      )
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
  props: {title: String},
  setup(props, {slots}) {
    return () => h('div', {class: 'el-alert-stub'}, [props.title, slots.default?.()])
  }
})

const ElEmptyStub = defineComponent({
  name: 'ElEmpty',
  props: {description: String},
  setup(props, {slots}) {
    return () => h('div', {class: 'el-empty-stub'}, [h('p', props.description), slots.default?.()])
  }
})

const ElProgressStub = defineComponent({
  name: 'ElProgress',
  setup() {
    return () => h('div', {class: 'el-progress-stub'})
  }
})

const ElSwitchStub = defineComponent({
  name: 'ElSwitch',
  setup() {
    return () => h('input', {type: 'checkbox', class: 'el-switch-stub'})
  }
})

const ElTableStub = defineComponent({
  name: 'ElTable',
  props: {data: Array},
  setup(_, {slots}) {
    return () => h('div', {class: 'el-table-stub'}, slots.default?.())
  }
})

const ElTableColumnStub = defineComponent({
  name: 'ElTableColumn',
  setup() {
    return () => null
  }
})

const ElIconStub = defineComponent({
  name: 'ElIcon',
  setup(_, {slots}) {
    return () => h('span', {class: 'el-icon-stub'}, slots.default?.())
  }
})

const ElDialogStub = defineComponent({
  name: 'ElDialog',
  props: {modelValue: Boolean},
  setup(props, {slots}) {
    return () => (props.modelValue ? h('div', {class: 'el-dialog-stub'}, slots.default?.()) : null)
  }
})

const ElFormStub = defineComponent({
  name: 'ElForm',
  setup(_, {slots}) {
    return () => h('form', slots.default?.())
  }
})

const ElFormItemStub = defineComponent({
  name: 'ElFormItem',
  setup(_, {slots}) {
    return () => h('div', slots.default?.())
  }
})

const EmptyStub = defineComponent({
  setup() {
    return () => null
  }
})

function createMountOptions() {
  return {
    global: {
      directives: {
        loading: vLoadingStub
      },
      // 不对 search 或 Search 做任何 stub，确保同名冲突可被真实暴露
      stubs: {
        ElCard: ElCardStub,
        ElInput: ElInputStub,
        ElSelect: ElSelectStub,
        ElOption: ElOptionStub,
        ElButton: ElButtonStub,
        ElTag: ElTagStub,
        ElAlert: ElAlertStub,
        ElEmpty: ElEmptyStub,
        ElProgress: ElProgressStub,
        ElSwitch: ElSwitchStub,
        ElTable: ElTableStub,
        ElTableColumn: ElTableColumnStub,
        ElIcon: ElIconStub,
        ElDialog: ElDialogStub,
        ElForm: ElFormStub,
        ElFormItem: ElFormItemStub,
        StorageSourceFormDrawer: EmptyStub,
        StorageScanDialog: EmptyStub,
        VfsMoveDialog: EmptyStub,
        VfsPreviewDialog: EmptyStub,
        VfsUploadDialog: EmptyStub
      }
    }
  }
}

function sampleSource(overrides: Partial<StorageSourceResponse> = {}): StorageSourceResponse {
  return {
    id: 1,
    name: 'Local-Alpha',
    sourceType: 'LOCAL',
    basePath: '/data/alpha',
    totalBytes: 1000,
    usedBytes: 400,
    quotaBytes: 1000,
    priorityWeight: 80,
    healthStatus: 'ONLINE',
    lastLatencyMs: 5,
    lastProbedAt: '2026-12-30T10:00:00Z',
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-30T10:00:00Z',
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

function sampleVfsChildren(overrides: Partial<VfsChildrenResponse> = {}): VfsChildrenResponse {
  return {
    parentId: 0,
    currentPath: '/',
    breadcrumbs: [{id: 0, name: '根目录', logicalPath: '/'}],
    items: [
      {
        id: 11,
        parentId: 0,
        nodeType: 'FILE',
        name: 'demo.pdf',
        logicalPath: '/demo.pdf',
        fileSize: 2048,
        mimeType: 'application/pdf',
        storageSourceId: 1,
        storageSourceName: 'Local-Alpha',
        storageSourceType: 'LOCAL',
        storageHealthStatus: 'ONLINE',
        createdAt: '2026-12-20T08:00:00Z',
        updatedAt: '2026-12-20T08:00:00Z'
      }
    ],
    ...overrides
  }
}

async function collectVueFiles(rootDir: string): Promise<string[]> {
  const fsModuleId = 'node:fs'
  const pathModuleId = 'node:path'
  const fs = (await import(/* @vite-ignore */ fsModuleId)) as {
    readdirSync: (dir: string, options: {withFileTypes: true}) => Array<{
      name: string
      isDirectory: () => boolean
      isFile: () => boolean
    }>
  }
  const path = (await import(/* @vite-ignore */ pathModuleId)) as {
    join: (...segments: string[]) => string
  }

  const results: string[] = []
  for (const entry of fs.readdirSync(rootDir, {withFileTypes: true})) {
    const fullPath = path.join(rootDir, entry.name)
    if (entry.isDirectory()) {
      results.push(...(await collectVueFiles(fullPath)))
    } else if (entry.isFile() && entry.name.endsWith('.vue')) {
      results.push(fullPath)
    }
  }
  return results
}

describe('filter bar search landmark regression guard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.routeQuery = reactive({})
  })

  it('renders StorageSourcesView filter bar as div[role="search"] and filters sources by keyword', async () => {
    mocks.listSources.mockResolvedValue([
      sampleSource({id: 1, name: 'Local-Alpha', basePath: '/data/alpha'}),
      sampleSource({id: 2, name: 'S3-Beta', sourceType: 'S3', bucket: 'beta-bucket', basePath: '/'})
    ])

    const wrapper = mount(StorageSourcesView, createMountOptions())
    await flushPromises()

    const searchBar = wrapper.find('div[role="search"].filter-bar')
    expect(searchBar.exists()).toBe(true)
    expect(searchBar.attributes('aria-label')).toBe('筛选异构存储源')
    expect(wrapper.find('search').exists()).toBe(false)
    expect(wrapper.find('svg.filter-bar').exists()).toBe(false)

    const keywordInput = searchBar.find('input[aria-label="关键词搜索存储源"]')
    expect(keywordInput.exists()).toBe(true)
    expect(searchBar.findAll('select')).toHaveLength(2)
    expect(searchBar.text()).toContain('显示 2 / 2 个节点')

    await keywordInput.setValue('Beta')
    await flushPromises()
    expect(searchBar.text()).toContain('显示 1 / 2 个节点')

    wrapper.unmount()
  })

  it('renders VfsWorkspaceView filter bar as div[role="search"] and reloads on type filter change', async () => {
    mocks.listVfsChildren.mockResolvedValue(sampleVfsChildren())

    const wrapper = mount(VfsWorkspaceView, createMountOptions())
    await flushPromises()

    const searchBar = wrapper.find('div[role="search"].filter-bar')
    expect(searchBar.exists()).toBe(true)
    expect(searchBar.attributes('aria-label')).toBe('筛选当前目录文件')
    expect(wrapper.find('search').exists()).toBe(false)
    expect(wrapper.find('svg.filter-bar').exists()).toBe(false)

    expect(searchBar.find('input[aria-label="按名称筛选当前目录"]').exists()).toBe(true)
    expect(searchBar.find('select[aria-label="按节点类型筛选"]').exists()).toBe(true)
    expect(searchBar.find('select[aria-label="排序方式"]').exists()).toBe(true)
    expect(searchBar.find('.path-indicator').text()).toBe('/')
    expect(mocks.listVfsChildren).toHaveBeenCalledTimes(1)

    await searchBar.find('select[aria-label="按节点类型筛选"]').setValue('DIR')
    await flushPromises()
    expect(mocks.listVfsChildren).toHaveBeenCalledTimes(2)
    expect(mocks.listVfsChildren).toHaveBeenLastCalledWith(
      expect.objectContaining({nodeType: 'DIR'})
    )

    wrapper.unmount()
  })

  it('ensures no Vue template under front/src uses the native <search> tag', async () => {
    const fsModuleId = 'node:fs'
    const pathModuleId = 'node:path'
    const urlModuleId = 'node:url'
    const fs = (await import(/* @vite-ignore */ fsModuleId)) as {
      readFileSync: (filePath: string, encoding: 'utf-8') => string
    }
    const path = (await import(/* @vite-ignore */ pathModuleId)) as {
      dirname: (filePath: string) => string
      resolve: (...paths: string[]) => string
    }
    const {fileURLToPath} = (await import(/* @vite-ignore */ urlModuleId)) as {
      fileURLToPath: (url: string | URL) => string
    }

    const srcRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')
    const vueFiles = await collectVueFiles(srcRoot)
    expect(vueFiles.length).toBeGreaterThan(0)

    const offenders: string[] = []
    for (const filePath of vueFiles) {
      const source = fs.readFileSync(filePath, 'utf-8')
      const start = source.indexOf('<template>')
      const end = source.lastIndexOf('</template>')
      if (start < 0 || end <= start) continue
      const templateContent = source.slice(start, end)
      if (/<search(?:\s|>|\/)/i.test(templateContent)) {
        offenders.push(filePath)
      }
    }

    expect(offenders).toEqual([])
  })
})
