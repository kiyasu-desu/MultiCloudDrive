<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, ref} from 'vue'
import {useRouter} from 'vue-router'
import {ElMessage} from 'element-plus'
import {Delete, Refresh} from '@element-plus/icons-vue'
import {
  DEFAULT_DEDUP_TASK_LIST_LIMIT,
  getDedupTask,
  listDedupTasks,
  triggerDedupScan,
  type DedupTaskResponse
} from '@/api/dedup'
import {ApiError} from '@/api/http'
import {listSources, type StorageSourceResponse} from '@/api/sources'
import DedupFunnelOverview from '@/components/dedup/DedupFunnelOverview.vue'
import DedupGroupListPanel from '@/components/dedup/DedupGroupListPanel.vue'
import {DEDUP_POLL_INTERVAL_MS} from '@/utils/dedup'
import type {RecycleSnapshotTab} from '@/utils/recycleSnapshot'

const MAX_POLL_ERROR_RETRIES = 3

const router = useRouter()

const sources = ref<StorageSourceResponse[]>([])
const sourcesLoadError = ref('')
const tasks = ref<DedupTaskResponse[]>([])
const loadingTasks = ref(false)
const tasksLoadError = ref('')

const selectedScopeSourceId = ref<number | null>(null)
const selectedTaskId = ref<number | null>(null)
const startingScan = ref(false)
const pollError = ref('')
const statusAnnouncement = ref('')
const activePollingTaskId = ref<number | null>(null)
const dedupMutationBusy = ref(false)
const groupPanelRef = ref<InstanceType<typeof DedupGroupListPanel> | null>(null)

let loadSeq = 0
let sourcesLoadSeq = 0
let pollSeq = 0
let pollTimer: number | null = null
let consecutivePollErrors = 0
let isUnmounted = false

const selectedTask = computed<DedupTaskResponse | null>(() => {
  if (selectedTaskId.value == null) return tasks.value[0] ?? null
  return tasks.value.find((item) => item.id === selectedTaskId.value) ?? tasks.value[0] ?? null
})

const runningTask = computed<DedupTaskResponse | null>(
  () => tasks.value.find((item) => item.status === 'RUNNING') ?? null
)

const hasRunningTask = computed(() => runningTask.value !== null || activePollingTaskId.value !== null)

function stopPolling() {
  pollSeq += 1
  if (pollTimer !== null) {
    window.clearTimeout(pollTimer)
    pollTimer = null
  }
  activePollingTaskId.value = null
  consecutivePollErrors = 0
}

function upsertTask(updated: DedupTaskResponse, prepend = false) {
  const index = tasks.value.findIndex((item) => item.id === updated.id)
  if (index >= 0) {
    const next = tasks.value.slice()
    next[index] = updated
    tasks.value = next
    return
  }
  tasks.value = prepend ? [updated, ...tasks.value] : [...tasks.value, updated]
}

function scheduleNextPoll(taskId: number, seq: number) {
  if (isUnmounted || seq !== pollSeq) return
  pollTimer = window.setTimeout(() => {
    void pollTaskOnce(taskId, seq)
  }, DEDUP_POLL_INTERVAL_MS)
}

async function pollTaskOnce(taskId: number, seq: number) {
  pollTimer = null
  if (isUnmounted || seq !== pollSeq) return
  try {
    const latest = await getDedupTask(taskId)
    if (isUnmounted || seq !== pollSeq) return
    consecutivePollErrors = 0
    pollError.value = ''
    upsertTask(latest)

    if (latest.status === 'RUNNING') {
      scheduleNextPoll(taskId, seq)
      return
    }

    stopPolling()
    if (latest.status === 'COMPLETED') {
      const msg = latest.errorMessage
        ? `查重任务 #${latest.id} 已完成（含部分跳过或降级告警），命中 ${latest.duplicateGroups} 组冗余簇`
        : `查重任务 #${latest.id} 已完成，命中 ${latest.duplicateGroups} 组冗余簇`
      statusAnnouncement.value = msg
      if (latest.errorMessage) {
        ElMessage.warning(msg)
      } else {
        ElMessage.success(msg)
      }
    } else {
      const msg = `查重任务 #${latest.id} 执行失败：${latest.errorMessage || '扫描异常中断'}`
      statusAnnouncement.value = msg
      ElMessage.error(msg)
    }
    void refreshSources()
    void refreshTasks(false)
  } catch (err) {
    if (isUnmounted || seq !== pollSeq) return
    consecutivePollErrors += 1
    const reason = err instanceof Error ? err.message : '网络请求异常'
    if (consecutivePollErrors >= MAX_POLL_ERROR_RETRIES) {
      pollError.value = `${reason}（已停止自动轮询，请点击「刷新状态」重试）`
      stopPolling()
      return
    }
    pollError.value = `${reason}（正在重试 ${consecutivePollErrors}/${MAX_POLL_ERROR_RETRIES}）`
    scheduleNextPoll(taskId, seq)
  }
}

