<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, ref} from 'vue'
import {useRouter} from 'vue-router'
import {
  DEFAULT_HEALTH_TREND_WINDOW,
  getDashboardHealthTrend,
  getDashboardOverview,
  getDashboardTypeDistribution,
  type DashboardHealthTrendResponse,
  type DashboardOverviewResponse,
  type DashboardTypeDistributionResponse,
  type HealthTrendWindow
} from '@/api/dashboard'
import {ApiError} from '@/api/http'
import DashboardKpiCards from '@/components/dashboard/DashboardKpiCards.vue'
import CapacityWaterlineCard from '@/components/dashboard/CapacityWaterlineCard.vue'
import TypeDistributionCard from '@/components/dashboard/TypeDistributionCard.vue'
import HealthTrendCard from '@/components/dashboard/HealthTrendCard.vue'

const DEFAULT_ERROR_MESSAGE = '服务暂时不可用'

const router = useRouter()

const overview = ref<DashboardOverviewResponse | null>(null)
const overviewLoading = ref(false)
const overviewError = ref('')
const typeDistribution = ref<DashboardTypeDistributionResponse | null>(null)
const typeLoading = ref(false)
const typeError = ref('')
const typeSourceId = ref<number | null>(null)
const healthTrend = ref<DashboardHealthTrendResponse | null>(null)
const trendLoading = ref(false)
const trendError = ref('')
const trendWindow = ref<HealthTrendWindow>(DEFAULT_HEALTH_TREND_WINDOW)
const trendSourceId = ref<number | null>(null)

let overviewSeq = 0
let typeSeq = 0
let trendSeq = 0
let isUnmounted = false

const sourceOptions = computed(() =>
  (overview.value?.sources ?? []).map((source) => ({id: source.id, name: source.name}))
)
const isZeroSource = computed(
  () => !overviewError.value && overview.value !== null && overview.value.sources.length === 0
)

function resolveErrorMessage(err: unknown): string {
  return err instanceof Error && err.message ? err.message : DEFAULT_ERROR_MESSAGE
}

async function loadOverview() {
  const seq = ++overviewSeq
  overviewLoading.value = true
  overviewError.value = ''
  try {
    const data = await getDashboardOverview()
    if (isUnmounted || seq !== overviewSeq) return
    overview.value = data
    const validIds = new Set(data.sources.map((source) => source.id))
    if (typeSourceId.value !== null && !validIds.has(typeSourceId.value)) {
      typeSourceId.value = null
      void loadTypeDistribution()
    }
    if (trendSourceId.value !== null && !validIds.has(trendSourceId.value)) {
      trendSourceId.value = null
      void loadHealthTrend()
    }
  } catch (err) {
    if (isUnmounted || seq !== overviewSeq) return
    overviewError.value = resolveErrorMessage(err)
  } finally {
    if (!isUnmounted && seq === overviewSeq) overviewLoading.value = false
  }
}

async function loadTypeDistribution() {
  const seq = ++typeSeq
  const sourceId = typeSourceId.value
  typeLoading.value = true
  typeError.value = ''
  try {
    const data = await getDashboardTypeDistribution(sourceId)
    if (isUnmounted || seq !== typeSeq) return
    typeDistribution.value = data
  } catch (err) {
    if (isUnmounted || seq !== typeSeq) return
    if (err instanceof ApiError && err.code === 404 && sourceId !== null) {
      typeSourceId.value = null
      void loadTypeDistribution()
      return
    }
    typeError.value = resolveErrorMessage(err)
  } finally {
    if (!isUnmounted && seq === typeSeq) typeLoading.value = false
  }
}

async function loadHealthTrend() {
  const seq = ++trendSeq
  const windowCode = trendWindow.value
  const sourceId = trendSourceId.value
  trendLoading.value = true
  trendError.value = ''
  try {
    const data = await getDashboardHealthTrend({window: windowCode, storageSourceId: sourceId})
    if (isUnmounted || seq !== trendSeq) return
    healthTrend.value = data
  } catch (err) {
    if (isUnmounted || seq !== trendSeq) return
    if (err instanceof ApiError && err.code === 404 && sourceId !== null) {
      trendSourceId.value = null
      void loadHealthTrend()
      return
    }
    trendError.value = resolveErrorMessage(err)
  } finally {
    if (!isUnmounted && seq === trendSeq) trendLoading.value = false
  }
}

