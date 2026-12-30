<script setup lang="ts">
import {computed, ref} from 'vue'
import {useRouter} from 'vue-router'
import type {DashboardTypeDistributionResponse} from '@/api/dashboard'
import EChartCanvas from './EChartCanvas.vue'
import {getFileCategoryMeta} from '@/utils/dashboard'
import {buildTypeDistributionOption, type TypeDistributionMetric} from '@/utils/dashboardCharts'
import {formatBytes} from '@/utils/storageSource'

const ALL_SOURCE_VALUE = 'ALL'
const METRIC_OPTIONS: Array<{value: TypeDistributionMetric; label: string}> = [
  {value: 'size', label: '按占用空间'},
  {value: 'count', label: '按文件数量'}
]

interface SourceOption {
  id: number
  name: string
}

const props = withDefaults(
  defineProps<{
    distribution: DashboardTypeDistributionResponse | null
    sourceOptions?: ReadonlyArray<SourceOption>
    selectedSourceId?: number | null
    loading?: boolean
    error?: string
  }>(),
  {sourceOptions: () => [], selectedSourceId: null, loading: false, error: ''}
)
const emit = defineEmits<{
  'update:selectedSourceId': [sourceId: number | null]
  retry: []
}>()
const router = useRouter()
const metric = ref<TypeDistributionMetric>('size')

const metricLabel = computed(() => (metric.value === 'size' ? '按占用空间' : '按文件数量'))
const chartOption = computed(() =>
  buildTypeDistributionOption(props.distribution?.categories ?? [], metric.value)
)
const scopeLabel = computed(() =>
  props.selectedSourceId == null
    ? ''
    : props.sourceOptions.find((item) => item.id === props.selectedSourceId)?.name ??
      `存储源 #${props.selectedSourceId}`
)
const hasChartData = computed(() =>
  (props.distribution?.categories ?? []).some((stat) =>
    metric.value === 'size' ? stat.totalBytes > 0 : stat.fileCount > 0
  )
)

function clampPercent(value: number): number {
  if (!Number.isFinite(value)) return 0
  return Math.min(100, Math.max(0, value))
}

const categoryRows = computed(() =>
  (props.distribution?.categories ?? []).map((stat) => {
    const meta = getFileCategoryMeta(stat.category)
    return {
      ...stat,
      label: stat.label || meta.label,
      color: meta.color,
      percent: clampPercent(metric.value === 'size' ? stat.sizePercent : stat.countPercent),
      valueText: metric.value === 'size' ? formatBytes(stat.totalBytes) : `${stat.fileCount} 个文件`
    }
  })
)
const extensionItems = computed(() =>
  (props.distribution?.topExtensions ?? []).map((item) => ({
    ...item,
    label: item.extension ? `.${item.extension}` : '无扩展名',
    percent: clampPercent(metric.value === 'size' ? item.sizePercent : item.countPercent),
    valueText: metric.value === 'size' ? formatBytes(item.totalBytes) : `${item.fileCount} 个文件`
  }))
)

function handleSourceChange(value: string | number) {
  if (value === ALL_SOURCE_VALUE || value === '') {
    emit('update:selectedSourceId', null)
    return
  }
  const parsed = Number(value)
  emit('update:selectedSourceId', Number.isFinite(parsed) && parsed > 0 ? parsed : null)
}

function goVfs() {
  void router.push('/vfs')
}
</script>

