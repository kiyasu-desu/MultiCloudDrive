<script setup lang="ts">
import {computed, ref, watch} from 'vue'
import {ApiError} from '@/api/http'
import {
  scanSource,
  type ConflictStrategy,
  type StorageScanResponse,
  type StorageSourceResponse
} from '@/api/sources'
import {
  CONFLICT_STRATEGY_OPTIONS,
  MAX_BASE_PATH_LENGTH,
  formatBytes,
  formatLatency,
  getStorageTypeShortLabel,
  summarizeSourceLocation,
  validateRelativeStoragePath
} from '@/utils/storageSource'

const props = defineProps<{
  modelValue: boolean
  source: StorageSourceResponse | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  scanned: [result: StorageScanResponse]
  'sync-needed': []
}>()

const prefix = ref('')
const conflictStrategy = ref<ConflictStrategy>('AUTO_RENAME')
const targetParentId = ref<number>(0)
const showAdvanced = ref(false)
const prefixError = ref('')
const targetParentError = ref('')
const scanning = ref(false)
const scanResult = ref<StorageScanResponse | null>(null)
const scanError = ref('')

const currentStrategyDescription = computed(
  () =>
    CONFLICT_STRATEGY_OPTIONS.find((item) => item.value === conflictStrategy.value)?.description ??
    ''
)

const resultAlertType = computed<'success' | 'warning'>(() => {
  if (!scanResult.value) return 'success'
  return scanResult.value.failedCount > 0 || scanResult.value.skippedConflict > 0
    ? 'warning'
    : 'success'
})

const resultAlertTitle = computed(() => {
  if (!scanResult.value) return ''
  const hasIssue = scanResult.value.failedCount > 0 || scanResult.value.skippedConflict > 0
  const headline = hasIssue ? '扫描完成（存在跳过或失败项）' : '扫描纳管完成'
  return `${headline} · 耗时 ${formatLatency(scanResult.value.durationMs)}`
})

const metricItems = computed(() => {
  const res = scanResult.value
  if (!res) return []
  return [
    {label: '扫描总数', value: String(res.scannedTotal)},
    {label: '新增纳管文件', value: String(res.importedFiles)},
    {label: '新建目录', value: String(res.createdDirectories)},
    {label: '新增容量', value: formatBytes(res.importedBytes)},
    {label: '幂等跳过', value: String(res.skippedExisting)},
    {label: '冲突跳过', value: String(res.skippedConflict)},
    {label: '失败条目', value: String(res.failedCount)},
    {label: '扫描耗时', value: formatLatency(res.durationMs)}
  ]
})

watch(
  () => props.modelValue,
  (visible) => {
    if (!visible) return
    prefix.value = ''
    conflictStrategy.value = 'AUTO_RENAME'
    targetParentId.value = 0
    showAdvanced.value = false
    prefixError.value = ''
    targetParentError.value = ''
    scanResult.value = null
    scanError.value = ''
  }
)

function handleTargetParentChange(value: number | null | undefined) {
  targetParentId.value = value ?? 0
  targetParentError.value = ''
}

function handleVisibleChange(nextVisible: boolean) {
  if (!nextVisible && scanning.value) {
    return
  }
  emit('update:modelValue', nextVisible)
}

function handleClose() {
  if (scanning.value) {
    return
  }
  emit('update:modelValue', false)
}

