// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from 'vitest'
import {mount} from '@vue/test-utils'
import {defineComponent, h} from 'vue'
import type {
  DashboardCategoryStat,
  DashboardExtensionStat,
  DashboardTypeDistributionResponse
} from '@/api/dashboard'

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  init: vi.fn()
}))

vi.mock('vue-router', () => ({useRouter: () => ({push: mocks.push})}))
vi.mock('@/utils/echarts', () => ({echarts: {init: mocks.init}}))

import TypeDistributionCard from '../TypeDistributionCard.vue'
import EChartCanvas from '../EChartCanvas.vue'

const chartInstance = {setOption: vi.fn(), resize: vi.fn(), dispose: vi.fn()}

const ElCardStub = defineComponent({
  name: 'ElCard',
  setup(_, {slots}) {
    return () => h('section', {class: 'el-card-stub'}, [slots.header?.(), slots.default?.()])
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
      ElButton: ElButtonStub,
      ElEmpty: ElEmptyStub,
      ElSelect: ElSelectStub,
      ElOption: ElOptionStub
    }
  }
}

const categories: DashboardCategoryStat[] = [
  {category: 'DOCUMENT', label: '文档', fileCount: 2, totalBytes: 600, countPercent: 40, sizePercent: 60},
  {category: 'IMAGE', label: '图片', fileCount: 1, totalBytes: 200, countPercent: 20, sizePercent: 20},
  {category: 'VIDEO', label: '视频', fileCount: 1, totalBytes: 100, countPercent: 20, sizePercent: 10},
  {category: 'AUDIO', label: '音频', fileCount: 1, totalBytes: 100, countPercent: 20, sizePercent: 10},
  {category: 'ARCHIVE', label: '压缩包', fileCount: 0, totalBytes: 0, countPercent: 0, sizePercent: 0},
  {category: 'CODE', label: '代码', fileCount: 0, totalBytes: 0, countPercent: 0, sizePercent: 0},
  {category: 'OTHER', label: '其他', fileCount: 0, totalBytes: 0, countPercent: 0, sizePercent: 0}
]

const extensions: DashboardExtensionStat[] = [
  {extension: 'pdf', fileCount: 2, totalBytes: 600, countPercent: 40, sizePercent: 60},
  {extension: 'png', fileCount: 1, totalBytes: 200, countPercent: 20, sizePercent: 20},
  {extension: '', fileCount: 1, totalBytes: 100, countPercent: 20, sizePercent: 10}
]

function makeDistribution(
  overrides: Partial<DashboardTypeDistributionResponse> = {}
): DashboardTypeDistributionResponse {
  return {
    storageSourceId: null,
    storageSourceName: null,
    totalFiles: 5,
    totalBytes: 1000,
    categories,
    topExtensions: extensions,
    ...overrides
  }
}

const sourceOptions = [
  {id: 1, name: '本地主盘'},
  {id: 2, name: '对象桶'}
]

