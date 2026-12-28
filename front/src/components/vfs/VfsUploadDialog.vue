<script setup lang="ts">
import {computed, onBeforeUnmount, ref, watch} from 'vue'
import {Close, Delete, RefreshRight, UploadFilled} from '@element-plus/icons-vue'
import {listSources, type StorageSourceResponse} from '@/api/sources'
import {uploadVfsFile, type VfsUploadResponse} from '@/api/vfs'
import {
  HEALTH_STATUS_META,
  formatBytes,
  getStorageTypeShortLabel
} from '@/utils/storageSource'
import {
  DEFAULT_UPLOAD_CONCURRENCY,
  MAX_UPLOAD_FILE_SIZE_BYTES,
  computeUploadProgress,
  createUploadQueueItem,
  filterUploadableSources,
  formatSourceOptionHint,
  isUploadAbortError,
  summarizeUploadQueue,
  type UploadQueueItem,
  type UploadRoutingMode
} from '@/utils/vfsUpload'

const props = defineProps<{
  modelValue: boolean
  parentId: number
  currentPath: string
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  uploaded: [result: VfsUploadResponse]
}>()

const fileInputRef = ref<HTMLInputElement | null>(null)
const sources = ref<StorageSourceResponse[]>([])
const loadingSources = ref(false)
const sourceLoadError = ref('')

const routingMode = ref<UploadRoutingMode>('auto')
const selectedSourceId = ref<number | null>(null)
const queue = ref<UploadQueueItem[]>([])
const isDragOver = ref(false)

let sourceLoadSeq = 0
let uidSeq = 0
let activeUploads = 0
let targetParentSnapshot = 0
let sessionModeSnapshot: UploadRoutingMode = 'auto'
let sessionSourceIdSnapshot: number | null = null
const abortControllers = new Map<string, AbortController>()

const autoSources = computed(() => filterUploadableSources(sources.value, 'auto'))
const manualSources = computed(() => filterUploadableSources(sources.value, 'manual'))
const summary = computed(() => summarizeUploadQueue(queue.value))

const canStartUpload = computed(() => {
  if (summary.value.pending === 0) return false
  if (routingMode.value === 'auto') {
    return autoSources.value.length > 0
  }
  return selectedSourceId.value !== null && manualSources.value.some((s) => s.id === selectedSourceId.value)
})

const progressBarState = (item: UploadQueueItem): string => {
  if (item.status === 'success') return 'is-success'
  if (item.status === 'error') return 'is-error'
  if (item.status === 'canceled') return 'is-canceled'
  return 'is-active'
}

watch(
  () => props.modelValue,
  (visible) => {
    if (!visible) return
    routingMode.value = 'auto'
    selectedSourceId.value = null
    queue.value = []
    isDragOver.value = false
    sourceLoadError.value = ''
    void loadCandidateSources()
  }
)

watch(routingMode, (mode) => {
  if (mode === 'manual' && selectedSourceId.value === null && manualSources.value.length > 0) {
    selectedSourceId.value = manualSources.value[0].id
  }
})

async function loadCandidateSources() {
  const seq = ++sourceLoadSeq
  loadingSources.value = true
  sourceLoadError.value = ''
  try {
    const items = await listSources()
    if (seq !== sourceLoadSeq) return
    sources.value = items
    if (
      selectedSourceId.value !== null &&
      !filterUploadableSources(items, 'manual').some((s) => s.id === selectedSourceId.value)
    ) {
      selectedSourceId.value = null
    }
  } catch (err) {
    if (seq !== sourceLoadSeq) return
    sourceLoadError.value = err instanceof Error ? err.message : '加载存储源列表失败'
  } finally {
    if (seq === sourceLoadSeq) {
      loadingSources.value = false
    }
  }
}

function enqueueFiles(files: FileList | File[]) {
  const list = Array.from(files)
  if (list.length === 0) return
  for (const file of list) {
    const uid = `upload-${++uidSeq}`
    queue.value.push(createUploadQueueItem(file, uid))
  }
}

function triggerFilePicker() {
  fileInputRef.value?.click()
}