<template>
  <el-card shadow="never" class="type-distribution-card">
    <template #header>
      <div class="card-header">
        <div>
          <h2 class="section-title">文件类型分布</h2>
          <p class="section-subtitle">按 7 大语义分类统计活跃可达文件，支持空间与数量双维度对比。</p>
        </div>
        <div class="header-meta">
          <span v-if="scopeLabel" class="scope-badge">{{ scopeLabel }}</span>
          <span v-if="loading && distribution && !error" class="scope-badge">刷新中…</span>
        </div>
      </div>
    </template>

    <div role="search" class="type-toolbar">
      <el-select
        :model-value="selectedSourceId ?? ALL_SOURCE_VALUE"
        aria-label="筛选存储源"
        class="source-select"
        @update:model-value="handleSourceChange"
      >
        <el-option :value="ALL_SOURCE_VALUE" label="全平台" />
        <el-option v-for="source in sourceOptions" :key="source.id" :value="source.id" :label="source.name" />
      </el-select>
      <div class="metric-switch" role="group" aria-label="统计维度切换">
        <button
          v-for="option in METRIC_OPTIONS"
          :key="option.value"
          type="button"
          class="metric-button"
          :class="{active: metric === option.value}"
          :aria-pressed="metric === option.value"
          @click="metric = option.value"
        >
          {{ option.label }}
        </button>
      </div>
    </div>

    <div v-if="error" class="state-block" role="alert">
      <el-empty :image-size="60" :description="`文件类型分布加载失败：${error}`">
        <el-button type="primary" native-type="button" @click="emit('retry')">重试加载</el-button>
      </el-empty>
    </div>
    <div v-else-if="loading && !distribution" class="state-block" role="status">
      <el-empty :image-size="60" description="正在加载文件类型分布数据…" />
    </div>
    <el-empty v-else-if="!distribution" :image-size="72" description="暂无文件类型分布数据" />
    <el-empty
      v-else-if="distribution.totalFiles === 0"
      :image-size="72"
      description="当前范围内暂无活跃文件，上传文件后即可查看文件类型分布。"
    >
      <el-button type="primary" native-type="button" @click="goVfs">前往 VFS 上传文件</el-button>
    </el-empty>

    <div v-else class="type-body">
      <div class="type-chart-panel">
        <EChartCanvas
          v-if="hasChartData"
          :option="chartOption"
          :aria-label="`文件类型分布环形图（${metricLabel}）`"
          height="280px"
        />
        <el-empty v-else :image-size="60" description="当前统计维度暂无可视化数据" />
      </div>
      <div class="type-detail-panel">
        <section class="detail-section" aria-label="文件类型分类占比">
          <h3 class="detail-title">7 大语义分类占比</h3>
          <ul class="category-list">
            <li v-for="item in categoryRows" :key="item.category" class="category-row">
              <span class="category-dot" :style="{background: item.color}" />
              <div class="category-info">
                <div class="category-line">
                  <span class="category-label">{{ item.label }}</span>
                  <span class="category-value">{{ item.valueText }} · {{ item.percent }}%</span>
                </div>
                <progress
                  class="category-progress"
                  :value="item.percent"
                  max="100"
                  :aria-label="`${item.label} 占比 ${item.percent}%`"
                />
              </div>
            </li>
          </ul>
        </section>
        <section v-if="extensionItems.length > 0" class="detail-section" aria-label="Top 扩展名">
          <h3 class="detail-title">Top 扩展名</h3>
          <ul class="extension-list">
            <li
              v-for="ext in extensionItems"
              :key="ext.extension ? '.' + ext.extension : '__no_ext__'"
              class="extension-chip"
              :title="`${ext.valueText} · ${ext.percent}%`"
            >
              <span class="extension-name">{{ ext.label }}</span>
              <span>{{ ext.percent }}%</span>
            </li>
          </ul>
        </section>
      </div>
    </div>
  </el-card>
</template>

<style scoped>
.card-header {display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 12px;}
.section-title {margin: 0; font-size: 1rem; font-weight: 600; color: var(--mcd-text-primary);}
.section-subtitle {margin: 4px 0 0; font-size: .8rem; color: var(--mcd-text-muted);}
.header-meta {display: flex; flex-wrap: wrap; align-items: center; gap: 6px;}
.scope-badge {padding: 2px 10px; border: 1px solid var(--mcd-border); border-radius: 999px; font-size: .78rem; color: var(--mcd-text-secondary);}
.type-toolbar {display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-block-end: 16px;}
.source-select {inline-size: 220px;}
.metric-switch {display: inline-flex; overflow: hidden; border: 1px solid var(--mcd-border); border-radius: 6px;}
.metric-button {border: 0; padding: 6px 12px; background: var(--mcd-bg-surface); font-size: .82rem; color: var(--mcd-text-secondary); cursor: pointer;}
.metric-button.active {background: var(--mcd-accent-soft); font-weight: 600; color: var(--mcd-accent);}
.type-body {display: grid; grid-template-columns: minmax(0, 1.05fr) minmax(0, 1fr); gap: 20px; align-items: start;}
.type-body > * {min-inline-size: 0;}
.detail-section + .detail-section {margin-block-start: 16px;}
.detail-title {margin: 0 0 10px; font-size: .85rem; font-weight: 600; color: var(--mcd-text-secondary);}
.category-list, .extension-list {margin: 0; padding: 0; list-style: none;}
.category-list {display: grid; gap: 10px;}
.category-row {display: flex; align-items: flex-start; gap: 8px;}
.category-dot {flex: none; inline-size: 10px; block-size: 10px; margin-block-start: 4px; border-radius: 50%;}
.category-info {flex: 1; min-inline-size: 0;}
.category-line {display: flex; justify-content: space-between; gap: 8px; font-size: .82rem;}
.category-label {font-weight: 600; color: var(--mcd-text-primary);}
.category-value {color: var(--mcd-text-secondary); white-space: nowrap;}
.category-progress {inline-size: 100%; block-size: 4px; margin-block-start: 4px;}
.extension-list {display: flex; flex-wrap: wrap; gap: 8px;}
.extension-chip {display: inline-flex; gap: 6px; padding: 4px 10px; border-radius: 999px; background: #f3f4f6; font-size: .78rem; color: var(--mcd-text-secondary);}
.extension-name {font-weight: 600; color: var(--mcd-text-primary);}
@media (max-width: 900px) {.type-body {grid-template-columns: 1fr;}}
</style>
