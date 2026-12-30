<script setup lang="ts">
import {computed} from 'vue'
import {Refresh, Search} from '@element-plus/icons-vue'
import type {DedupTaskResponse} from '@/api/dedup'
import type {StorageSourceResponse} from '@/api/sources'
import {
  computeDedupFunnelMetrics,
  formatDedupDuration,
  formatDedupTaskScopeLabel,
  getDedupTaskStatusMeta
} from '@/utils/dedup'
import {
  formatBytes,
  formatDateTime,
  getHealthStatusMeta,
  getStorageTypeShortLabel
} from '@/utils/storageSource'

const ALL_SCOPE_VALUE = 'ALL'

const props = withDefaults(
  defineProps<{
    task: DedupTaskResponse | null
    tasks: DedupTaskResponse[]
    sources: StorageSourceResponse[]
    selectedScopeSourceId: number | null
    selectedTaskId: number | null
    hasRunningTask: boolean
    startingScan: boolean
    mutationBusy?: boolean
    loadingTasks: boolean
    sourcesLoadError?: string
    pollError?: string
  }>(),
  {
    mutationBusy: false,
    sourcesLoadError: '',
    pollError: ''
  }
)

const emit = defineEmits<{
  'update:selectedScopeSourceId': [sourceId: number | null]
  'update:selectedTaskId': [taskId: number]
  'start-scan': []
  refresh: []
}>()

const metrics = computed(() => computeDedupFunnelMetrics(props.task))
const taskStatusMeta = computed(() => getDedupTaskStatusMeta(props.task?.status))
const isRunning = computed(() => props.task?.status === 'RUNNING')
const scopeSelectValue = computed<string | number>(() =>
  props.selectedScopeSourceId == null ? ALL_SCOPE_VALUE : props.selectedScopeSourceId
)
const scanDisabled = computed(
  () =>
    props.hasRunningTask ||
    props.startingScan ||
    props.mutationBusy ||
    (props.loadingTasks && props.tasks.length === 0)
)
const controlsLocked = computed(() => props.mutationBusy || props.startingScan)

function formatSourceOptionLabel(source: StorageSourceResponse): string {
  const typeLabel = getStorageTypeShortLabel(source.sourceType)
  const healthLabel = getHealthStatusMeta(source.healthStatus).label
  return `${source.name}（${typeLabel} · ${healthLabel}）`
}

function formatTaskOptionLabel(item: DedupTaskResponse): string {
  const scope = formatDedupTaskScopeLabel(item)
  const status = getDedupTaskStatusMeta(item.status).label
  return `#${item.id} · ${scope} · ${status} · ${formatDateTime(item.startedAt)}`
}

function handleScopeChange(value: string | number) {
  if (value === ALL_SCOPE_VALUE || value === '') {
    emit('update:selectedScopeSourceId', null)
    return
  }
  const parsed = Number(value)
  emit('update:selectedScopeSourceId', Number.isFinite(parsed) && parsed > 0 ? parsed : null)
}

function handleTaskChange(value: string | number) {
  const parsed = Number(value)
  if (Number.isFinite(parsed) && parsed > 0) {
    emit('update:selectedTaskId', parsed)
  }
}
</script>