function handleFileInputChange(event: Event) {
  const input = event.target as HTMLInputElement
  if (input.files && input.files.length > 0) {
    enqueueFiles(input.files)
  }
  input.value = ''
}

function handleDragEnter(event: DragEvent) {
  event.preventDefault()
  isDragOver.value = true
}

function handleDragOver(event: DragEvent) {
  event.preventDefault()
  if (event.dataTransfer) {
    event.dataTransfer.dropEffect = 'copy'
  }
  isDragOver.value = true
}

function handleDragLeave(event: DragEvent) {
  const currentTarget = event.currentTarget as HTMLElement | null
  const related = event.relatedTarget as Node | null
  if (!currentTarget || !related || !currentTarget.contains(related)) {
    isDragOver.value = false
  }
}

function handleDrop(event: DragEvent) {
  event.preventDefault()
  isDragOver.value = false
  if (event.dataTransfer?.files && event.dataTransfer.files.length > 0) {
    enqueueFiles(event.dataTransfer.files)
  }
}

function startPendingUploads() {
  if (!canStartUpload.value) return
  targetParentSnapshot = props.parentId
  sessionModeSnapshot = routingMode.value
  sessionSourceIdSnapshot = routingMode.value === 'manual' ? selectedSourceId.value : null
  pumpQueue()
}

function pumpQueue() {
  while (activeUploads < DEFAULT_UPLOAD_CONCURRENCY) {
    const nextItem = queue.value.find((item) => item.status === 'pending')
    if (!nextItem) {
      return
    }
    void runSingleUpload(nextItem)
  }
}

async function runSingleUpload(item: UploadQueueItem) {
  const controller = new AbortController()
  abortControllers.set(item.uid, controller)
  activeUploads++
  item.status = 'uploading'
  item.progress = item.fileSize === 0 ? 100 : 0
  item.loadedBytes = 0
  item.errorMessage = null

  try {
    const response = await uploadVfsFile(item.file, {
      parentId: targetParentSnapshot,
      storageSourceId: sessionModeSnapshot === 'manual' ? sessionSourceIdSnapshot : null,
      signal: controller.signal,
      onUploadProgress: (progressEvent) => {
        if (controller.signal.aborted) return
        item.loadedBytes = progressEvent.loaded
        item.progress = computeUploadProgress(
          progressEvent.loaded,
          progressEvent.total,
          item.fileSize
        )
      }
    })
    item.status = 'success'
    item.progress = 100
    item.loadedBytes = item.fileSize
    item.result = response
    emit('uploaded', response)
  } catch (err) {
    if (controller.signal.aborted || isUploadAbortError(err)) {
      item.status = 'canceled'
      item.errorMessage = '已取消上传'
    } else {
      item.status = 'error'
      item.errorMessage = err instanceof Error ? err.message : '上传失败，请重试'
    }
  } finally {
    abortControllers.delete(item.uid)
    activeUploads = Math.max(0, activeUploads - 1)
    pumpQueue()
  }
}

function cancelItem(item: UploadQueueItem) {
  if (item.status === 'uploading') {
    abortControllers.get(item.uid)?.abort()
    return
  }
  if (item.status === 'pending') {
    item.status = 'canceled'
    item.errorMessage = '已取消上传'
  }
}

function cancelAllActive() {
  for (const item of queue.value) {
    if (item.status === 'pending') {
      item.status = 'canceled'
      item.errorMessage = '已取消上传'
    }
  }
  for (const controller of abortControllers.values()) {
    controller.abort()
  }
}

function retryItem(item: UploadQueueItem) {
  if (item.status !== 'error' && item.status !== 'canceled') return
  item.status = 'pending'
  item.progress = 0
  item.loadedBytes = 0
  item.errorMessage = null
  item.result = null
  startPendingUploads()
}

function retryAllFailed() {
  let resetCount = 0
  for (const item of queue.value) {
    if (item.status === 'error' || item.status === 'canceled') {
      item.status = 'pending'
      item.progress = 0
      item.loadedBytes = 0
      item.errorMessage = null
      item.result = null
      resetCount++
    }
  }
  if (resetCount > 0) {
    startPendingUploads()
  }
}

