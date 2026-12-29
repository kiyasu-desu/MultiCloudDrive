<script setup lang="ts">
import {computed, onBeforeUnmount, ref, watch} from 'vue'
import {
  Check,
  CopyDocument,
  Download,
  TopRight,
  ZoomIn,
  ZoomOut
} from '@element-plus/icons-vue'
import {buildVfsPreviewUrl, type VfsNodeResponse} from '@/api/vfs'
import {
  HEALTH_STATUS_META,
  formatBytes,
  getStorageTypeShortLabel
} from '@/utils/storageSource'
import {triggerFileDownload} from '@/utils/vfs'
import {
  TEXT_PREVIEW_MAX_BYTES,
  fetchTextPreview,
  isSafeSourceDowngradedType,
  resolvePreviewKind,
  type TextPreviewPayload,
  type VfsPreviewKind
} from '@/utils/vfsPreview'

const props = defineProps<{
  modelValue: boolean
  node: VfsNodeResponse | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()

const videoRef = ref<HTMLVideoElement | null>(null)
const audioRef = ref<HTMLAudioElement | null>(null)

const imageActualSize = ref(false)
const mediaError = ref('')

const textLoading = ref(false)
const textError = ref('')
const textPayload = ref<TextPreviewPayload | null>(null)

const copyState = ref<'idle' | 'copied' | 'failed'>('idle')
const copyAnnouncement = ref('')
let copyResetTimer: number | null = null
let lastCopyMessage = ''
let textAbortController: AbortController | null = null
let loadSeq = 0

const previewKind = computed<VfsPreviewKind>(() => {
  if (!props.node) return 'unsupported'
  return resolvePreviewKind(props.node)
})

const previewUrl = computed(() => {
  if (!props.node) return ''
  return buildVfsPreviewUrl(props.node.id)
})

const isSourceUnavailable = computed(() => {
  const status = props.node?.storageHealthStatus
  return status === 'DISABLED' || status === 'OFFLINE'
})

const sourceUnavailableMessage = computed(() => {
  const status = props.node?.storageHealthStatus
  if (status === 'DISABLED') {
    return '文件所属存储源已停用，请前往存储源页启用后再预览或下载。'
  }
  if (status === 'OFFLINE') {
    return '文件所属存储源当前离线不可达，请稍后重试或检查连通性。'
  }
  return ''
})

const isXssDowngraded = computed(() => {
  if (!props.node) return false
  return isSafeSourceDowngradedType(props.node)
})

const dialogTitle = computed(() => props.node?.name || '在线预览')

function teardownMediaElements() {
  for (const element of [videoRef.value, audioRef.value]) {
    if (!element) continue
    element.pause()
    element.removeAttribute('src')
    element.load()
  }
}

function abortTextRequest() {
  if (textAbortController) {
    textAbortController.abort()
    textAbortController = null
  }
}

function resetCopyFeedback() {
  if (copyResetTimer !== null) {
    window.clearTimeout(copyResetTimer)
    copyResetTimer = null
  }
  copyState.value = 'idle'
  copyAnnouncement.value = ''
}

function resetPreviewState() {
  abortTextRequest()
  teardownMediaElements()
  resetCopyFeedback()
  imageActualSize.value = false
  mediaError.value = ''
  textLoading.value = false
  textError.value = ''
  textPayload.value = null
}

async function loadTextContent(node: VfsNodeResponse) {
  const seq = ++loadSeq
  abortTextRequest()
  const controller = new AbortController()
  textAbortController = controller
  textLoading.value = true
  textError.value = ''
  textPayload.value = null
  try {
    const result = await fetchTextPreview(node.id, node.fileSize, controller.signal)
    if (seq !== loadSeq || controller.signal.aborted) return
    textPayload.value = result
  } catch (err) {
    if (controller.signal.aborted || seq !== loadSeq) return
    textError.value = err instanceof Error ? err.message : '加载文本预览失败，请重试'
  } finally {
    if (seq === loadSeq) {
      textLoading.value = false
    }
  }
}

watch(
  () => [props.modelValue, props.node?.id] as const,
  ([visible]) => {
    resetPreviewState()
    if (!visible || !props.node || isSourceUnavailable.value) {
      return
    }
    if (previewKind.value === 'text') {
      void loadTextContent(props.node)
    }
  }
)

function handleMediaLoadError() {
  mediaError.value = '流式预览加载失败，文件可能已缺失或存储源连接异常，可尝试直接下载排查。'
}

function handleOpenInNewTab() {
  if (!previewUrl.value || isSourceUnavailable.value) return
  window.open(previewUrl.value, '_blank', 'noopener,noreferrer')
}

function handleDownload() {
  if (!props.node || isSourceUnavailable.value) return
  triggerFileDownload(props.node.id, props.node.name)
}

async function handleCopyText() {
  const content = textPayload.value?.content
  if (content === undefined || content.length === 0) return
  if (copyResetTimer !== null) {
    window.clearTimeout(copyResetTimer)
    copyResetTimer = null
  }
  copyState.value = 'idle'
  copyAnnouncement.value = ''

  let ok = false
  try {
    await navigator.clipboard.writeText(content)
    ok = true
  } catch {
    ok = false
  }

  let message = ok ? '已复制' : '复制失败'
  if (message === lastCopyMessage) {
    message += '\u00A0'
  }
  lastCopyMessage = message
  copyState.value = ok ? 'copied' : 'failed'
  window.requestAnimationFrame(() => {
    copyAnnouncement.value = message
  })
  copyResetTimer = window.setTimeout(() => {
    copyState.value = 'idle'
    copyAnnouncement.value = ''
    copyResetTimer = null
  }, 2000)
}

function handleVisibleChange(nextVisible: boolean) {
  if (!nextVisible) {
    resetPreviewState()
  }
  emit('update:modelValue', nextVisible)
}

function handleClose() {
  resetPreviewState()
  emit('update:modelValue', false)
}

onBeforeUnmount(() => {
  resetPreviewState()
})
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="dialogTitle"
    width="min(960px, 95vw)"
    top="5vh"
    destroy-on-close
    @update:model-value="handleVisibleChange"
  >
    <div v-if="node" class="preview-meta-bar">
      <div class="meta-items">
        <span class="meta-item">
          大小：<code>{{ formatBytes(node.fileSize) }}</code>
        </span>
        <span v-if="node.mimeType" class="meta-item">
          类型：<code>{{ node.mimeType }}</code>
        </span>
        <span class="meta-item">
          存储源：<strong>{{ node.storageSourceName || '--' }}</strong>
          <el-tag v-if="node.storageSourceType" size="small" effect="plain" class="meta-tag">
            {{ getStorageTypeShortLabel(node.storageSourceType) }}
          </el-tag>
          <el-tag
            v-if="node.storageHealthStatus"
            size="small"
            effect="light"
            :type="HEALTH_STATUS_META[node.storageHealthStatus].tagType"
            class="meta-tag"
          >
            {{ HEALTH_STATUS_META[node.storageHealthStatus].label }}
          </el-tag>
        </span>
      </div>
      <div class="meta-actions">
        <el-button
          v-if="previewKind === 'image'"
          size="small"
          native-type="button"
          :icon="imageActualSize ? ZoomOut : ZoomIn"
          :disabled="isSourceUnavailable || Boolean(mediaError)"
          @click="imageActualSize = !imageActualSize"
        >
          {{ imageActualSize ? '适应窗口' : '原始尺寸' }}
        </el-button>
        <el-button
          size="small"
          native-type="button"
          :icon="TopRight"
          :disabled="isSourceUnavailable"
          @click="handleOpenInNewTab"
        >
          新标签页打开
        </el-button>
        <el-button
          size="small"
          type="primary"
          native-type="button"
          :icon="Download"
          :disabled="isSourceUnavailable"
          @click="handleDownload"
        >
          下载
        </el-button>
      </div>
    </div>

    <div v-if="!node" class="preview-empty">未选择待预览文件</div>

    <el-alert
      v-else-if="isSourceUnavailable"
      type="warning"
      role="alert"
      :title="sourceUnavailableMessage"
      :closable="false"
      show-icon
    />

    <div v-else class="preview-stage">
      <el-alert
        v-if="mediaError"
        type="error"
        role="alert"
        :title="mediaError"
        :closable="false"
        show-icon
      >
        <el-button size="small" type="primary" native-type="button" @click="handleDownload">
          直接下载排查
        </el-button>
      </el-alert>

      <div
        v-else-if="previewKind === 'image'"
        class="image-stage"
        :class="{'is-actual-size': imageActualSize}"
      >
        <img
          :src="previewUrl"
          :alt="`${node.name} 图片预览`"
          class="preview-image"
          @error="handleMediaLoadError"
        />
      </div>

      <div v-else-if="previewKind === 'pdf'" class="pdf-stage">
        <iframe
          :src="previewUrl"
          :title="`${node.name} PDF 在线预览`"
          class="preview-pdf-frame"
        ></iframe>
      </div>

      <div v-else-if="previewKind === 'video'" class="media-stage">
        <video
          ref="videoRef"
          :src="previewUrl"
          controls
          preload="metadata"
          class="preview-video"
          :aria-label="`${node.name} 视频预览`"
          @error="handleMediaLoadError"
        ></video>
        <p class="media-hint">支持基于 HTTP Range（206 Partial Content）的原生拖拽定位播放。</p>
      </div>

      <div v-else-if="previewKind === 'audio'" class="media-stage audio-stage">
        <div class="audio-title">{{ node.name }}</div>
        <audio
          ref="audioRef"
          :src="previewUrl"
          controls
          preload="metadata"
          class="preview-audio"
          :aria-label="`${node.name} 音频预览`"
          @error="handleMediaLoadError"
        ></audio>
        <p class="media-hint">支持基于 HTTP Range（206 Partial Content）的原生进度拖拽。</p>
      </div>

      <div v-else-if="previewKind === 'text'" class="text-stage">
        <el-alert
          v-if="isXssDowngraded"
          type="info"
          :closable="false"
          show-icon
          title="为防止脚本执行风险，HTML / XML / SVG 文件统一按纯文本源码安全预览。"
          class="text-notice"
        />
        <el-alert
          v-if="textPayload?.truncated"
          type="warning"
          :closable="false"
          show-icon
          :title="`文件较大，仅流式加载前 ${formatBytes(textPayload.loadedBytes)}（总计 ${formatBytes(textPayload.totalBytes)}），完整内容请下载查看。`"
          class="text-notice"
        />

        <div v-if="textLoading" class="text-loading" role="status">
          正在拉取前 {{ formatBytes(TEXT_PREVIEW_MAX_BYTES) }} 预览内容…
        </div>
        <el-alert
          v-else-if="textError"
          type="error"
          role="alert"
          :title="textError"
          :closable="false"
          show-icon
        >
          <el-button size="small" native-type="button" @click="loadTextContent(node)">
            重新加载
          </el-button>
        </el-alert>

        <div v-else-if="textPayload !== null" class="code-viewer">
          <div class="code-toolbar">
            <span class="code-stats">
              已加载 {{ formatBytes(textPayload.loadedBytes) }}
              <template v-if="textPayload.totalBytes !== null">
                / {{ formatBytes(textPayload.totalBytes) }}
              </template>
            </span>
            <span class="copy-control">
              <button
                type="button"
                class="copy-button"
                :data-copied="copyState === 'copied' ? '' : undefined"
                :data-failed="copyState === 'failed' ? '' : undefined"
                aria-label="复制预览文本内容"
                @click="handleCopyText"
              >
                <el-icon aria-hidden="true">
                  <Check v-if="copyState === 'copied'" />
                  <CopyDocument v-else />
                </el-icon>
                <span>{{ copyState === 'copied' ? '已复制' : copyState === 'failed' ? '重试复制' : '复制' }}</span>
              </button>
              <span
                class="copy-tip"
                :class="{'is-visible': copyAnnouncement.length > 0, 'is-failed': copyState === 'failed'}"
                role="status"
              >{{ copyAnnouncement }}</span>
            </span>
          </div>
          <pre tabindex="0" class="code-pre"><code>{{ textPayload.content || '（空文件）' }}</code></pre>
        </div>
      </div>

      <div v-else class="unsupported-stage">
        <p class="unsupported-title">暂不支持该文件类型的在线预览</p>
        <p class="unsupported-desc">
          {{ node.name }}（{{ formatBytes(node.fileSize) }}）可下载到本地应用查看。
        </p>
        <el-button type="primary" native-type="button" :icon="Download" @click="handleDownload">
          直接下载文件
        </el-button>
      </div>
    </div>

    <template #footer>
      <div class="dialog-footer">
        <el-button native-type="button" @click="handleClose">关闭</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.preview-meta-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 14px;
  margin-block-end: 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.meta-items {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.meta-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.meta-tag {
  margin-inline-start: 2px;
}

.meta-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.preview-empty {
  padding: 40px 16px;
  text-align: center;
  color: var(--mcd-text-muted);
}

.preview-stage {
  min-block-size: 220px;
}

.image-stage {
  display: flex;
  align-items: center;
  justify-content: center;
  max-block-size: 65dvh;
  overflow: auto;
  padding: 12px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: #f8fafc;
}

.image-stage.is-actual-size {
  align-items: flex-start;
  justify-content: flex-start;
}

.preview-image {
  display: block;
  max-inline-size: 100%;
  max-block-size: 60dvh;
  object-fit: contain;
}

.image-stage.is-actual-size .preview-image {
  max-inline-size: none;
  max-block-size: none;
}

.pdf-stage {
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  overflow: clip;
  background-color: #f8fafc;
}

.preview-pdf-frame {
  display: block;
  inline-size: 100%;
  block-size: 68dvh;
  border: 0;
}

.media-stage {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 16px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: #f8fafc;
}

.preview-video {
  inline-size: 100%;
  max-block-size: 62dvh;
  background-color: #0f172a;
  border-radius: 6px;
}

.audio-stage {
  padding-block: 36px;
}

.audio-title {
  font-size: 0.95rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
  word-break: break-all;
}

.preview-audio {
  inline-size: min(560px, 100%);
}

.media-hint {
  margin: 0;
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
}

.text-stage {
  display: grid;
  gap: 10px;
}

.text-notice {
  margin: 0;
}

.text-loading {
  padding: 32px 16px;
  text-align: center;
  color: var(--mcd-text-muted);
  font-size: 0.88rem;
}

.code-viewer {
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  overflow: clip;
  background-color: #0f172a;
}

.code-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  background-color: #1e293b;
  border-block-end: 1px solid #334155;
}

.code-stats {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.76rem;
  color: #cbd5e1;
}

.copy-control {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.copy-button {
  min-inline-size: 24px;
  min-block-size: 26px;
  padding-inline: 10px;
  border: 1px solid #475569;
  border-radius: 6px;
  background-color: #334155;
  color: #f8fafc;
  font-size: 0.78rem;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.copy-button:hover {
  background-color: #475569;
}

.copy-button[data-copied] {
  border-color: #22c55e;
  color: #bbf7d0;
}

.copy-button[data-failed] {
  border-color: #ef4444;
  color: #fecaca;
}

.copy-button:focus-visible {
  outline: 2px solid #93c5fd;
  outline-offset: 2px;
}

.copy-tip {
  opacity: 0;
  font-size: 0.76rem;
  color: #bbf7d0;
  transition: opacity 0.2s;
  white-space: nowrap;
}

.copy-tip.is-visible {
  opacity: 1;
}

.copy-tip.is-failed {
  color: #fecaca;
}

.code-pre {
  margin: 0;
  padding: 14px;
  max-block-size: 60dvh;
  overflow: auto;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Courier New", monospace;
  font-size: 0.82rem;
  line-height: 1.55;
  color: #e2e8f0;
  white-space: pre;
  tab-size: 4;
}

.code-pre:focus-visible {
  outline: 2px solid #93c5fd;
  outline-offset: -2px;
}

.unsupported-stage {
  padding: 40px 16px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
  text-align: center;
}

.unsupported-title {
  margin: 0 0 6px;
  font-size: 1rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.unsupported-desc {
  margin: 0 0 16px;
  font-size: 0.86rem;
  color: var(--mcd-text-secondary);
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
}
</style>
