<script setup lang="ts">
import {computed} from 'vue'
import {useRouter} from 'vue-router'
import type {DashboardHealthCounts, DashboardOverviewResponse} from '@/api/dashboard'
import type {HealthStatus} from '@/api/sources'
import {getCapacityLevel, resolveCapacityUsagePercent} from '@/utils/dashboard'
import {formatDedupTaskScopeLabel} from '@/utils/dedup'
import {formatBytes, getHealthStatusMeta} from '@/utils/storageSource'

const props = defineProps<{overview: DashboardOverviewResponse | null}>()
const router = useRouter()

const HEALTH_BREAKDOWN: Array<[HealthStatus, keyof DashboardHealthCounts]> = [
  ['ONLINE', 'online'],
  ['DEGRADED', 'degraded'],
  ['OFFLINE', 'offline'],
  ['UNVERIFIED', 'unverified'],
  ['DISABLED', 'disabled']
]

const healthCounts = computed(() => props.overview?.healthCounts ?? null)
const healthBreakdown = computed(() => {
  const counts = healthCounts.value
  return counts
    ? HEALTH_BREAKDOWN.map(([status, key]) => ({
        status,
        meta: getHealthStatusMeta(status),
        count: counts[key]
      }))
    : []
})
const capacitySummary = computed(() => props.overview?.capacitySummary ?? null)
const capacityInput = computed(() => {
  const summary = capacitySummary.value
  if (!summary) return null
  return {
    capacityKnown: summary.knownCapacityTotalBytes > 0,
    totalBytes: summary.knownCapacityTotalBytes,
    usedBytes: summary.knownCapacityUsedBytes,
    usagePercent: summary.usagePercent,
    overQuota:
      summary.knownCapacityTotalBytes > 0 && summary.knownCapacityUsedBytes > summary.knownCapacityTotalBytes
  }
})
const capacityLevel = computed(() => (capacityInput.value ? getCapacityLevel(capacityInput.value) : null))
const capacityValueText = computed(() => {
  if (!capacityInput.value) return '--'
  const percent = resolveCapacityUsagePercent(capacityInput.value)
  return percent == null ? '未设配额' : `${percent}%`
})
const storageStats = computed(() => props.overview?.storageStats ?? null)
const dedupSummary = computed(() => props.overview?.dedupSummary ?? null)

function goDedupCenter() {
  void router.push('/dedup')
}
</script>

<template>
  <div class="dashboard-kpi-cards">
    <el-card shadow="never" class="dashboard-kpi-card">
      <div class="kpi-card-head"><span class="kpi-label">存储源健康概览</span></div>
      <div class="kpi-value">{{ healthCounts ? healthCounts.total : '--' }}<span v-if="healthCounts" class="kpi-unit">个源</span></div>
      <div v-if="healthCounts" class="health-tags" role="group" aria-label="存储源五态健康分布">
        <el-tag v-for="item in healthBreakdown" :key="item.status" size="small" effect="plain" :type="item.meta.tagType">
          {{ item.meta.symbol }} {{ item.meta.label }} {{ item.count }}
        </el-tag>
      </div>
      <div v-else class="kpi-hint">暂无存储源健康统计</div>
    </el-card>

    <el-card shadow="never" class="dashboard-kpi-card">
      <div class="kpi-card-head">
        <span class="kpi-label">聚合容量水位</span>
        <el-tag v-if="capacityLevel" size="small" effect="light" :type="capacityLevel.tagType">{{ capacityLevel.label }}</el-tag>
      </div>
      <div class="kpi-value" :style="capacityLevel ? {color: capacityLevel.color} : undefined">{{ capacityValueText }}</div>
      <template v-if="capacitySummary">
        <div v-if="capacitySummary.knownCapacityTotalBytes > 0" class="kpi-hint">已设配额已用 {{ formatBytes(capacitySummary.knownCapacityUsedBytes) }} / {{ formatBytes(capacitySummary.knownCapacityTotalBytes) }}</div>
        <div v-else class="kpi-hint">暂无已设配额源</div>
        <div class="kpi-hint">全源已用 {{ formatBytes(capacitySummary.totalUsedBytes) }} · 纳管占用 {{ formatBytes(capacitySummary.totalManagedFileBytes) }}</div>
        <div v-if="capacitySummary.unknownCapacitySourceCount > 0" class="kpi-hint is-warning">
          {{ capacitySummary.unknownCapacitySourceCount }} 个未设配额源未计入全局使用率
        </div>
      </template>
      <div v-else class="kpi-hint">暂无容量汇总数据</div>
    </el-card>

    <el-card shadow="never" class="dashboard-kpi-card">
      <div class="kpi-card-head"><span class="kpi-label">活跃文件与回收站占用</span></div>
      <div class="kpi-value">{{ storageStats ? storageStats.activeFileCount : '--' }}<span v-if="storageStats" class="kpi-unit">个活跃文件</span></div>
      <template v-if="storageStats">
        <div class="kpi-hint">活跃目录 {{ storageStats.activeDirectoryCount }} · 物理对象 {{ storageStats.physicalObjectCount }}</div>
        <div class="kpi-hint">
          回收站 {{ storageStats.recycledTopLevelCount }} 项（{{ storageStats.recycledFileCount }} 个文件，占用
          {{ formatBytes(storageStats.recycledBytes) }}）
        </div>
      </template>
      <div v-else class="kpi-hint">暂无文件与回收站统计</div>
    </el-card>

    <el-card shadow="never" class="dashboard-kpi-card">
      <div class="kpi-card-head">
        <span class="kpi-label">去重治理收益</span>
        <el-tag v-if="dedupSummary?.hasRunningTask" size="small" type="warning" effect="light">查重进行中</el-tag>
      </div>
      <div class="kpi-value">{{ dedupSummary ? formatBytes(dedupSummary.resolvedReclaimableBytes) : '--' }}</div>
      <template v-if="dedupSummary">
        <div class="kpi-hint">
          剩余可释放 {{ formatBytes(dedupSummary.remainingReclaimableBytes) }} · 待处理簇
          {{ dedupSummary.pendingGroups }} / 已解决 {{ dedupSummary.resolvedGroups }}
        </div>
        <div class="kpi-hint">累计已清洗 {{ dedupSummary.cleanBatchCount }} 批 {{ dedupSummary.cleanItemCount }} 项</div>
        <div v-if="dedupSummary.latestCompletedTask" class="kpi-hint">
          最新任务 #{{ dedupSummary.latestCompletedTask.id }} · {{ formatDedupTaskScopeLabel(dedupSummary.latestCompletedTask) }}
          · 初始可释放 {{ formatBytes(dedupSummary.latestCompletedTask.reclaimableBytes) }}
        </div>
        <div v-else class="kpi-hint">暂无已完成查重任务</div>
      </template>
      <div v-else class="kpi-hint">暂无去重治理统计</div>
      <div class="kpi-actions">
        <el-button link type="primary" native-type="button" @click="goDedupCenter">前往查重中心</el-button>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.dashboard-kpi-cards {display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 16px;}
.dashboard-kpi-card {block-size: 100%;}
.kpi-card-head {display: flex; align-items: center; justify-content: space-between; gap: 8px; min-block-size: 24px;}
.kpi-unit {margin-inline-start: 6px; font-size: .85rem; font-weight: 500; color: var(--mcd-text-muted);}
.health-tags {display: flex; flex-wrap: wrap; gap: 6px; margin-block-start: 10px;}
.kpi-hint.is-warning {color: #b45309;}
.kpi-actions {margin-block-start: 10px;}
</style>