function removeItem(uid: string) {
  const index = queue.value.findIndex((item) => item.uid === uid)
  if (index < 0) return
  if (queue.value[index].status === 'uploading') return
  queue.value.splice(index, 1)
}

function clearCompleted() {
  queue.value = queue.value.filter((item) => item.status !== 'success')
}

function handleVisibleChange(nextVisible: boolean) {
  if (!nextVisible && summary.value.hasActive) {
    return
  }
  emit('update:modelValue', nextVisible)
}

function handleClose() {
  if (summary.value.hasActive) {
    return
  }
  emit('update:modelValue', false)
}

onBeforeUnmount(() => {
  for (const controller of abortControllers.values()) {
    controller.abort()
  }
  abortControllers.clear()
})
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="上传文件"
    width="min(680px, 95vw)"
    destroy-on-close
    :close-on-click-modal="!summary.hasActive"
    :close-on-press-escape="!summary.hasActive"
    :show-close="!summary.hasActive"
    @update:model-value="handleVisibleChange"
  >
    <p class="target-path-bar">
      上传目录：<code>{{ currentPath }}</code>
    </p>

    <fieldset class="routing-fieldset" :disabled="summary.hasActive">
      <legend class="routing-legend">写入存储源策略</legend>
      <el-radio-group v-model="routingMode">
        <el-radio value="auto">智能自动路由</el-radio>
        <el-radio value="manual">手动指定存储源</el-radio>
      </el-radio-group>

      <div v-if="loadingSources" class="routing-hint">正在加载可用存储源…</div>
      <el-alert
        v-else-if="sourceLoadError"
        type="error"
        role="alert"
        :title="sourceLoadError"
        :closable="false"
        show-icon
        class="inline-alert"
      >
        <el-button native-type="button" size="small" @click="loadCandidateSources">
          重试
        </el-button>
      </el-alert>

      <template v-else-if="routingMode === 'auto'">
        <p v-if="autoSources.length > 0" class="routing-hint">
          当前有 <strong>{{ autoSources.length }}</strong> 个 <code>ONLINE</code> 存储源参与容量、权重与延迟综合评分自动选盘。
        </p>
        <el-alert
          v-else
          type="warning"
          role="alert"
          title="当前没有处于 ONLINE 状态的存储源，请先前往存储源页完成探活，或切换为手动指定降级节点。"
          :closable="false"
          show-icon
          class="inline-alert"
        />
      </template>

      <div v-else class="manual-source-picker">
        <el-select
          v-if="manualSources.length > 0"
          v-model="selectedSourceId"
          placeholder="请选择可写入存储源（ONLINE / DEGRADED）"
          aria-label="选择目标存储源"
          style="inline-size: 100%"
        >
          <el-option
            v-for="source in manualSources"
            :key="source.id"
            :value="source.id"
            :label="`${source.name} (${getStorageTypeShortLabel(source.sourceType)})`"
          >
            <div class="source-option-row">
              <div class="source-option-main">
                <span>{{ source.name }}</span>
                <el-tag
                  size="small"
                  effect="light"
                  :type="HEALTH_STATUS_META[source.healthStatus].tagType"
                >
                  {{ HEALTH_STATUS_META[source.healthStatus].label }}
                </el-tag>
              </div>
              <span class="source-option-hint">{{ formatSourceOptionHint(source) }}</span>
            </div>
          </el-option>
        </el-select>
        <el-alert
          v-else
          type="warning"
          role="alert"
          title="暂无处于 ONLINE 或 DEGRADED 状态的可写入存储源（OFFLINE / DISABLED / UNVERIFIED 已自动排除）。"
          :closable="false"
          show-icon
        />
      </div>
    </fieldset>

    <div
      class="drop-zone"
      :class="{'is-drag-over': isDragOver}"
      @dragenter="handleDragEnter"
      @dragover="handleDragOver"
      @dragleave="handleDragLeave"
      @drop="handleDrop"
    >
      <input
        ref="fileInputRef"
        type="file"
        multiple
        class="visually-hidden"
        aria-label="选择待上传文件"
        @change="handleFileInputChange"
      />
      <el-icon class="drop-icon" aria-hidden="true"><UploadFilled /></el-icon>
      <div class="drop-title">将文件拖拽到此处，或</div>
      <el-button type="primary" plain native-type="button" @click="triggerFilePicker">
        选择文件
      </el-button>
      <p class="drop-hint">
        支持多文件并发上传（并发上限 {{ DEFAULT_UPLOAD_CONCURRENCY }}）、合法 0 字节文件，单文件上限 {{ formatBytes(MAX_UPLOAD_FILE_SIZE_BYTES) }}。
      </p>
    </div>

    <div v-if="queue.length > 0" class="queue-section">
      <div class="queue-header">
        <div class="queue-summary" role="status" aria-live="polite">
          共 {{ summary.total }} 项 · 成功 {{ summary.success }} · 失败 {{ summary.error }}
          <template v-if="summary.canceled > 0"> · 已取消 {{ summary.canceled }}</template>
          <template v-if="summary.hasActive"> · 总进度 {{ summary.overallProgress }}%</template>
        </div>
        <div class="queue-bulk-actions">
          <el-button
            v-if="summary.hasRetryable"
            link
            type="primary"
            native-type="button"
            :icon="RefreshRight"
            @click="retryAllFailed"
          >
            重试失败
          </el-button>
          <el-button
            v-if="summary.success > 0"
            link
            native-type="button"
            @click="clearCompleted"
          >
            清空已完成
          </el-button>
          <el-button
            v-if="summary.hasActive"
            link
            type="danger"
            native-type="button"
            @click="cancelAllActive"
          >
            全部取消
          </el-button>
        </div>
      </div>

      <ul class="queue-list">
        <li v-for="item in queue" :key="item.uid" class="queue-item">
          <div class="item-top">
            <span class="item-name" :title="item.fileName">{{ item.fileName }}</span>
            <span class="item-size">{{ formatBytes(item.fileSize) }}</span>
            <div class="item-actions">
              <el-button
                v-if="item.status === 'uploading' || item.status === 'pending'"
                link
                type="danger"
                native-type="button"
                :icon="Close"
                :aria-label="`取消 ${item.fileName}`"
                @click="cancelItem(item)"
              >
                取消
              </el-button>
              <el-button
                v-if="item.status === 'error' || item.status === 'canceled'"
                link
                type="primary"
                native-type="button"
                :icon="RefreshRight"
                :aria-label="`重试 ${item.fileName}`"
                @click="retryItem(item)"
              >
                重试
              </el-button>
              <el-button
                v-if="item.status !== 'uploading'"
                link
                native-type="button"
                :icon="Delete"
                :aria-label="`移除 ${item.fileName}`"
                @click="removeItem(item.uid)"
              >
                移除
              </el-button>
            </div>
          </div>

          <div class="item-progress-row">
            <progress
              class="upload-progress"
              :class="progressBarState(item)"
              max="100"
              :value="item.progress"
              :aria-label="`${item.fileName} 上传进度`"
            ></progress>
            <span class="item-percent">{{ item.progress }}%</span>
          </div>

          <div v-if="item.status === 'success' && item.result" class="item-result">
            <el-tag size="small" type="success" effect="light">已完成</el-tag>
            <span>
              已写入 <strong>{{ item.result.node.storageSourceName || '--' }}</strong>
              <template v-if="item.result.node.storageSourceType">
                ({{ getStorageTypeShortLabel(item.result.node.storageSourceType) }})
              </template>
            </span>
            <span class="route-meta">
              {{ item.result.autoRouted ? '智能路由' : '手动指定' }} · 评分 {{ item.result.routeScore.toFixed(3) }}
            </span>
          </div>
          <div v-else-if="item.status === 'error' && item.errorMessage" class="item-error" role="alert">
            {{ item.errorMessage }}
          </div>
          <div v-else-if="item.status === 'canceled'" class="item-muted">
            已取消上传
          </div>
          <div v-else-if="item.status === 'uploading'" class="item-muted">
            正在流式传输并计算双哈希…
          </div>
          <div v-else class="item-muted">
            等待上传
          </div>
        </li>
      </ul>
    </div>

    <template #footer>
      <div class="dialog-footer">
        <el-button native-type="button" :disabled="summary.hasActive" @click="handleClose">
          关闭
        </el-button>
        <el-button
          type="primary"
          native-type="button"
          :disabled="!canStartUpload"
          @click="startPendingUploads"
        >
          {{ summary.hasActive ? '上传进行中…' : `开始上传 (${summary.pending})` }}
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.target-path-bar {
  margin: 0 0 12px;
  font-size: 0.86rem;
  color: var(--mcd-text-secondary);
  word-break: break-all;
}

