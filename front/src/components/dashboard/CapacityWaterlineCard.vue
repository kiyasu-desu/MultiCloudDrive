<script setup lang="ts">
import {computed} from 'vue'
import type {DashboardSourceCapacity} from '@/api/dashboard'
import EChartCanvas from './EChartCanvas.vue'
import {getCapacityLevel, resolveCapacityUsagePercent} from '@/utils/dashboard'
import {buildCapacityWaterlineOption} from '@/utils/dashboardCharts'
import {formatBytes, getHealthStatusMeta, getStorageTypeShortLabel} from '@/utils/storageSource'

const props = withDefaults(defineProps<{sources?: ReadonlyArray<DashboardSourceCapacity>}>(), {
  sources: () => []
})

const chartOption = computed(() => buildCapacityWaterlineOption(props.sources))
const unknownCapacityCount = computed(
  () => props.sources.filter((source) => resolveCapacityUsagePercent(source) == null).length
)
const overQuotaCount = computed(() => props.sources.filter((source) => source.overQuota).length)
const rows = computed(() =>
  props.sources.map((source) => {
    const percent = resolveCapacityUsagePercent(source)
    return {
      ...source,
      level: getCapacityLevel(source),
      healthMeta: getHealthStatusMeta(source.healthStatus),
      typeLabel: getStorageTypeShortLabel(source.sourceType),
      waterlineText: percent == null ? '未设配额' : `${percent}%`,
      waterlineHint:
        percent == null
          ? `已用 ${formatBytes(source.usedBytes)} · 纳管 ${formatBytes(source.managedFileBytes)}`
          : `已用 ${formatBytes(source.usedBytes)} / 总容量 ${formatBytes(source.totalBytes)}`
    }
  })
)
</script>

<template>
  <el-card shadow="never" class="capacity-waterline-card">
    <template #header>
      <div class="card-header">
        <div>
          <h2 class="section-title">多源容量水位</h2>
          <p class="section-subtitle">对比各存储源容量使用率与配额状态，未设配额源单独标识。</p>
        </div>
        <div v-if="sources.length > 0" class="header-tags">
          <el-tag v-if="overQuotaCount > 0" size="small" type="danger" effect="light">超配额 {{ overQuotaCount }}</el-tag>
          <el-tag v-if="unknownCapacityCount > 0" size="small" type="info" effect="light">未设配额 {{ unknownCapacityCount }}</el-tag>
        </div>
      </div>
    </template>

    <el-empty v-if="sources.length === 0" :image-size="72" description="暂无存储源容量水位数据" />
    <div v-else class="capacity-body">
      <EChartCanvas :option="chartOption" aria-label="多源容量水位柱状图" height="280px" />
      <div class="table-wrap">
        <table class="waterline-table">
          <caption class="visually-hidden">各存储源容量水位与健康状态明细</caption>
          <thead>
            <tr>
              <th scope="col">存储源</th>
              <th scope="col">类型</th>
              <th scope="col">健康状态</th>
              <th scope="col">容量水位</th>
              <th scope="col">纳管占用</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id">
              <td>
                <span class="source-name">{{ row.name }}</span>
                <span class="source-meta">权重 {{ row.priorityWeight }}</span>
              </td>
              <td>{{ row.typeLabel }}</td>
              <td><el-tag size="small" effect="plain" :type="row.healthMeta.tagType">{{ row.healthMeta.label }}</el-tag></td>
              <td>
                <div class="waterline-main">
                  <span>{{ row.waterlineText }}</span>
                  <span class="waterline-level" :style="{color: row.level.color}">{{ row.level.label }}</span>
                </div>
                <div class="waterline-hint">{{ row.waterlineHint }}</div>
              </td>
              <td>{{ row.managedFileCount }} 个 · {{ formatBytes(row.managedFileBytes) }}</td>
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
.header-tags {display: flex; flex-wrap: wrap; gap: 6px;}
.capacity-body {display: grid; gap: 16px;}
.table-wrap {overflow-x: auto;}
.waterline-table {inline-size: 100%; border-collapse: collapse; font-size: .85rem;}
.waterline-table th, .waterline-table td {padding: 8px 10px; border-block-end: 1px solid var(--mcd-border); text-align: start; white-space: nowrap;}
.waterline-table th {font-weight: 600; color: var(--mcd-text-muted); background: #fafafa;}
.source-name {display: block; font-weight: 600; color: var(--mcd-text-primary);}
.source-meta, .waterline-hint {display: block; font-size: .75rem; color: var(--mcd-text-muted);}
.waterline-main {display: flex; align-items: center; gap: 6px;}
.waterline-level {font-size: .78rem; font-weight: 600;}
</style>
