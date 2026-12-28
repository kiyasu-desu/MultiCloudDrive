<script setup lang="ts">
import {computed, ref, watch} from 'vue'
import {ElTree, type ElTree as ElTreeInstance} from 'element-plus'
import {Folder, Search} from '@element-plus/icons-vue'
import {
  listVfsDirectories,
  moveVfsNodes,
  type VfsMutationResponse,
  type VfsNodeResponse
} from '@/api/vfs'
import {
  MAX_BATCH_MOVE_SIZE,
  buildDirectoryTree,
  collectDescendantDirectoryIds,
  type VfsDirectoryTreeNode
} from '@/utils/vfs'

const props = defineProps<{
  modelValue: boolean
  nodes: VfsNodeResponse[]
  currentParentId: number
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  moved: [result: VfsMutationResponse]
}>()

const treeRef = ref<InstanceType<typeof ElTreeInstance> | null>(null)
const treeData = ref<VfsDirectoryTreeNode[]>([])
const loadingTree = ref(false)
const loadError = ref('')
const submitError = ref('')
const submitting = ref(false)
const filterText = ref('')
const selectedTarget = ref<{ id: number; logicalPath: string } | null>(null)

let loadSeq = 0

const treeProps = {
  children: 'children',
  label: 'name',
  disabled: 'disabled'
}

const previewNames = computed(() => props.nodes.slice(0, 5))
const remainingCount = computed(() => Math.max(0, props.nodes.length - previewNames.value.length))
const dirCount = computed(() => props.nodes.filter((item) => item.nodeType === 'DIR').length)
const fileCount = computed(() => props.nodes.filter((item) => item.nodeType === 'FILE').length)

const exceedsBatchLimit = computed(() => props.nodes.length > MAX_BATCH_MOVE_SIZE)

const commonParentId = computed<number | null>(() => {
  if (props.nodes.length === 0) {
    return props.currentParentId
  }
  const firstParent = props.nodes[0].parentId
  return props.nodes.every((item) => item.parentId === firstParent) ? firstParent : null
})

watch(
  () => props.modelValue,
  (visible) => {
    if (!visible) return
    filterText.value = ''
    selectedTarget.value = null
    loadError.value = ''
    submitError.value = ''
    void loadTargetTree()
  }
)

watch(filterText, (value) => {
  treeRef.value?.filter(value.trim().toLowerCase())
})

function filterDirectoryNode(value: string, data: Record<string, unknown>): boolean {
  if (!value) return true
  const node = data as unknown as VfsDirectoryTreeNode
  return (
    node.name.toLowerCase().includes(value) ||
    node.logicalPath.toLowerCase().includes(value)
  )
}

async function loadTargetTree() {
  const seq = ++loadSeq
  loadingTree.value = true
  loadError.value = ''
  treeData.value = []
  try {
    const directories = await listVfsDirectories()
    if (seq !== loadSeq) return
    const movingDirIds = props.nodes
      .filter((item) => item.nodeType === 'DIR')
      .map((item) => item.id)
    const excludedIds = collectDescendantDirectoryIds(directories, movingDirIds)
    treeData.value = buildDirectoryTree(directories, excludedIds, commonParentId.value)
  } catch (err) {
    if (seq !== loadSeq) return
    loadError.value = err instanceof Error ? err.message : '加载目标目录树失败，请重试'
  } finally {
    if (seq === loadSeq) {
      loadingTree.value = false
    }
  }
}

function handleNodeClick(data: Record<string, unknown>) {
  if (submitting.value) return
  const node = data as unknown as VfsDirectoryTreeNode
  if (node.disabled) {
    return
  }
  submitError.value = ''
  selectedTarget.value = {
    id: node.id,
    logicalPath: node.logicalPath
  }
}

function handleVisibleChange(nextVisible: boolean) {
  if (!nextVisible && submitting.value) {
    return
  }
  emit('update:modelValue', nextVisible)
}

function handleClose() {
  if (submitting.value) {
    return
  }
  emit('update:modelValue', false)
}