describe('TypeDistributionCard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.init.mockReturnValue(chartInstance)
  })

  it('renders search toolbar, all 7 categories and top extensions with metric toggle', async () => {
    const wrapper = mount(TypeDistributionCard, {
      props: {distribution: makeDistribution(), sourceOptions, selectedSourceId: null},
      ...mountOptions
    })
    const text = wrapper.text()

    expect(wrapper.find('div[role="search"]').exists()).toBe(true)
    expect(wrapper.find('search').exists()).toBe(false)
    expect(wrapper.find('select').attributes('aria-label')).toBe('筛选存储源')
    expect(wrapper.findAll('option').map((option) => option.text())).toEqual(['全平台', '本地主盘', '对象桶'])
    expect(wrapper.find('select').element.value).toBe('ALL')
    expect(wrapper.findAll('.category-row')).toHaveLength(7)
    for (const label of ['文档', '图片', '视频', '音频', '压缩包', '代码', '其他']) {
      expect(text).toContain(label)
    }
    expect(text).toContain('600 B · 60%')
    expect(wrapper.findAll('.extension-chip').map((chip) => chip.text())).toEqual([
      '.pdf60%',
      '.png20%',
      '无扩展名10%'
    ])
    expect(wrapper.findAll('progress')[0].attributes('value')).toBe('60')
    const initialChart = wrapper.findComponent(EChartCanvas)
    expect(initialChart.props('ariaLabel')).toBe('文件类型分布环形图（按占用空间）')
    expect(
      (initialChart.props('option') as {series: Array<{data: Array<{value: number}>}>}).series[0].data.map(
        (item) => item.value
      )
    ).toEqual([600, 200, 100, 100])

    const countButton = wrapper.findAll('button').find((button) => button.text() === '按文件数量')
    expect(countButton?.attributes('aria-pressed')).toBe('false')
    await countButton!.trigger('click')

    expect(countButton!.attributes('aria-pressed')).toBe('true')
    expect(wrapper.findComponent(EChartCanvas).props('ariaLabel')).toBe('文件类型分布环形图（按文件数量）')
    expect(
      (wrapper.findComponent(EChartCanvas).props('option') as {series: Array<{data: Array<{value: number}>}>})
        .series[0].data.map((item) => item.value)
    ).toEqual([2, 1, 1, 1])
    expect(wrapper.findAll('progress')[0].attributes('value')).toBe('40')
    expect(wrapper.text()).toContain('2 个文件 · 40%')
    expect(wrapper.findAll('.extension-chip')[0].text()).toBe('.pdf40%')

    await wrapper.find('select').setValue('2')
    expect(wrapper.emitted('update:selectedSourceId')?.[0]).toEqual([2])
    await wrapper.find('select').setValue('ALL')
    expect(wrapper.emitted('update:selectedSourceId')?.[1]).toEqual([null])
    await wrapper.find('select').setValue('invalid')
    expect(wrapper.emitted('update:selectedSourceId')?.[2]).toEqual([null])
  })

  it('emits source changes and shows scope badge for controlled selected source', async () => {
    const wrapper = mount(TypeDistributionCard, {
      props: {
        distribution: makeDistribution({storageSourceId: 2, storageSourceName: '对象桶'}),
        sourceOptions,
        selectedSourceId: 2
      },
      ...mountOptions
    })

    expect(wrapper.text()).toContain('对象桶')
    expect(wrapper.find('select').element.value).toBe('2')

    await wrapper.find('select').setValue('ALL')
    expect(wrapper.emitted('update:selectedSourceId')?.[0]).toEqual([null])
  })

  it('shows empty file guidance and navigates to VFS', async () => {
    const wrapper = mount(TypeDistributionCard, {
      props: {
        distribution: makeDistribution({
          storageSourceId: 1,
          storageSourceName: '本地主盘',
          totalFiles: 0,
          totalBytes: 0,
          categories: [],
          topExtensions: []
        }),
        sourceOptions,
        selectedSourceId: 1
      },
      ...mountOptions
    })

    expect(wrapper.text()).toContain('当前范围内暂无活跃文件，上传文件后即可查看文件类型分布。')
    expect(wrapper.findComponent(EChartCanvas).exists()).toBe(false)
    const goVfsButton = wrapper.findAll('button').find((button) => button.text() === '前往 VFS 上传文件')
    expect(goVfsButton).toBeDefined()
    await goVfsButton!.trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/vfs')
  })

  it('distinguishes loading, error and unloaded states without misleading VFS CTA', async () => {
    const loadingWrapper = mount(TypeDistributionCard, {
      props: {distribution: null, loading: true},
      ...mountOptions
    })
    expect(loadingWrapper.find('[role="status"]').text()).toContain('正在加载文件类型分布数据')
    expect(loadingWrapper.text()).not.toContain('前往 VFS 上传文件')

    const errorWrapper = mount(TypeDistributionCard, {
      props: {distribution: null, error: '网络异常'},
      ...mountOptions
    })
    expect(errorWrapper.find('[role="alert"]').text()).toContain('文件类型分布加载失败：网络异常')
    const retryButton = errorWrapper.findAll('button').find((button) => button.text() === '重试加载')
    expect(retryButton).toBeDefined()
    await retryButton!.trigger('click')
    expect(errorWrapper.emitted('retry')).toHaveLength(1)

    const unloadedWrapper = mount(TypeDistributionCard, {
      props: {distribution: null},
      ...mountOptions
    })
    expect(unloadedWrapper.text()).toContain('暂无文件类型分布数据')
    expect(unloadedWrapper.text()).not.toContain('前往 VFS 上传文件')
    expect(unloadedWrapper.findComponent(EChartCanvas).exists()).toBe(false)
  })

  it('shows dimension placeholder for zero-byte files and renders chart after switching metric', async () => {
    const wrapper = mount(TypeDistributionCard, {
      props: {
        distribution: makeDistribution({
          totalFiles: 2,
          totalBytes: 0,
          categories: [
            {category: 'DOCUMENT', label: '文档', fileCount: 2, totalBytes: 0, countPercent: 100, sizePercent: 0}
          ],
          topExtensions: [{extension: 'txt', fileCount: 2, totalBytes: 0, countPercent: 100, sizePercent: 0}]
        })
      },
      ...mountOptions
    })

    expect(wrapper.text()).toContain('当前统计维度暂无可视化数据')
    expect(wrapper.findComponent(EChartCanvas).exists()).toBe(false)

    const countButton = wrapper.findAll('button').find((button) => button.text() === '按文件数量')
    await countButton!.trigger('click')

    expect(wrapper.findComponent(EChartCanvas).exists()).toBe(true)
    expect(wrapper.findComponent(EChartCanvas).props('ariaLabel')).toBe('文件类型分布环形图（按文件数量）')
  })

  it('distinguishes empty extension from literal .none extension and hides refreshing badge on error', () => {
    const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => {})
    try {
      const wrapper = mount(TypeDistributionCard, {
        props: {
          distribution: makeDistribution({
            topExtensions: [
              {extension: '', fileCount: 1, totalBytes: 200, countPercent: 50, sizePercent: 50},
              {extension: 'none', fileCount: 1, totalBytes: 200, countPercent: 50, sizePercent: 50}
            ]
          }),
          sourceOptions,
          selectedSourceId: 1,
          loading: true,
          error: '请求超时'
        },
        ...mountOptions
      })

      expect(wrapper.find('.header-meta').exists()).toBe(true)
      expect(wrapper.find('.header-meta').text()).toContain('本地主盘')
      expect(wrapper.find('.header-meta').text()).not.toContain('刷新中…')

      const okWrapper = mount(TypeDistributionCard, {
        props: {
          distribution: makeDistribution({
            topExtensions: [
              {extension: '', fileCount: 1, totalBytes: 200, countPercent: 50, sizePercent: 50},
              {extension: 'none', fileCount: 1, totalBytes: 200, countPercent: 50, sizePercent: 50}
            ]
          }),
          sourceOptions,
          selectedSourceId: 1,
          loading: true
        },
        ...mountOptions
      })

      expect(okWrapper.find('.header-meta').text()).toContain('刷新中…')
      expect(okWrapper.findAll('.extension-chip').map((chip) => chip.text())).toEqual([
        '无扩展名50%',
        '.none50%'
      ])
      expect(warnSpy.mock.calls.some((args) => String(args[0]).includes('Duplicate keys'))).toBe(false)
    } finally {
      warnSpy.mockRestore()
    }
  })
})
