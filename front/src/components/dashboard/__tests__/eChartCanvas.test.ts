// @vitest-environment happy-dom
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'
import {mount} from '@vue/test-utils'
import type {DashboardChartOption} from '@/utils/echarts'

const echartsMocks = vi.hoisted(() => ({
  init: vi.fn()
}))

vi.mock('@/utils/echarts', () => ({echarts: {init: echartsMocks.init}}))

import EChartCanvas from '../EChartCanvas.vue'

type ResizeCallback = () => void

let resizeCallback: ResizeCallback | null = null
let motionListener: ((event: MediaQueryListEvent) => void) | null = null
const observeMock = vi.fn()
const disconnectMock = vi.fn()
const removeMotionListenerMock = vi.fn()

class ResizeObserverMock {
  constructor(callback: ResizeObserverCallback) {
    resizeCallback = callback as unknown as ResizeCallback
  }
  observe = observeMock
  disconnect = disconnectMock
  unobserve = vi.fn()
}

const chartInstance = {
  setOption: vi.fn(),
  resize: vi.fn(),
  dispose: vi.fn()
}

const baseOption = {
  series: [{type: 'bar', data: [42.5, 0, 100]}]
} as DashboardChartOption

function setupMatchMedia(matches: boolean) {
  return {
    matches,
    addEventListener: (_event: string, handler: (event: MediaQueryListEvent) => void) => {
      motionListener = handler
    },
    removeEventListener: removeMotionListenerMock
  }
}

describe('EChartCanvas lifecycle', () => {
  const originalMatchMedia = window.matchMedia

  beforeEach(() => {
    vi.clearAllMocks()
    resizeCallback = null
    motionListener = null
    echartsMocks.init.mockReturnValue(chartInstance)
    vi.stubGlobal('ResizeObserver', ResizeObserverMock)
    window.matchMedia = vi.fn().mockReturnValue(setupMatchMedia(false)) as unknown as typeof window.matchMedia
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    window.matchMedia = originalMatchMedia
  })

  it('initializes the chart, applies the option and exposes accessible markup', () => {
    const wrapper = mount(EChartCanvas, {
      props: {option: baseOption, ariaLabel: '存储源容量水位图', height: '240px'}
    })
    const container = wrapper.find('.echart-canvas')

    expect(container.attributes('role')).toBe('img')
    expect(container.attributes('aria-label')).toBe('存储源容量水位图')
    expect(container.attributes('style')).toContain('height: 240px')
    expect(echartsMocks.init).toHaveBeenCalledTimes(1)
    expect(echartsMocks.init).toHaveBeenCalledWith(container.element)
    expect(chartInstance.setOption).toHaveBeenCalledWith(baseOption, {notMerge: true})
    expect(observeMock).toHaveBeenCalledWith(container.element)
    expect(typeof motionListener).toBe('function')
  })

  it('re-applies options with notMerge on prop updates without re-initializing', async () => {
    const wrapper = mount(EChartCanvas, {props: {option: baseOption}})
    const nextOption = {series: [{type: 'pie', data: [{name: '文档', value: 10}]}]} as DashboardChartOption

    await wrapper.setProps({option: nextOption})

    expect(echartsMocks.init).toHaveBeenCalledTimes(1)
    expect(chartInstance.setOption).toHaveBeenCalledTimes(2)
    expect(chartInstance.setOption).toHaveBeenLastCalledWith(nextOption, {notMerge: true})
    expect(wrapper.find('.echart-canvas').attributes('aria-label')).toBe('数据图表')
  })

  it('resizes on ResizeObserver callbacks and disposes cleanly on unmount', () => {
    const wrapper = mount(EChartCanvas, {props: {option: baseOption}})

    expect(resizeCallback).not.toBeNull()
    resizeCallback?.()
    expect(chartInstance.resize).toHaveBeenCalledTimes(1)

    wrapper.unmount()

    expect(disconnectMock).toHaveBeenCalledTimes(1)
    expect(removeMotionListenerMock).toHaveBeenCalledTimes(1)
    expect(chartInstance.dispose).toHaveBeenCalledTimes(1)

    resizeCallback?.()
    expect(chartInstance.resize).toHaveBeenCalledTimes(1)
  })

  it('disables animation under prefers-reduced-motion and reacts to preference changes', () => {
    window.matchMedia = vi.fn().mockReturnValue(setupMatchMedia(true)) as unknown as typeof window.matchMedia
    const wrapper = mount(EChartCanvas, {props: {option: baseOption}})

    expect(chartInstance.setOption).toHaveBeenLastCalledWith(
      {...baseOption, animation: false},
      {notMerge: true}
    )

    motionListener?.({matches: false} as MediaQueryListEvent)
    expect(chartInstance.setOption).toHaveBeenLastCalledWith(baseOption, {notMerge: true})
    expect(chartInstance.setOption).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('falls back to window resize events when ResizeObserver is unavailable', () => {
    vi.stubGlobal('ResizeObserver', undefined)
    const wrapper = mount(EChartCanvas, {props: {option: baseOption}})

    window.dispatchEvent(new Event('resize'))
    expect(chartInstance.resize).toHaveBeenCalledTimes(1)

    wrapper.unmount()
    window.dispatchEvent(new Event('resize'))
    expect(chartInstance.resize).toHaveBeenCalledTimes(1)
  })

  it('renders safely when matchMedia is unavailable', () => {
    window.matchMedia = undefined as unknown as typeof window.matchMedia
    const wrapper = mount(EChartCanvas, {props: {option: baseOption}})

    expect(chartInstance.setOption).toHaveBeenCalledWith(baseOption, {notMerge: true})
    expect(removeMotionListenerMock).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