async function loadAll() {
  await Promise.allSettled([loadOverview(), loadTypeDistribution(), loadHealthTrend()])
}

function reloadOverview() {
  void loadOverview()
}

function reloadTypeDistribution() {
  void loadTypeDistribution()
}

function reloadHealthTrend() {
  void loadHealthTrend()
}

function handleTypeSourceChange(sourceId: number | null) {
  if (typeSourceId.value === sourceId) return
  typeSourceId.value = sourceId
  void loadTypeDistribution()
}

function handleTrendWindowChange(windowCode: HealthTrendWindow) {
  if (trendWindow.value === windowCode) return
  trendWindow.value = windowCode
  void loadHealthTrend()
}

function handleTrendSourceChange(sourceId: number | null) {
  if (trendSourceId.value === sourceId) return
  trendSourceId.value = sourceId
  void loadHealthTrend()
}

function goToSources() {
  void router.push('/sources')
}

function goToVfs() {
  void router.push('/vfs')
}

function goToDedup() {
  void router.push('/dedup')
}

onMounted(() => {
  void loadAll()
})

onBeforeUnmount(() => {
  isUnmounted = true
})
</script>

<template>
  <section class="module-page dashboard-view">
    <div class="page-intro">
      <div>
        <h1 class="page-title">多云全景监控看板</h1>
        <p class="page-subtitle">
          聚合展示各存储源容量水位、连通性健康趋势、文件类型分布与去重释放空间统计。
        </p>
      </div>
      <el-button
        native-type="button"
        :loading="overviewLoading || typeLoading || trendLoading"
        @click="loadAll"
      >
        刷新看板
      </el-button>
    </div>

    <el-card v-if="isZeroSource" shadow="never" class="zero-source-card">
      <template #header>接入首个存储源，开启多云全景监控</template>
      <el-empty
        description="当前尚未接入任何存储源。完成存储源接入与首次探活后，看板将展示容量水位、健康趋势、文件类型分布与去重治理收益。"
      >
        <div class="zero-source-actions">
          <el-button type="primary" native-type="button" @click="goToSources">前往存储源管理</el-button>
          <el-button native-type="button" @click="goToVfs">进入 VFS 工作台</el-button>
          <el-button native-type="button" @click="goToDedup">查看查重中心</el-button>
        </div>
      </el-empty>
    </el-card>

    <template v-else>
      <el-card v-if="overviewError" shadow="never" role="alert">
        <div class="section-state-body">
          <span>全景总览加载失败：{{ overviewError }}</span>
          <el-button type="primary" native-type="button" @click="reloadOverview">重试加载总览</el-button>
        </div>
      </el-card>
      <el-card v-else-if="overviewLoading && !overview" shadow="never" role="status">
        <div class="section-state-body">正在加载全景总览数据…</div>
      </el-card>
      <template v-else>
        <DashboardKpiCards :overview="overview" />
        <CapacityWaterlineCard :sources="overview?.sources ?? []" />
      </template>

      <TypeDistributionCard
        :distribution="typeDistribution"
        :source-options="sourceOptions"
        :selected-source-id="typeSourceId"
        :loading="typeLoading"
        :error="typeError"
        @update:selected-source-id="handleTypeSourceChange"
        @retry="reloadTypeDistribution"
      />

      <HealthTrendCard
        :trend="healthTrend"
        :source-options="sourceOptions"
        :selected-window="trendWindow"
        :selected-source-id="trendSourceId"
        :loading="trendLoading"
        :error="trendError"
        @update:selected-window="handleTrendWindowChange"
        @update:selected-source-id="handleTrendSourceChange"
        @retry="reloadHealthTrend"
      />
    </template>
  </section>
</template>

<style scoped>
.zero-source-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px;
}

.section-state-body {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
</style>