.routing-fieldset {
  margin: 0 0 14px;
  padding: 12px 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.routing-legend {
  padding-inline: 6px;
  font-size: 0.84rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.routing-hint {
  margin: 8px 0 0;
  font-size: 0.8rem;
  color: var(--mcd-text-secondary);
  line-height: 1.45;
}

.inline-alert {
  margin-block-start: 8px;
}

.manual-source-picker {
  margin-block-start: 10px;
}

.source-option-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-block: 2px;
}

.source-option-main {
  display: flex;
  align-items: center;
  gap: 6px;
}

.source-option-hint {
  font-size: 0.74rem;
  color: var(--mcd-text-muted);
}

.drop-zone {
  padding: 24px 16px;
  border: 2px dashed var(--mcd-border);
  border-radius: 10px;
  background-color: var(--mcd-bg-surface);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  text-align: center;
  transition: border-color 0.2s, background-color 0.2s;
}

.drop-zone.is-drag-over {
  border-color: var(--mcd-accent);
  background-color: var(--mcd-accent-soft);
}

.drop-icon {
  font-size: 2rem;
  color: var(--mcd-accent);
}

.drop-title {
  font-size: 0.9rem;
  color: var(--mcd-text-secondary);
}

.drop-hint {
  margin: 4px 0 0;
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
}

.queue-section {
  margin-block-start: 16px;
}

.queue-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-block-end: 8px;
}

