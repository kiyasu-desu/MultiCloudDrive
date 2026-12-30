<script setup lang="ts">
import {onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {echarts, type DashboardChartOption, type EChartsInstance} from '@/utils/echarts'

const REDUCED_MOTION_QUERY = '(prefers-reduced-motion: reduce)'

const props = withDefaults(
  defineProps<{
    option: DashboardChartOption
    ariaLabel?: string
    height?: string
  }>(),
  {
    ariaLabel: '数据图表',
    height: '320px'
  }
)

const containerRef = ref<HTMLDivElement | null>(null)
let chart: EChartsInstance | null = null
let resizeObserver: ResizeObserver | null = null
let motionQuery: MediaQueryList | null = null
let reducedMotion = false
let resizeRafId: number | null = null
let isUnmounted = false

function applyOption(option: DashboardChartOption) {
  if (!chart) {
    return
  }
  const nextOption = reducedMotion ? {...option, animation: false} : option
  chart.setOption(nextOption, {notMerge: true})
}

function scheduleResize() {
  if (isUnmounted || !chart) {
    return
  }
  if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
    if (resizeRafId !== null) {
      return
    }
    resizeRafId = window.requestAnimationFrame(() => {
      resizeRafId = null
      if (!isUnmounted) {
        chart?.resize()
      }
    })
    return
  }
  chart.resize()
}

function handleResizeObserver(entries: ResizeObserverEntry[]) {
  const rect = entries?.[0]?.contentRect
  if (rect && rect.width === 0 && rect.height === 0) {
    return
  }
  scheduleResize()
}

function handleMotionChange(event?: MediaQueryListEvent) {
  reducedMotion = event?.matches ?? motionQuery?.matches ?? false
  applyOption(props.option)
}

onMounted(() => {
  if (!containerRef.value) {
    return
  }
  chart = echarts.init(containerRef.value)

  if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
    motionQuery = window.matchMedia(REDUCED_MOTION_QUERY)
    reducedMotion = motionQuery.matches
    motionQuery.addEventListener?.('change', handleMotionChange)
  }
  applyOption(props.option)

  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(handleResizeObserver)
    resizeObserver.observe(containerRef.value)
  } else if (typeof window !== 'undefined') {
    window.addEventListener('resize', scheduleResize)
  }
})

// 调用方均通过 computed 返回新 Option 引用，使用浅监听避免遍历高频采样点数组
watch(
  () => props.option,
  (nextOption) => {
    applyOption(nextOption)
  }
)

onBeforeUnmount(() => {
  isUnmounted = true
  if (resizeRafId !== null && typeof window !== 'undefined' && typeof window.cancelAnimationFrame === 'function') {
    window.cancelAnimationFrame(resizeRafId)
    resizeRafId = null
  }
  resizeObserver?.disconnect()
  resizeObserver = null
  if (typeof window !== 'undefined') {
    window.removeEventListener('resize', scheduleResize)
  }
  motionQuery?.removeEventListener?.('change', handleMotionChange)
  motionQuery = null
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div
    ref="containerRef"
    class="echart-canvas"
    role="img"
    :aria-label="ariaLabel"
    :style="{width: '100%', height}"
  />
</template>