async function handleScan() {
  if (scanning.value || !props.source) {
    return
  }
  scanResult.value = null
  scanError.value = ''
  prefixError.value = ''
  targetParentError.value = ''

  // 仅去除首尾空白，保留末尾 "/" 以对齐后端目录边界精确匹配语义
  const trimmedPrefix = prefix.value.trim()
  const prefixValidationError = validateRelativeStoragePath(trimmedPrefix, '扫描前缀')
  if (prefixValidationError) {
    prefixError.value = prefixValidationError
    return
  }
  if (!Number.isInteger(targetParentId.value) || targetParentId.value < 0) {
    targetParentError.value = '目标父目录 ID 必须为大于或等于 0 的整数'
    showAdvanced.value = true
    return
  }

  scanning.value = true
  try {
    const result = await scanSource(props.source.id, {
      prefix: trimmedPrefix || undefined,
      targetParentId: targetParentId.value,
      conflictStrategy: conflictStrategy.value
    })
    scanResult.value = result
    emit('scanned', result)
  } catch (err) {
    if (err instanceof ApiError && err.code === 0 && err.message.includes('超时')) {
      scanError.value = '存量扫描请求超时，后端可能仍在后台执行，已尝试同步列表状态，请稍后刷新确认。'
      emit('sync-needed')
      return
    }
    scanError.value = err instanceof Error ? err.message : '存量扫描失败，请检查存储源状态后重试'
    if (err instanceof ApiError && (err.code === 404 || err.code === 409 || err.code === 0)) {
      emit('sync-needed')
    }
  } finally {
    scanning.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="存量物理文件扫描纳管"
    width="min(600px, 94vw)"
    destroy-on-close
    :close-on-click-modal="!scanning"
    :close-on-press-escape="!scanning"
    :show-close="!scanning"
    @update:model-value="handleVisibleChange"
  >
    <div v-if="source" class="target-summary">
      <div class="target-header">
        <span class="target-name">{{ source.name }}</span>
        <el-tag size="small" effect="plain">{{ getStorageTypeShortLabel(source.sourceType) }}</el-tag>
      </div>
      <div class="target-location">{{ summarizeSourceLocation(source) }}</div>
    </div>

    <el-form
      label-position="top"
      class="scan-form"
      :disabled="scanning"
      @submit.prevent="handleScan"
    >
      <el-form-item label="扫描子目录前缀" :error="prefixError">
        <el-input
          v-model="prefix"
          name="scanPrefix"
          :maxlength="MAX_BASE_PATH_LENGTH"
          show-word-limit
          placeholder="留空扫描整个基准目录，例如：docs/"
          autocorrect="off"
          autocapitalize="none"
          spellcheck="false"
          @input="prefixError = ''"
        />
        <p class="field-hint">
          以 <code>/</code> 结尾表示仅匹配该子目录下的文件；已纳管对象将按
          <code>(storage_source_id, object_key)</code> 自动幂等跳过。
        </p>
      </el-form-item>

      <el-form-item label="同名冲突处理策略">
        <el-radio-group v-model="conflictStrategy">
          <el-radio
            v-for="option in CONFLICT_STRATEGY_OPTIONS"
            :key="option.value"
            :value="option.value"
          >
            {{ option.label }}
          </el-radio>
        </el-radio-group>
        <p class="field-hint">{{ currentStrategyDescription }}</p>
      </el-form-item>

      <div class="advanced-section">
        <el-button
          link
          type="primary"
          native-type="button"
          aria-controls="scan-advanced-panel"
          :aria-expanded="showAdvanced"
          @click="showAdvanced = !showAdvanced"
        >
          {{ showAdvanced ? '收起高级选项' : '展开高级选项' }}
        </el-button>

        <el-form-item
          v-show="showAdvanced"
          id="scan-advanced-panel"
          label="目标父目录 ID"
          :error="targetParentError"
          class="advanced-item"
        >
          <el-input-number
            :model-value="targetParentId"
            :min="0"
            :step="1"
            :precision="0"
            @update:model-value="handleTargetParentChange"
          />
          <p class="field-hint">
            默认 <code>0</code> 表示挂载至逻辑根目录 <code>/</code>；待 VFS 目录树接口就绪后将升级为目录选择器。
          </p>
        </el-form-item>
      </div>
    </el-form>

    <el-alert
      v-if="scanError"
      type="error"
      role="alert"
      :title="scanError"
      :closable="false"
      show-icon
      class="feedback-alert"
    />

    <section v-if="scanResult" class="result-panel" role="status" aria-live="polite">
      <el-alert
        :type="resultAlertType"
        :title="resultAlertTitle"
        :closable="false"
        show-icon
      />

      <dl class="metric-grid">
        <div v-for="item in metricItems" :key="item.label" class="metric-item">
          <dt class="metric-label">{{ item.label }}</dt>
          <dd class="metric-value">{{ item.value }}</dd>
        </div>
      </dl>

      <div v-if="scanResult.warnings.length > 0" class="warnings-box">
        <div class="warnings-title">告警与冲突摘要（{{ scanResult.warnings.length }} 条）</div>
        <ul class="warnings-list">
          <li v-for="(warning, index) in scanResult.warnings" :key="`${index}-${warning}`">
            {{ warning }}
          </li>
        </ul>
      </div>
    </section>

    <template #footer>
      <div class="dialog-footer">
        <el-button native-type="button" :disabled="scanning" @click="handleClose">
          关闭
        </el-button>
        <el-button
          type="primary"
          native-type="button"
          :loading="scanning"
          :disabled="!source"
          @click="handleScan"
        >
          {{ scanResult ? '再次扫描' : '开始扫描纳管' }}
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.target-summary {
  padding: 12px 14px;
  margin-block-end: 16px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.target-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.target-name {
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.target-location {
  margin-block-start: 4px;
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
  word-break: break-all;
}

.scan-form {
  display: grid;
  gap: 4px;
}

.field-hint {
  margin: 4px 0 0;
  font-size: 0.78rem;
  line-height: 1.45;
  color: var(--mcd-text-muted);
}

.advanced-section {
  margin-block-end: 8px;
}

.advanced-item {
  margin-block-start: 10px;
}

.feedback-alert {
  margin-block-start: 12px;
}

.result-panel {
  display: grid;
  gap: 12px;
  margin-block-start: 14px;
}

.metric-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin: 0;
}

.metric-item {
  padding: 10px 12px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-surface);
}

.metric-label {
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
}

.metric-value {
  margin: 4px 0 0;
  font-size: 1rem;
  font-weight: 650;
  color: var(--mcd-text-primary);
}

.warnings-box {
  padding: 10px 12px;
  border: 1px solid #f3d19e;
  border-radius: 8px;
  background-color: #fdf6ec;
}

.warnings-title {
  font-size: 0.82rem;
  font-weight: 600;
  color: #b88230;
  margin-block-end: 6px;
}

.warnings-list {
  margin: 0;
  padding-inline-start: 1.2rem;
  max-block-size: 160px;
  overflow-y: auto;
  display: grid;
  gap: 4px;
  font-size: 0.8rem;
  line-height: 1.45;
  color: var(--mcd-text-secondary);
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 540px) {
  .metric-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
