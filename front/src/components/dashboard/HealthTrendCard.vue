<script setup lang="ts">
import {computed} from 'vue'
import {
  DEFAULT_HEALTH_TREND_WINDOW,
  HEALTH_TREND_WINDOWS,
  type DashboardHealthTrendResponse,
  type HealthTrendWindow
} from '@/api/dashboard'
import EChartCanvas from './EChartCanvas.vue'
import {HEALTH_TREND_WINDOW_OPTIONS, formatAverageLatency} from '@/utils/dashboard'
import {buildHealthTrendOption} from '@/utils/dashboardCharts'
import {
  formatDateTime,
  formatLatency,
  getHealthStatusMeta,
  getStorageTypeShortLabel
} from '@/utils/storageSource'

const ALL_SOURCE_VALUE = 'ALL'

interface SourceOption {
  id: number
  name: string
}

const props = withDefaults(
  defineProps<{
    trend: DashboardHealthTrendResponse | null
    sourceOptions?: ReadonlyArray<SourceOption>
    selectedWindow?: HealthTrendWindow
    selectedSourceId?: number | null
    loading?: boolean
    error?: string
  }>(),
  {
    sourceOptions: () => [],
    selectedWindow: DEFAULT_HEALTH_TREND_WINDOW,
    selectedSourceId: null,
    loading: false,
    error: ''
  }
)
const emit = defineEmits<{
  'update:selectedWindow': [window: HealthTrendWindow]
  'update:selectedSourceId': [sourceId: number | null]
  retry: []
}>()

const windowLabel = computed(
  () => HEALTH_TREND_WINDOW_OPTIONS.find((item) => item.value === props.selectedWindow)?.label ?? props.selectedWindow
)
const chartOption = computed(() => (props.trend ? buildHealthTrendOption(props.trend) : null))
const rows = computed(() =>
  (props.trend?.series ?? []).map((item) => {
    const latestPoint = item.points.length > 0 ? item.points[item.points.length - 1] : null
    return {
      ...item,
      typeLabel: getStorageTypeShortLabel(item.sourceType),
      healthMeta: getHealthStatusMeta(item.healthStatus),
      latestPoint,
      latestStatusMeta: latestPoint ? getHealthStatusMeta(latestPoint.probeStatus) : null
    }
  })
)
const hasSamplePoints = computed(() => rows.value.some((row) => row.points.length > 0))
const truncatedSources = computed(() =>
  (props.trend?.series ?? [])
    .filter((item) => item.truncated)
    .map((item) => item.storageSourceName || `存储源 #${item.storageSourceId}`)
)
const truncationMessage = computed(() => {
  const limit = props.trend?.limitPerSource ?? 0
  return `以下存储源采样点超过每源 ${limit} 条上限，图表仅保留最新 ${limit} 条采样点：${truncatedSources.value.join('、')}。可用率与延迟摘要仍按全窗口聚合。`
})

function handleWindowChange(value: string | number) {
  const next = String(value) as HealthTrendWindow
  if (HEALTH_TREND_WINDOWS.includes(next)) {
    emit('update:selectedWindow', next)
  }
}

function handleSourceChange(value: string | number) {
  if (value === ALL_SOURCE_VALUE || value === '') {
    emit('update:selectedSourceId', null)
    return
  }
  const parsed = Number(value)
  emit('update:selectedSourceId', Number.isFinite(parsed) && parsed > 0 ? parsed : null)
}
</script>