<template>
  <el-card shadow="never" class="funnel-card">
    <template #header>
      <div class="funnel-header">
        <div class="funnel-title-group">
          <h2 class="section-title">三级漏斗查重控制台</h2>
          <el-tag v-if="task" size="small" effect="light" :type="taskStatusMeta.tagType">
            {{ taskStatusMeta.label }}
          </el-tag>
        </div>

        <div class="funnel-controls">
          <el-select
            :model-value="scopeSelectValue"
            aria-label="选择查重扫描范围"
            class="scope-select"
            :disabled="scanDisabled"
            @update:model-value="handleScopeChange"
          >
            <el-option :value="ALL_SCOPE_VALUE" label="全库跨源扫描" />
            <el-option
              v-for="source in sources"
              :key="source.id"
              :value="source.id"
              :label="formatSourceOptionLabel(source)"
              :disabled="source.healthStatus === 'DISABLED'"
            />
          </el-select>

          <el-button
            type="primary"
            native-type="button"
            :icon="Search"
            :loading="startingScan"
            :disabled="scanDisabled"
            @click="emit('start-scan')"
          >
            {{ hasRunningTask ? '扫描执行中…' : '开始精确查重' }}
          </el-button>

          <el-select
            :model-value="selectedTaskId ?? undefined"
            aria-label="切换历史查重任务"
            placeholder="暂无历史任务"
            class="task-select"
            :disabled="loadingTasks || tasks.length === 0 || controlsLocked"
            @update:model-value="handleTaskChange"
          >
            <el-option
              v-for="item in tasks"
              :key="item.id"
              :value="item.id"
              :label="formatTaskOptionLabel(item)"
            />
          </el-select>

          <el-button
            native-type="button"
            :icon="Refresh"
            :loading="loadingTasks"
            :disabled="controlsLocked"
            @click="emit('refresh')"
          >
            刷新状态
          </el-button>
        </div>
      </div>
    </template>

    <div class="funnel-body">
      <el-alert
        v-if="sourcesLoadError"
        type="warning"
        :title="`存储源列表加载失败：${sourcesLoadError}，暂仅支持全库跨源扫描`"
        :closable="false"
        show-icon
      />

      <el-alert
        v-if="pollError"
        type="warning"
        role="alert"
        :title="`任务状态轮询异常：${pollError}`"
        :closable="false"
        show-icon
      />

      <div v-if="task?.status === 'RUNNING'" class="running-banner">
        <div class="running-copy">
          <strong>任务 #{{ task.id }} 正在执行三级漏斗查重</strong>
          <span class="running-stats">
            范围：{{ formatDedupTaskScopeLabel(task) }} ·
            {{ metrics.l1Completed ? `已扫描 ${metrics.scannedFiles}` : '正在扫描活跃文件…' }} ·
            {{ metrics.l1Completed ? `L1 候选 ${metrics.l1Candidates}` : 'L1 初筛中…' }} ·
            {{ metrics.l2Completed ? `L2 候选 ${metrics.l2Candidates}` : 'L2 计算中…' }}
          </span>
        </div>
        <progress class="scan-progress" aria-label="跨源查重扫描进行中" />
      </div>

      <el-alert
        v-if="task?.status === 'COMPLETED' && task.errorMessage"
        type="warning"
        title="本次扫描已完成，但存在部分跳过或降级告警"
        :description="task.errorMessage"
        :closable="false"
        show-icon
      />

      <el-alert
        v-if="task?.status === 'FAILED'"
        type="error"
        role="alert"
        :title="`查重任务 #${task.id} 执行失败`"
        :description="task.errorMessage || '扫描过程中发生异常，请稍后重试'"
        :closable="false"
        show-icon
      />

      <el-empty
        v-if="!task"
        description="尚无查重任务记录，请选择扫描范围后点击「开始精确查重」。"
      />

      <template v-else>
        <div class="task-meta-line">
          <span>任务 #{{ task.id }}</span>
          <span>范围：{{ formatDedupTaskScopeLabel(task) }}</span>
          <span>开始时间：{{ formatDateTime(task.startedAt) }}</span>
          <span>耗时：{{ formatDedupDuration(task.durationMs) }}</span>
        </div>

        <div class="kpi-strip">
          <div class="kpi-tile">
            <div class="kpi-label">扫描活跃文件</div>
            <div class="kpi-value">{{ metrics.l1Completed ? metrics.scannedFiles : '--' }}</div>
            <div class="kpi-hint">仅含 ACTIVE 且体积 &gt; 0</div>
          </div>
          <div class="kpi-tile">
            <div class="kpi-label">命中冗余簇</div>
            <div class="kpi-value">{{ metrics.l3Completed ? metrics.duplicateGroups : '--' }}</div>
            <div class="kpi-hint">
              {{
                metrics.l3Completed
                  ? '全量 SHA-256 精确核验'
                  : isRunning
                    ? '等待 L3 精确核验完成'
                    : '任务未完成，无统计结果'
              }}
            </div>
          </div>
          <div class="kpi-tile">
            <div class="kpi-label">预计可释放空间</div>
            <div class="kpi-value">
              {{ metrics.l3Completed ? formatBytes(metrics.reclaimableBytes) : '--' }}
            </div>
            <div class="kpi-hint">按物理对象去重核算</div>
          </div>
          <div class="kpi-tile">
            <div class="kpi-label">L3 前总过滤率</div>
            <div class="kpi-value">
              {{ metrics.l2Completed ? `${metrics.overallPreL3FilterRate}%` : '--' }}
            </div>
            <div class="kpi-hint">
              {{
                metrics.l2Completed
                  ? '已跳过对应全量哈希 I/O'
                  : isRunning
                    ? '等待 L2 分段快哈希完成'
                    : 'L2 阶段未完成'
              }}
            </div>
          </div>
        </div>

        <ol class="funnel-stage-list">
          <li class="stage-card">
            <div class="stage-head">
              <span class="stage-badge">L1</span>
              <h3 class="stage-title">文件大小初筛</h3>
            </div>
            <template v-if="metrics.l1Completed">
              <p class="stage-flow">{{ metrics.scannedFiles }} → {{ metrics.l1Candidates }} 个候选</p>
              <p class="stage-detail">
                已过滤 {{ metrics.l1FilteredCount }} 个唯一大小文件（过滤率 {{ metrics.l1FilterRate }}%）
              </p>
              <progress
                class="stage-progress"
                :value="metrics.l1RetentionPercent"
                max="100"
                :aria-label="`L1 候选保留比例 ${metrics.l1RetentionPercent}%`"
              />
            </template>
            <template v-else>
              <p class="stage-flow">{{ isRunning ? '正在扫描活跃文件…' : '阶段未完成' }}</p>
              <p class="stage-detail">
                {{ isRunning ? '等待 L1 文件大小初筛完成' : '任务在 L1 初筛完成前终止' }}
              </p>
              <progress
                v-if="isRunning"
                class="stage-progress"
                aria-label="L1 文件大小初筛进行中"
              />
            </template>
          </li>

          <li class="stage-card">
            <div class="stage-head">
              <span class="stage-badge">L2</span>
              <h3 class="stage-title">分段快哈希</h3>
            </div>
            <template v-if="metrics.l2Completed">
              <p class="stage-flow">{{ metrics.l1Candidates }} → {{ metrics.l2Candidates }} 个候选</p>
              <p class="stage-detail">
                已过滤 {{ metrics.l2FilteredCount }} 个首尾不一致文件（阶段过滤率 {{ metrics.l2FilterRate }}%）
              </p>
              <progress
                class="stage-progress"
                :value="metrics.l2RetentionPercent"
                max="100"
                :aria-label="`L2 候选占总量比例 ${metrics.l2RetentionPercent}%`"
              />
            </template>
            <template v-else>
              <p class="stage-flow">
                {{
                  metrics.l1Completed
                    ? `${metrics.l1Candidates} → ${isRunning ? '计算中…' : '--'}`
                    : isRunning
                      ? '等待 L1 完成…'
                      : '阶段未完成'
                }}
              </p>
              <p class="stage-detail">
                {{ isRunning ? '正在计算分段快哈希，过滤率待生成' : 'L2 阶段未完成，暂无过滤率' }}
              </p>
              <progress
                v-if="isRunning && metrics.l1Completed"
                class="stage-progress"
                aria-label="L2 分段快哈希计算中"
              />
            </template>
          </li>

          <li class="stage-card is-final">
            <div class="stage-head">
              <span class="stage-badge is-success">L3</span>
              <h3 class="stage-title">SHA-256 精确核验</h3>
            </div>
            <template v-if="metrics.l3Completed">
              <p class="stage-flow">{{ metrics.duplicateGroups }} 组精确冗余簇</p>
              <p class="stage-detail">
                总计减少 {{ metrics.overallPreL3FilterRate }}% 文件全量读取，可释放 {{ formatBytes(metrics.reclaimableBytes) }}
              </p>
            </template>
            <template v-else>
              <p class="stage-flow">
                {{
                  isRunning
                    ? metrics.l2Completed
                      ? '全量 SHA-256 核验中…'
                      : '等待 L2 完成…'
                    : '阶段未完成'
                }}
              </p>
              <p class="stage-detail">
                {{
                  isRunning
                    ? metrics.l2Completed
                      ? `L3 前已过滤 ${metrics.overallPreL3FilterRate}% 文件，正在精确核验`
                      : '待前序漏斗完成后统计精确冗余簇'
                    : '任务异常中断，未生成冗余簇结果'
                }}
              </p>
            </template>
          </li>
        </ol>
      </template>
    </div>
  </el-card>
