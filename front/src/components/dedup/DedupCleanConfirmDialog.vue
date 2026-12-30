<script setup lang="ts">
import {computed} from 'vue'
import {formatBytes} from '@/utils/storageSource'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    selectedCount: number
    affectedGroupCount: number
    estimatedReclaimableBytes: number
    isUpperBoundEstimate?: boolean
    submitting?: boolean
    disabled?: boolean
    error?: string
  }>(),
  {
    isUpperBoundEstimate: false,
    submitting: false,
    disabled: false,
    error: ''
  }
)

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  confirm: []
}>()

const dialogTitle = computed(() =>
  props.affectedGroupCount > 1 ? '确认跨组清理冗余副本' : '确认清理冗余副本'
)

const spaceLabel = computed(() =>
  props.isUpperBoundEstimate ? '至多可释放' : '预计可释放'
)

const spaceTileLabel = computed(() =>
  props.isUpperBoundEstimate ? '至多可释放空间' : '预估可释放空间'
)

const spaceCaveat = computed(() =>
  props.isUpperBoundEstimate ? '（含共享物理对象，实际释放空间以清理核算为准）' : ''
)

const scopeLead = computed(() =>
  props.affectedGroupCount > 1
    ? `即将跨 ${props.affectedGroupCount} 个冗余簇清理 ${props.selectedCount} 个冗余副本，${spaceLabel.value} ${formatBytes(props.estimatedReclaimableBytes)}${spaceCaveat.value}。`
    : `即将从单个冗余簇清理 ${props.selectedCount} 个冗余副本，${spaceLabel.value} ${formatBytes(props.estimatedReclaimableBytes)}${spaceCaveat.value}。`
)

function handleVisibleChange(nextVisible: boolean) {
  if (!nextVisible && props.submitting) return
  emit('update:modelValue', nextVisible)
}

function handleCancel() {
  if (props.submitting) return
  emit('update:modelValue', false)
}

function handleConfirm() {
  if (props.submitting || props.disabled || props.selectedCount <= 0) return
  emit('confirm')
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="dialogTitle"
    width="min(520px, 94vw)"
    destroy-on-close
    :close-on-click-modal="!submitting"
    :close-on-press-escape="!submitting"
    :show-close="!submitting"
    @update:model-value="handleVisibleChange"
  >
    <p class="dialog-lead">{{ scopeLead }}</p>

    <div class="clean-summary-grid" role="group" aria-label="待清理冗余副本汇总">
      <div class="clean-summary-tile">
        <span class="tile-label">待清理副本数</span>
        <strong class="tile-value">{{ selectedCount }}</strong>
      </div>
      <div class="clean-summary-tile">
        <span class="tile-label">涉及冗余簇数</span>
        <strong class="tile-value">{{ affectedGroupCount }}</strong>
      </div>
      <div class="clean-summary-tile">
        <span class="tile-label">{{ spaceTileLabel }}</span>
        <strong class="tile-value">{{ formatBytes(estimatedReclaimableBytes) }}</strong>
      </div>
    </div>

    <el-alert
      type="warning"
      show-icon
      :closable="false"
      class="dialog-warning"
      title="仅移入虚拟回收站，可通过操作快照一键撤销"
      description="清理后选中的冗余副本将移入虚拟回收站，并为本次操作生成 DEDUP_CLEAN 操作快照；每个冗余簇至少保留 1 份活跃副本，如误清理可立即在查重页或操作快照页一键撤销回滚。"
    />

    <el-alert
      v-if="error"
      type="error"
      role="alert"
      :title="error"
      :closable="false"
      show-icon
      class="dialog-error"
    />

    <template #footer>
      <div class="dialog-footer">
        <el-button
          autofocus
          native-type="button"
          :disabled="submitting"
          @click="handleCancel"
        >
          取消
        </el-button>
        <el-button
          type="danger"
          native-type="button"
          :loading="submitting"
          :disabled="disabled || submitting || selectedCount <= 0"
          @click="handleConfirm"
        >
          确认安全清理
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.dialog-lead {
  margin: 0 0 12px;
  font-size: 0.88rem;
  line-height: 1.6;
  color: var(--mcd-text-secondary);
}

.clean-summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(130px, 1fr));
  gap: 10px;
  margin-block-end: 14px;
}

.clean-summary-tile {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.tile-label {
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
}

.tile-value {
  font-size: 1.1rem;
  font-weight: 700;
  color: var(--mcd-text-primary);
}

.dialog-warning {
  margin-block-end: 12px;
}

.dialog-error {
  margin-block-start: 4px;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