<template>
  <el-card shadow="never" class="health-trend-card">
    <template #header>
      <div class="card-header">
        <div>
          <h2 class="section-title">存储源健康与延迟趋势</h2>
          <p class="section-subtitle">按探活采样展示各存储源响应延迟曲线、可用率与降级阈值参考线。</p>
        </div>
        <div class="header-meta">
          <span v-if="loading && trend && !error" class="meta-badge">刷新中…</span>
          <el-tag v-if="trend && !error" size="small" type="warning" effect="plain">降级阈值 {{ trend.degradedLatencyThresholdMs }} ms</el-tag>
        </div>
      </div>
    </template>

    <div role="search" class="trend-toolbar" aria-label="健康趋势筛选">
      <el-select
        :model-value="selectedWindow"
        aria-label="选择健康趋势时间窗口"
        class="window-select"
        @update:model-value="handleWindowChange"
      >
        <el-option v-for="item in HEALTH_TREND_WINDOW_OPTIONS" :key="item.value" :value="item.value" :label="item.label" />
      </el-select>
      <el-select
        :model-value="selectedSourceId ?? ALL_SOURCE_VALUE"
        aria-label="筛选健康趋势存储源"
        class="source-select"
        @update:model-value="handleSourceChange"
      >
        <el-option :value="ALL_SOURCE_VALUE" label="全部存储源" />
        <el-option v-for="source in sourceOptions" :key="source.id" :value="source.id" :label="source.name" />
      </el-select>
    </div>

    <div v-if="error" class="state-block" role="alert">
      <el-empty :image-size="60" :description="`健康趋势加载失败：${error}`">
        <el-button type="primary" native-type="button" @click="emit('retry')">重试加载</el-button>
      </el-empty>
    </div>
    <div v-else-if="loading && !trend" class="state-block" role="status">
      <el-empty :image-size="60" description="正在加载健康趋势数据…" />
    </div>
    <el-empty v-else-if="!trend" :image-size="72" description="暂无健康趋势数据" />
    <el-empty v-else-if="trend.series.length === 0" :image-size="72" description="尚未接入存储源，暂无健康趋势数据" />

    <div v-else class="trend-body">
      <el-alert
        v-if="truncatedSources.length > 0"
        type="warning"
        role="alert"
        :closable="false"
        show-icon
        :title="truncationMessage"
      />

      <div class="trend-chart-panel">
        <EChartCanvas
          v-if="chartOption && hasSamplePoints"
          :option="chartOption"
          :aria-label="`存储源延迟趋势折线图（${windowLabel}）`"
          height="300px"
        />
        <el-empty
          v-else
          :image-size="60"
          description="所选时间窗口内暂无探活采样记录，请等待下一轮探活或切换更长时间窗口。"
        />
      </div>

      <div class="table-wrap">
        <table class="trend-table">
          <caption class="visually-hidden">各存储源健康趋势可用率与延迟摘要</caption>
          <thead>
            <tr>
              <th scope="col">存储源</th>
              <th scope="col">最近状态</th>
              <th scope="col">可用率</th>
              <th scope="col">延迟（平均 / 峰值）</th>
              <th scope="col">采样统计</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.storageSourceId">
              <td>
                <span class="source-name">{{ row.storageSourceName || `存储源 #${row.storageSourceId}` }}</span>
                <span class="source-meta-line">
                  <span>{{ row.typeLabel }} · 当前</span>
                  <el-tag size="small" effect="plain" :type="row.healthMeta.tagType">{{ row.healthMeta.label }}</el-tag>
                </span>
                <span v-if="row.totalSampleCount === 0" class="node-empty-hint">当前窗口暂无采样，等待探活或切换更长窗口</span>
              </td>
              <td>
                <template v-if="row.latestPoint && row.latestStatusMeta">
                  <el-tag size="small" effect="plain" :type="row.latestStatusMeta.tagType">{{ row.latestStatusMeta.label }}</el-tag>
                  <span class="cell-hint">{{ formatDateTime(row.latestPoint.sampledAt) }}</span>
                </template>
                <span v-else class="cell-hint">无采样</span>
              </td>
              <td>
                <span>{{ row.availabilityPercent == null ? '--' : `${row.availabilityPercent}%` }}</span>
                <span class="cell-hint">在线 {{ row.onlineCount }} / 降级 {{ row.degradedCount }} / 离线 {{ row.offlineCount }}</span>
              </td>
              <td>
                <span>平均 {{ formatAverageLatency(row.avgLatencyMs) }}</span>
                <span class="cell-hint">峰值 {{ formatLatency(row.maxLatencyMs) }}</span>
              </td>
              <td>
                <span>共 {{ row.totalSampleCount }} 条</span>
                <el-tag v-if="row.truncated" size="small" type="warning" effect="light">采样已截断</el-tag>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </el-card>
</template>

<style scoped>
.card-header {display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 12px;}
.section-title {margin: 0; font-size: 1rem; font-weight: 600; color: var(--mcd-text-primary);}
.section-subtitle {margin: 4px 0 0; font-size: .8rem; color: var(--mcd-text-muted);}
.header-meta {display: flex; flex-wrap: wrap; align-items: center; gap: 6px;}
.meta-badge {padding: 2px 10px; border: 1px solid var(--mcd-border); border-radius: 999px; font-size: .78rem; color: var(--mcd-text-secondary);}
.trend-toolbar {display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-block-end: 16px;}
.window-select {inline-size: 170px;}
.source-select {inline-size: 220px;}
.trend-body {display: grid; gap: 16px;}
.table-wrap {overflow-x: auto;}
.trend-table {inline-size: 100%; border-collapse: collapse; font-size: .85rem;}
.trend-table th, .trend-table td {padding: 8px 10px; border-block-end: 1px solid var(--mcd-border); text-align: start; vertical-align: top;}
.trend-table th {font-weight: 600; color: var(--mcd-text-muted); background: #fafafa; white-space: nowrap;}
.source-name {display: block; font-weight: 600; color: var(--mcd-text-primary);}
.source-meta-line {display: inline-flex; flex-wrap: wrap; align-items: center; gap: 4px; margin-block-start: 2px; font-size: .75rem; color: var(--mcd-text-muted);}
.cell-hint, .node-empty-hint {display: block; margin-block-start: 2px; font-size: .75rem; color: var(--mcd-text-muted);}
.node-empty-hint {color: #b45309;}
</style>