function startPolling(taskId: number) {
  if (isUnmounted) return
  if (activePollingTaskId.value === taskId && pollTimer !== null) return
  stopPolling()
  activePollingTaskId.value = taskId
  const seq = pollSeq
  scheduleNextPoll(taskId, seq)
}

function syncSelectionAndPolling(preferRunning: boolean) {
  const liveRunning = tasks.value.find((item) => item.status === 'RUNNING') ?? null
  if (preferRunning && liveRunning) {
    selectedTaskId.value = liveRunning.id
    startPolling(liveRunning.id)
    return
  }
  const hasCurrent =
    selectedTaskId.value !== null && tasks.value.some((item) => item.id === selectedTaskId.value)
  if (!hasCurrent) {
    selectedTaskId.value = tasks.value[0]?.id ?? null
  }
  if (liveRunning) {
    startPolling(liveRunning.id)
  } else if (activePollingTaskId.value !== null) {
    stopPolling()
  }
}

function reconcileSelectedScopeSource() {
  if (selectedScopeSourceId.value == null) return
  const matched = sources.value.find((item) => item.id === selectedScopeSourceId.value)
  if (!matched || matched.healthStatus === 'DISABLED') {
    selectedScopeSourceId.value = null
  }
}

async function refreshSources() {
  const seq = ++sourcesLoadSeq
  try {
    const result = await listSources()
    if (isUnmounted || seq !== sourcesLoadSeq) return
    sources.value = result
    sourcesLoadError.value = ''
    reconcileSelectedScopeSource()
  } catch (err) {
    if (isUnmounted || seq !== sourcesLoadSeq) return
    sourcesLoadError.value = err instanceof Error ? err.message : '请检查后端服务状态'
  }
}

async function refreshTasks(preferRunning = true) {
  const seq = ++loadSeq
  loadingTasks.value = true
  tasksLoadError.value = ''
  try {
    const result = await listDedupTasks(DEFAULT_DEDUP_TASK_LIST_LIMIT)
    if (isUnmounted || seq !== loadSeq) return
    tasks.value = result
    pollError.value = ''
    syncSelectionAndPolling(preferRunning)
  } catch (err) {
    if (isUnmounted || seq !== loadSeq) return
    tasksLoadError.value = err instanceof Error ? err.message : '加载查重任务列表失败，请稍后重试'
  } finally {
    if (!isUnmounted && seq === loadSeq) {
      loadingTasks.value = false
    }
  }
}

async function loadInitialData() {
  loadingTasks.value = true
  const seq = ++loadSeq
  const srcSeq = ++sourcesLoadSeq
  const [sourceResult, taskResult] = await Promise.allSettled([
    listSources(),
    listDedupTasks(DEFAULT_DEDUP_TASK_LIST_LIMIT)
  ])
  if (isUnmounted) return

  if (srcSeq === sourcesLoadSeq) {
    if (sourceResult.status === 'fulfilled') {
      sources.value = sourceResult.value
      sourcesLoadError.value = ''
      reconcileSelectedScopeSource()
    } else {
      sourcesLoadError.value =
        sourceResult.reason instanceof Error ? sourceResult.reason.message : '请检查后端服务状态'
    }
  }

  if (seq !== loadSeq) return

  if (taskResult.status === 'fulfilled') {
    tasks.value = taskResult.value
    tasksLoadError.value = ''
    syncSelectionAndPolling(true)
  } else {
    tasksLoadError.value =
      taskResult.reason instanceof Error ? taskResult.reason.message : '加载查重任务列表失败，请稍后重试'
  }
  loadingTasks.value = false
}

async function handleStartScan() {
  if (
    hasRunningTask.value ||
    startingScan.value ||
    dedupMutationBusy.value ||
    (loadingTasks.value && tasks.value.length === 0)
  ) {
    return
  }
  startingScan.value = true
  pollError.value = ''
  loadSeq += 1
  loadingTasks.value = false
  try {
    const payload =
      selectedScopeSourceId.value != null ? {scopeSourceId: selectedScopeSourceId.value} : undefined
    const created = await triggerDedupScan(payload)
    if (isUnmounted) return
    loadSeq += 1
    loadingTasks.value = false
    upsertTask(created, true)
    selectedTaskId.value = created.id
    statusAnnouncement.value = `已启动查重任务 #${created.id}`
    if (created.status === 'RUNNING') {
      startPolling(created.id)
    } else {
      void refreshSources()
      void refreshTasks(false)
    }
  } catch (err) {
    if (isUnmounted) return
    if (err instanceof ApiError && err.code === 409) {
      ElMessage.warning(err.message)
      await Promise.all([refreshSources(), refreshTasks(true)])
      return
    }
    ElMessage.error(err instanceof Error ? err.message : '发起查重扫描失败，请稍后重试')
  } finally {
    startingScan.value = false
  }
}

