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

function applyOption(option: DashboardChartOption) {
  if (!chart) {
    return
  }
  const nextOption = reducedMotion ? {...option, animation: false} : option
  chart.setOption(nextOption, {notMerge: true})
}

function handleResize() {
  chart?.resize()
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
    resizeObserver = new ResizeObserver(handleResize)
    resizeObserver.observe(containerRef.value)
  } else if (typeof window !== 'undefined') {
    window.addEventListener('resize', handleResize)
  }
})

watch(
  () => props.option,
  (nextOption) => {
    applyOption(nextOption)
  },
  {deep: true}
)

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  resizeObserver = null
  if (typeof window !== 'undefined') {
    window.removeEventListener('resize', handleResize)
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