.queue-summary {
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.queue-bulk-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.queue-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: grid;
  gap: 8px;
  max-block-size: 260px;
  overflow-y: auto;
}

.queue-item {
  padding: 10px 12px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-surface);
  display: grid;
  gap: 6px;
}

.item-top {
  display: flex;
  align-items: center;
  gap: 8px;
  min-inline-size: 0;
}

.item-name {
  flex: 1;
  min-inline-size: 0;
  font-size: 0.86rem;
  font-weight: 500;
  color: var(--mcd-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.item-size {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
  white-space: nowrap;
}

.item-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.item-progress-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.upload-progress {
  --progress-bar-fill: var(--mcd-accent);
  --progress-bar-track: #e5e7eb;
  --progress-bar-radius: 999px;
  flex: 1;
  inline-size: 100%;
  block-size: 7px;
  appearance: none;
  border: 0 solid;
  border-radius: var(--progress-bar-radius);
  background: var(--progress-bar-track);
  overflow: clip;
}

.upload-progress.is-success {
  --progress-bar-fill: #16a34a;
}

.upload-progress.is-error {
  --progress-bar-fill: #dc2626;
}

.upload-progress.is-canceled {
  --progress-bar-fill: #9ca3af;
}

.upload-progress::-webkit-progress-bar {
  background: transparent;
}

.upload-progress::-webkit-progress-value {
  background: var(--progress-bar-fill);
  border-radius: var(--progress-bar-radius);
  transition: inline-size 0.25s;
}

.upload-progress::-moz-progress-bar {
  background: var(--progress-bar-fill);
  border-radius: var(--progress-bar-radius);
  transition: inline-size 0.25s;
}

.item-percent {
  inline-size: 36px;
  text-align: end;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.76rem;
  color: var(--mcd-text-secondary);
}

.item-result {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 0.78rem;
  color: var(--mcd-text-secondary);
}

.route-meta {
  color: var(--mcd-text-muted);
}

.item-error {
  font-size: 0.78rem;
  color: #dc2626;
}

.item-muted {
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