function handleCleanBusyChange(busy: boolean) {
  dedupMutationBusy.value = busy
}

function handleOpenRecycleTab(tab: RecycleSnapshotTab) {
  void router.push({path: '/recycle', query: {tab}})
}

async function handleRefreshAll() {
  if (startingScan.value || dedupMutationBusy.value) return
  const prevTaskId = selectedTask.value?.id ?? null
  const prevStatus = selectedTask.value?.status ?? null
  const sourcesPromise = refreshSources()
  await refreshTasks(false)
  await sourcesPromise
  if (
    !isUnmounted &&
    !tasksLoadError.value &&
    prevStatus === 'COMPLETED' &&
    selectedTask.value?.status === 'COMPLETED' &&
    selectedTask.value.id === prevTaskId
  ) {
    void groupPanelRef.value?.refresh()
  }
}

function goToRecycleBin() {
  void router.push('/recycle')
}

onMounted(() => {
  void loadInitialData()
})

onBeforeUnmount(() => {
  isUnmounted = true
  stopPolling()
})
</script>

<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">重复文件查重清洗</h1>
        <p class="page-subtitle">
          跨存储源执行三级漏斗精确查重，识别冗余簇并支持安全移入回收站。
        </p>
      </div>
      <div class="header-actions">
        <el-button native-type="button" :icon="Delete" @click="goToRecycleBin">
          前往回收站 / 快照
        </el-button>
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loadingTasks"
          :disabled="dedupMutationBusy || startingScan"
          @click="handleRefreshAll"
        >
          刷新数据
        </el-button>
      </div>
    </div>

    <p class="visually-hidden" role="status" aria-live="polite">{{ statusAnnouncement }}</p>

    <el-alert
      v-if="tasksLoadError"
      type="error"
      role="alert"
      :title="tasksLoadError"
      :closable="false"
      show-icon
    >
      <el-button size="small" native-type="button" @click="refreshTasks(true)">重试加载</el-button>
    </el-alert>

    <DedupFunnelOverview
      :task="selectedTask"
      :tasks="tasks"
      :sources="sources"
      :selected-scope-source-id="selectedScopeSourceId"
      :selected-task-id="selectedTask?.id ?? null"
      :has-running-task="hasRunningTask"
      :starting-scan="startingScan"
      :mutation-busy="dedupMutationBusy"
      :loading-tasks="loadingTasks"
      :sources-load-error="sourcesLoadError"
      :poll-error="pollError"
      @update:selected-scope-source-id="selectedScopeSourceId = $event"
      @update:selected-task-id="selectedTaskId = $event"
      @start-scan="handleStartScan"
      @refresh="handleRefreshAll"
    />

    <el-card shadow="never">
      <template #header>
        <h2 class="section-title">冗余簇明细与安全清洗</h2>
      </template>
      <p v-if="selectedTask?.status === 'RUNNING'" class="placeholder-copy">
        任务 #{{ selectedTask.id }} 正在后台扫描中，完成后将展示最新冗余簇对比列表。
      </p>
      <p v-else-if="selectedTask?.status === 'FAILED'" class="placeholder-copy">
        任务 #{{ selectedTask.id }} 执行失败，未生成冗余簇对比结果，请重新发起查重扫描。
      </p>
      <DedupGroupListPanel
        v-else-if="selectedTask?.status === 'COMPLETED'"
        ref="groupPanelRef"
        :task-id="selectedTask.id"
        :sources="sources"
        :scanning="hasRunningTask || startingScan"
        @clean-busy-change="handleCleanBusyChange"
        @open-recycle-tab="handleOpenRecycleTab"
      />
      <p v-else class="placeholder-copy">
        完成一次跨源查重扫描后，可在此对比冗余副本、在线预览并安全移入虚拟回收站。
      </p>
    </el-card>
  </section>
</template>

<style scoped>
.header-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.section-title {
  margin: 0;
  font-size: 1rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.placeholder-copy {
  margin: 0;
  color: var(--mcd-text-secondary);
  font-size: 0.9rem;
  line-height: 1.6;
}
</style>