async function handleConfirmMove() {
  if (submitting.value || !selectedTarget.value || props.nodes.length === 0) {
    return
  }
  if (exceedsBatchLimit.value) {
    submitError.value = `单次批量移动最多支持 ${MAX_BATCH_MOVE_SIZE} 个节点，请缩小选择范围`
    return
  }

  submitting.value = true
  submitError.value = ''
  try {
    const result = await moveVfsNodes({
      nodeIds: props.nodes.map((item) => item.id),
      targetParentId: selectedTarget.value.id
    })
    emit('moved', result)
    emit('update:modelValue', false)
  } catch (err) {
    submitError.value = err instanceof Error ? err.message : '移动失败，请检查目标目录状态后重试'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="移动到目标目录"
    width="min(580px, 94vw)"
    destroy-on-close
    :close-on-click-modal="!submitting"
    :close-on-press-escape="!submitting"
    :show-close="!submitting"
    @update:model-value="handleVisibleChange"
  >
    <div class="source-summary">
      <div class="summary-header">
        待移动 <strong>{{ nodes.length }}</strong> 项（目录 {{ dirCount }} · 文件 {{ fileCount }}）
      </div>
      <div class="summary-tags">
        <el-tag
          v-for="item in previewNames"
          :key="item.id"
          size="small"
          effect="plain"
          type="info"
        >
          {{ item.nodeType === 'DIR' ? '📁 ' : '' }}{{ item.name }}
        </el-tag>
        <el-tag v-if="remainingCount > 0" size="small" effect="plain" type="info">
          +{{ remainingCount }} 项
        </el-tag>
      </div>
    </div>

    <el-alert
      v-if="exceedsBatchLimit"
      type="warning"
      role="alert"
      :title="`单次批量移动上限为 ${MAX_BATCH_MOVE_SIZE} 项，请减少选中条目后重试。`"
      :closable="false"
      show-icon
      class="dialog-alert"
    />

    <el-input
      v-model="filterText"
      :prefix-icon="Search"
      clearable
      placeholder="按目录名称或路径筛选"
      aria-label="筛选目标目录"
      :disabled="loadingTree || submitting"
      class="filter-input"
    />

    <div
      v-loading="loadingTree"
      class="tree-panel"
      role="region"
      aria-label="目标虚拟目录树"
    >
      <el-alert
        v-if="loadError"
        type="error"
        role="alert"
        :title="loadError"
        :closable="false"
        show-icon
      >
        <el-button native-type="button" size="small" @click="loadTargetTree">
          重新加载
        </el-button>
      </el-alert>

      <el-tree
        v-else
        ref="treeRef"
        :data="treeData"
        :props="treeProps"
        node-key="id"
        default-expand-all
        highlight-current
        :expand-on-click-node="false"
        :filter-node-method="filterDirectoryNode"
        empty-text="暂无匹配的目录"
        @node-click="handleNodeClick"
      >
        <template #default="{ data }">
          <span
            class="tree-node-row"
            :class="{
              'is-disabled': data.disabled,
              'is-selected': selectedTarget?.id === data.id
            }"
          >
            <el-icon class="tree-node-icon" aria-hidden="true"><Folder /></el-icon>
            <span class="tree-node-name">{{ data.name }}</span>
            <span class="tree-node-path">{{ data.logicalPath }}</span>
            <el-tag
              v-if="data.disabled && data.disabledReason"
              size="small"
              effect="plain"
              type="info"
              class="tree-node-reason"
            >
              {{ data.disabledReason }}
            </el-tag>
          </span>
        </template>
      </el-tree>
    </div>

    <div class="target-preview" role="status" aria-live="polite">
      <span class="preview-label">目标位置：</span>
      <code v-if="selectedTarget" class="preview-path">{{ selectedTarget.logicalPath }}</code>
      <span v-else class="preview-placeholder">请在上方目录树中选择一个可用目标目录</span>
    </div>

    <el-alert
      v-if="submitError"
      type="error"
      role="alert"
      :title="submitError"
      :closable="false"
      show-icon
      class="dialog-alert"
    />

    <template #footer>
      <div class="dialog-footer">
        <el-button native-type="button" :disabled="submitting" @click="handleClose">
          取消
        </el-button>
        <el-button
          type="primary"
          native-type="button"
          :loading="submitting"
          :disabled="!selectedTarget || exceedsBatchLimit || loadingTree"
          @click="handleConfirmMove"
        >
          移动到此目录
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.source-summary {
  padding: 10px 14px;
  margin-block-end: 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.summary-header {
  font-size: 0.85rem;
  color: var(--mcd-text-secondary);
}

.summary-tags {
  margin-block-start: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.filter-input {
  margin-block-end: 10px;
}

.tree-panel {
  min-block-size: 180px;
  max-block-size: 320px;
  overflow-y: auto;
  padding: 8px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-surface);
}

.tree-node-row {
  flex: 1;
  min-inline-size: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  padding-inline-end: 8px;
}

.tree-node-row.is-disabled {
  color: var(--mcd-text-muted);
  cursor: not-allowed;
}

.tree-node-row.is-selected .tree-node-name {
  color: var(--mcd-accent);
  font-weight: 600;
}

.tree-node-icon {
  flex-shrink: 0;
  color: var(--mcd-text-secondary);
}

.tree-node-name {
  font-size: 0.88rem;
  color: var(--mcd-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-node-path {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.74rem;
  color: var(--mcd-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-node-reason {
  margin-inline-start: auto;
  flex-shrink: 0;
}

.target-preview {
  margin-block-start: 12px;
  padding: 8px 12px;
  border-radius: 6px;
  background-color: var(--mcd-accent-soft);
  font-size: 0.84rem;
  color: var(--mcd-text-secondary);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.preview-label {
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.preview-path {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  color: var(--mcd-accent);
  word-break: break-all;
}

.preview-placeholder {
  color: var(--mcd-text-muted);
}

.dialog-alert {
  margin-block-start: 12px;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