</template>

<style scoped>
.funnel-header {
  display: flex;
  flex-wrap: wrap;
  align-items: safe center;
  justify-content: space-between;
  gap: 12px;
}

.funnel-title-group {
  display: flex;
  align-items: center;
  gap: 10px;
  min-inline-size: 0;
}

.section-title {
  margin: 0;
  font-size: 1rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.funnel-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.scope-select {
  inline-size: 230px;
}

.task-select {
  inline-size: 290px;
}

.funnel-body {
  display: grid;
  gap: 16px;
}

.running-banner {
  display: grid;
  gap: 10px;
  padding: 12px 14px;
  border: 1px solid #bfdbfe;
  border-radius: 8px;
  background-color: var(--mcd-accent-soft);
}

.running-copy {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  color: var(--mcd-text-primary);
  font-size: 0.9rem;
}

.running-stats {
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.task-meta-line {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 18px;
  font-size: 0.82rem;
  color: var(--mcd-text-muted);
}

.kpi-strip {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 12px;
}

.kpi-tile {
  padding: 12px 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
  min-inline-size: 0;
}

.funnel-stage-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 12px;
}

.stage-card {
  display: grid;
  gap: 8px;
  align-content: start;
  padding: 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-surface);
  min-inline-size: 0;
}

.stage-card.is-final {
  border-color: #bbf7d0;
  background-color: #f0fdf4;
}

.stage-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.stage-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding-inline: 8px;
  block-size: 22px;
  border-radius: 999px;
  font-size: 0.75rem;
  font-weight: 700;
  color: var(--mcd-accent);
  background-color: var(--mcd-accent-soft);
}

.stage-badge.is-success {
  color: #15803d;
  background-color: #dcfce7;
}

.stage-title {
  margin: 0;
  font-size: 0.92rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.stage-flow {
  margin: 0;
  font-size: 1rem;
  font-weight: 650;
  color: var(--mcd-text-primary);
}

.stage-detail {
  margin: 0;
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
  line-height: 1.5;
}

progress.scan-progress,
progress.stage-progress {
  appearance: none;
  border: 0 solid;
  overflow: clip;
  inline-size: 100%;
  block-size: 8px;
  border-radius: 1e5px;
  background: #e5e7eb;
  container-type: inline-size;
  --progress-bar-fill: var(--mcd-accent);
  --progress-bar-indeterminate-size: 32%;
  --progress-bar-indeterminate-animation-duration: 1.5s;
}

@media (prefers-reduced-motion: reduce) {
  progress.scan-progress {
    --progress-bar-indeterminate-animation-duration: 10s;
  }
}

progress.scan-progress:indeterminate {
  --progress-bar-animation: dedup-scan-indeterminate var(--progress-bar-indeterminate-animation-duration) infinite linear;
}

progress.scan-progress::-webkit-progress-bar,
progress.stage-progress::-webkit-progress-bar {
  background: transparent;
}

progress.scan-progress::-webkit-progress-value {
  background: var(--progress-bar-fill);
  border-radius: 1e5px;
  animation: var(--progress-bar-animation, revert-rule);
}

progress.stage-progress::-webkit-progress-value {
  background: var(--progress-bar-fill);
  border-radius: 1e5px;
  transition: inline-size 0.3s;
}

progress.scan-progress::-moz-progress-bar {
  background: var(--progress-bar-fill);
  border-radius: 1e5px;
  animation: var(--progress-bar-animation, revert-rule);
}

progress.stage-progress::-moz-progress-bar {
  background: var(--progress-bar-fill);
  border-radius: 1e5px;
  transition: inline-size 0.3s;
}

@keyframes dedup-scan-indeterminate {
  from,
  to {
    inline-size: var(--progress-bar-indeterminate-size);
    margin-right: auto;
  }
  from {
    translate: -100%;
  }
  to {
    translate: 100cqi;
  }
}
</style>
