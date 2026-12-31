<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, reactive, ref, watch} from 'vue'
import {ElMessage} from 'element-plus'
import {
  Delete,
  Document,
  Folder,
  FolderOpened,
  Headset,
  Picture,
  Refresh,
  RefreshLeft,
  Search,
  Tickets,
  VideoCamera
} from '@element-plus/icons-vue'
import {
  MAX_RECYCLE_BATCH_SIZE,
  emptyRecycleBin,
  listRecycleItems,
  purgeRecycleNodes,
  restoreRecycleNodes,
  type RecycleItemResponse,
  type RecycleListResponse,
  type RecycleRestoreResponse,
  type RecycleSortField,
  type RecycleSortOrder
} from '@/api/recycle'
import type {VirtualNodeType} from '@/api/vfs'
import RecycleRestoreTargetDialog from './RecycleRestoreTargetDialog.vue'
import {
  formatPurgeMessage,
  formatRecycleDirectoryStats,
  formatRestoreMessage,
  hasWatchedFilterChanged,
  isRecycleMutationBusy
} from '@/utils/recycleSnapshot'
import {
  formatBytes,
  formatDateTime,
  getHealthStatusMeta,
  getStorageTypeShortLabel
} from '@/utils/storageSource'
import {classifyVfsNode, getFileCategoryLabel, type VfsFileCategory} from '@/utils/vfs'

interface SortOption {
  key: string
  label: string
  sortBy: RecycleSortField
  sortOrder: RecycleSortOrder
}

const SORT_OPTIONS: SortOption[] = [
  {key: 'deletedAt-desc', label: '移入时间 (新 → 旧)', sortBy: 'deletedAt', sortOrder: 'desc'},
  {key: 'deletedAt-asc', label: '移入时间 (旧 → 新)', sortBy: 'deletedAt', sortOrder: 'asc'},
  {key: 'name-asc', label: '名称 (A → Z)', sortBy: 'name', sortOrder: 'asc'},
  {key: 'name-desc', label: '名称 (Z → A)', sortBy: 'name', sortOrder: 'desc'},
  {key: 'size-desc', label: '占用空间 (大 → 小)', sortBy: 'size', sortOrder: 'desc'},
  {key: 'size-asc', label: '占用空间 (小 → 大)', sortBy: 'size', sortOrder: 'asc'}
]

const PURGE_PREVIEW_LIMIT = 6

const emit = defineEmits<{
  mutated: []
}>()

const tableRef = ref<{ clearSelection: () => void } | null>(null)
const listData = ref<RecycleListResponse>({
  totalCount: 0,
  dirCount: 0,
  fileCount: 0,
  totalBytes: 0,
  filteredCount: 0,
  items: []
})
const loading = ref(false)
const loadError = ref('')
const deferredAlert = ref('')

const keyword = ref('')
const nodeTypeFilter = ref<VirtualNodeType | 'ALL'>('ALL')
const sortKey = ref<string>('deletedAt-desc')
const selectedItems = ref<RecycleItemResponse[]>([])

const restoringIdMap = reactive<Record<number, boolean>>({})
const batchRestoring = ref(false)

const restoreTargetVisible = ref(false)
const restoreTargetItems = ref<RecycleItemResponse[]>([])

const purgeVisible = ref(false)
const purgeMode = ref<'selected' | 'empty'>('selected')
const purgingItems = ref<RecycleItemResponse[]>([])
const purgeConfirmed = ref(false)
const purgeSubmitting = ref(false)
const purgeError = ref('')

let loadSeq = 0
let searchDebounceTimer: number | null = null

const hasActiveFilters = computed(
  () =>
    keyword.value.trim().length > 0 ||
    nodeTypeFilter.value !== 'ALL' ||
    sortKey.value !== 'deletedAt-desc'
)

const activeSort = computed<SortOption>(
  () => SORT_OPTIONS.find((item) => item.key === sortKey.value) ?? SORT_OPTIONS[0]
)

const purgePreviewItems = computed(() => purgingItems.value.slice(0, PURGE_PREVIEW_LIMIT))
const purgeOverflowCount = computed(() =>
  Math.max(0, purgingItems.value.length - PURGE_PREVIEW_LIMIT)
)
const purgeDialogTitle = computed(() =>
  purgeMode.value === 'empty' ? '清空虚拟回收站' : '彻底物理销毁'
)
const mutationBusy = computed(() =>
  isRecycleMutationBusy(batchRestoring.value, restoringIdMap, purgeSubmitting.value)
)

function getCategoryIcon(category: VfsFileCategory) {
  switch (category) {
    case 'folder':
      return Folder
    case 'image':
      return Picture
    case 'pdf':
    case 'document':
      return Tickets
    case 'video':
      return VideoCamera
    case 'audio':
      return Headset
    default:
      return Document
  }
}

function clearSearchTimer() {
  if (searchDebounceTimer !== null) {
    window.clearTimeout(searchDebounceTimer)
    searchDebounceTimer = null
  }
}

function clearSelection() {
  selectedItems.value = []
  tableRef.value?.clearSelection()
}

async function loadRecycleBin() {
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const response = await listRecycleItems({
      keyword: keyword.value.trim() || undefined,
      nodeType: nodeTypeFilter.value === 'ALL' ? undefined : nodeTypeFilter.value,
      sortBy: activeSort.value.sortBy,
      sortOrder: activeSort.value.sortOrder
    })
    if (seq !== loadSeq) return
    listData.value = response
    clearSelection()
  } catch (err) {
    if (seq !== loadSeq) return
    loadError.value = err instanceof Error ? err.message : '加载回收站列表失败，请检查后端服务状态'
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

function handleKeywordInput() {
  clearSearchTimer()
  searchDebounceTimer = window.setTimeout(() => {
    void loadRecycleBin()
  }, 250)
}

function handleSearchImmediate() {
  clearSearchTimer()
  void loadRecycleBin()
}

function handleResetFilters() {
  clearSearchTimer()
  const willTriggerWatch = hasWatchedFilterChanged(
    {nodeTypeFilter: nodeTypeFilter.value, sortKey: sortKey.value},
    {nodeTypeFilter: 'ALL', sortKey: 'deletedAt-desc'}
  )
  keyword.value = ''
  nodeTypeFilter.value = 'ALL'
  sortKey.value = 'deletedAt-desc'
  if (!willTriggerWatch) {
    void loadRecycleBin()
  }
}

function handleSelectionChange(rows: RecycleItemResponse[]) {
  selectedItems.value = rows
}

async function handleRestoreDefault(itemsToRestore: RecycleItemResponse[]) {
  if (itemsToRestore.length === 0 || mutationBusy.value) return
  if (itemsToRestore.length > MAX_RECYCLE_BATCH_SIZE) {
    ElMessage.warning(`单次最多还原 ${MAX_RECYCLE_BATCH_SIZE} 项`)
    return
  }
  const isSingle = itemsToRestore.length === 1
  const singleId = isSingle ? itemsToRestore[0].id : null

  if (singleId !== null) {
    restoringIdMap[singleId] = true
  } else {
    batchRestoring.value = true
  }
  try {
    const result = await restoreRecycleNodes({
      nodeIds: itemsToRestore.map((item) => item.id)
    })
    const message = formatRestoreMessage(result)
    if (result.fallbackToRootCount > 0) {
      ElMessage.warning(message)
    } else {
      ElMessage.success(message)
    }
    emit('mutated')
    await loadRecycleBin()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '还原失败，请重试')
  } finally {
    if (singleId !== null) {
      restoringIdMap[singleId] = false
    } else {
      batchRestoring.value = false
    }
  }
}

function openRestoreTargetDialog(itemsToRestore: RecycleItemResponse[]) {
  if (itemsToRestore.length === 0 || mutationBusy.value) return
  if (itemsToRestore.length > MAX_RECYCLE_BATCH_SIZE) {
    ElMessage.warning(`单次最多还原 ${MAX_RECYCLE_BATCH_SIZE} 项`)
    return
  }
  restoreTargetItems.value = [...itemsToRestore]
  restoreTargetVisible.value = true
}

async function handleRestoredToTarget(result: RecycleRestoreResponse) {
  const message = formatRestoreMessage(result)
  if (result.fallbackToRootCount > 0) {
    ElMessage.warning(message)
  } else {
    ElMessage.success(message)
  }
  emit('mutated')
  clearSelection()
  await loadRecycleBin()
}

function openPurgeDialog(itemsToPurge: RecycleItemResponse[]) {
  if (itemsToPurge.length === 0 || mutationBusy.value) return
  if (itemsToPurge.length > MAX_RECYCLE_BATCH_SIZE) {
    ElMessage.warning(`单次最多彻底销毁 ${MAX_RECYCLE_BATCH_SIZE} 项`)
    return
  }
  purgeMode.value = 'selected'
  purgingItems.value = [...itemsToPurge]
  purgeConfirmed.value = false
  purgeError.value = ''
  purgeVisible.value = true
}

function openEmptyDialog() {
  if (listData.value.totalCount === 0 || mutationBusy.value) return
  purgeMode.value = 'empty'
  purgingItems.value = []
  purgeConfirmed.value = false
  purgeError.value = ''
  purgeVisible.value = true
}

function handlePurgeVisibleChange(nextVisible: boolean) {
  if (!nextVisible && purgeSubmitting.value) return
  purgeVisible.value = nextVisible
}

async function handleSubmitPurge() {
  if (mutationBusy.value || !purgeConfirmed.value) return
  purgeSubmitting.value = true
  purgeError.value = ''
  try {
    const result =
      purgeMode.value === 'empty'
        ? await emptyRecycleBin()
        : await purgeRecycleNodes({nodeIds: purgingItems.value.map((item) => item.id)})
    const formatted = formatPurgeMessage(result)
    if (formatted.hasDeferredWarning) {
      deferredAlert.value = formatted.message
      ElMessage.warning(formatted.message)
    } else {
      deferredAlert.value = ''
      ElMessage.success(formatted.message)
    }
    purgeVisible.value = false
    emit('mutated')
    await loadRecycleBin()
  } catch (err) {
    purgeError.value = err instanceof Error ? err.message : '彻底销毁失败，请检查存储源状态后重试'
    if (purgeMode.value === 'empty' || /超时|timeout|network|连接/i.test(purgeError.value)) {
      emit('mutated')
      void loadRecycleBin()
    }
  } finally {
    purgeSubmitting.value = false
  }
}

watch([nodeTypeFilter, sortKey], () => {
  void loadRecycleBin()
})

onMounted(() => {
  void loadRecycleBin()
})

onBeforeUnmount(() => {
  clearSearchTimer()
})

defineExpose({
  refresh: loadRecycleBin
})
</script>

<template>
  <div class="recycle-panel">
    <div class="summary-grid" role="region" aria-label="回收站全局统计">
      <div class="summary-card">
        <span class="summary-label">总条目数</span>
        <strong class="summary-value">{{ listData.totalCount }}</strong>
      </div>
      <div class="summary-card">
        <span class="summary-label">顶层目录</span>
        <strong class="summary-value">{{ listData.dirCount }}</strong>
      </div>
      <div class="summary-card">
        <span class="summary-label">顶层文件</span>
        <strong class="summary-value">{{ listData.fileCount }}</strong>
      </div>
      <div class="summary-card">
        <span class="summary-label">暂存总空间</span>
        <strong class="summary-value mono-text">{{ formatBytes(listData.totalBytes) }}</strong>
      </div>
    </div>

    <el-alert
      v-if="deferredAlert"
      type="warning"
      show-icon
      closable
      class="panel-alert"
      title="部分物理文件暂缓删除"
      :description="deferredAlert"
      @close="deferredAlert = ''"
    />

    <div role="search" class="filter-bar" aria-label="筛选回收站条目">
      <div class="filter-controls">
        <el-input
          v-model="keyword"
          class="keyword-input"
          clearable
          :prefix-icon="Search"
          placeholder="搜索名称或原路径"
          aria-label="按名称或删除前路径搜索回收站"
          @input="handleKeywordInput"
          @clear="handleSearchImmediate"
          @keyup.enter="handleSearchImmediate"
        />
        <el-select v-model="nodeTypeFilter" class="filter-select" aria-label="按节点类型筛选">
          <el-option label="全部类型" value="ALL" />
          <el-option label="仅文件夹" value="DIR" />
          <el-option label="仅文件" value="FILE" />
        </el-select>
        <el-select v-model="sortKey" class="sort-select" aria-label="排序方式">
          <el-option
            v-for="option in SORT_OPTIONS"
            :key="option.key"
            :label="option.label"
            :value="option.key"
          />
        </el-select>
        <el-button
          v-if="hasActiveFilters"
          native-type="button"
          link
          type="primary"
          @click="handleResetFilters"
        >
          重置筛选
        </el-button>
      </div>
      <div class="toolbar-actions">
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loading"
          @click="loadRecycleBin"
        >
          刷新
        </el-button>
        <el-button
          native-type="button"
          type="danger"
          plain
          :icon="Delete"
          :disabled="listData.totalCount === 0 || mutationBusy"
          @click="openEmptyDialog"
        >
          清空回收站
        </el-button>
      </div>
    </div>

    <div
      v-if="selectedItems.length > 0"
      class="selection-bar"
      role="status"
      aria-live="polite"
    >
      <span>已选择 <strong>{{ selectedItems.length }}</strong> 项</span>
      <div class="selection-actions">
        <el-button
          native-type="button"
          size="small"
          type="primary"
          :icon="RefreshLeft"
          :loading="batchRestoring"
          :disabled="mutationBusy && !batchRestoring"
          @click="handleRestoreDefault(selectedItems)"
        >
          批量还原
        </el-button>
        <el-button
          native-type="button"
          size="small"
          type="primary"
          plain
          :icon="FolderOpened"
          :disabled="mutationBusy"
          @click="openRestoreTargetDialog(selectedItems)"
        >
          还原到指定目录
        </el-button>
        <el-button
          native-type="button"
          size="small"
          type="danger"
          plain
          :icon="Delete"
          :disabled="mutationBusy"
          @click="openPurgeDialog(selectedItems)"
        >
          彻底销毁
        </el-button>
        <el-button native-type="button" size="small" link @click="clearSelection">
          取消选择
        </el-button>
      </div>
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      role="alert"
      :title="loadError"
      :closable="false"
      show-icon
      class="panel-alert"
    >
      <div class="error-actions">
        <el-button native-type="button" size="small" @click="loadRecycleBin">重新加载</el-button>
      </div>
    </el-alert>

    <el-empty
      v-if="!loading && !loadError && listData.items.length === 0 && !hasActiveFilters"
      description="虚拟回收站为空，从 VFS 工作台软删除的文件与目录将暂存在此处。"
    />

    <el-empty
      v-else-if="!loading && !loadError && listData.items.length === 0 && hasActiveFilters"
      description="当前筛选条件下没有匹配的回收站条目。"
    >
      <el-button native-type="button" @click="handleResetFilters">重置筛选</el-button>
    </el-empty>

    <div
      v-else
      class="table-container"
      tabindex="0"
      role="region"
      aria-label="虚拟回收站条目列表"
    >
      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="listData.items"
        row-key="id"
        stripe
        style="inline-size: 100%"
        @selection-change="handleSelectionChange"
      >
        <el-table-column type="selection" width="44" />

        <el-table-column label="名称与原路径" min-width="260">
          <template #default="{ row }">
            <div class="node-cell">
              <el-icon
                class="node-icon"
                :class="row.nodeType === 'DIR' ? 'is-folder' : 'is-file'"
                aria-hidden="true"
              >
                <component :is="getCategoryIcon(classifyVfsNode(row))" />
              </el-icon>
              <div class="node-info">
                <span class="node-name" :title="row.name">{{ row.name }}</span>
                <div class="cell-sub" :title="row.logicalPath">
                  原路径：<code>{{ row.logicalPath }}</code>
                </div>
                <div class="cell-sub">
                  {{ getFileCategoryLabel(classifyVfsNode(row)) }} · {{ formatRecycleDirectoryStats(row) }}
                </div>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="原父目录状态" width="165">
          <template #default="{ row }">
            <el-tag
              size="small"
              effect="light"
              :type="row.originalParentAvailable ? 'success' : 'warning'"
            >
              {{ row.originalParentAvailable ? '原目录可用' : '原目录失效 · 回退 /' }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column label="所属存储源" min-width="180">
          <template #default="{ row }">
            <template v-if="row.nodeType === 'DIR'">
              <span class="muted-label">逻辑目录</span>
            </template>
            <template v-else>
              <div class="source-cell">
                <span class="source-name">{{ row.storageSourceName || '--' }}</span>
                <el-tag v-if="row.storageSourceType" size="small" effect="plain">
                  {{ getStorageTypeShortLabel(row.storageSourceType) }}
                </el-tag>
              </div>
              <div v-if="row.storageHealthStatus" class="cell-sub">
                <el-tag
                  :type="getHealthStatusMeta(row.storageHealthStatus).tagType"
                  size="small"
                  effect="light"
                >
                  {{ getHealthStatusMeta(row.storageHealthStatus).symbol }}
                  {{ getHealthStatusMeta(row.storageHealthStatus).label }}
                </el-tag>
              </div>
            </template>
          </template>
        </el-table-column>

        <el-table-column label="占用空间" width="120" align="right">
          <template #default="{ row }">
            <span class="mono-text">{{ formatBytes(row.totalSize) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="移入时间" width="175">
          <template #default="{ row }">
            <span class="cell-time">{{ formatDateTime(row.deletedAt) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="270" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button
                link
                type="primary"
                native-type="button"
                :icon="RefreshLeft"
                :loading="Boolean(restoringIdMap[row.id])"
                :disabled="mutationBusy && !Boolean(restoringIdMap[row.id])"
                :aria-label="`还原 ${row.name}`"
                @click="handleRestoreDefault([row])"
              >
                还原
              </el-button>
              <el-button
                link
                type="primary"
                native-type="button"
                :icon="FolderOpened"
                :disabled="mutationBusy"
                :aria-label="`指定目录还原 ${row.name}`"
                @click="openRestoreTargetDialog([row])"
              >
                指定目录
              </el-button>
              <el-button
                link
                type="danger"
                native-type="button"
                :icon="Delete"
                :disabled="mutationBusy"
                :aria-label="`彻底销毁 ${row.name}`"
                @click="openPurgeDialog([row])"
              >
                彻底销毁
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog
      :model-value="purgeVisible"
      :title="purgeDialogTitle"
      width="min(480px, 94vw)"
      destroy-on-close
      :close-on-click-modal="!purgeSubmitting"
      :close-on-press-escape="!purgeSubmitting"
      :show-close="!purgeSubmitting"
      @update:model-value="handlePurgeVisibleChange"
    >
      <p v-if="purgeMode === 'empty'" class="dialog-context">
        即将清空全部 <strong>{{ listData.totalCount }}</strong> 项顶层回收条目（合计
        <strong>{{ formatBytes(listData.totalBytes) }}</strong>）。
      </p>
      <template v-else>
        <p class="dialog-context">
          即将彻底销毁以下 <strong>{{ purgingItems.length }}</strong> 项回收条目：
        </p>
        <ul class="purge-target-list">
          <li v-for="item in purgePreviewItems" :key="item.id" class="purge-target-item">
            <el-tag size="small" effect="plain" :type="item.nodeType === 'DIR' ? 'warning' : 'info'">
              {{ item.nodeType === 'DIR' ? '目录' : '文件' }}
            </el-tag>
            <div class="purge-target-meta">
              <span class="purge-target-name">{{ item.name }}</span>
              <code class="purge-target-path">{{ item.logicalPath }}</code>
            </div>
          </li>
        </ul>
        <p v-if="purgeOverflowCount > 0" class="purge-overflow-note">
          另有 {{ purgeOverflowCount }} 项未展开显示。
        </p>
      </template>

      <el-alert
        type="warning"
        show-icon
        :closable="false"
        class="dialog-warning"
        title="不可逆操作提醒"
        description="彻底销毁会扣减物理文件引用计数，引用归零后将直接删除底层物理文件，且无法通过操作快照回滚。"
      />

      <el-checkbox v-model="purgeConfirmed" :disabled="purgeSubmitting" class="confirm-checkbox">
        我已知晓此操作不可恢复，确认执行物理销毁
      </el-checkbox>

      <el-alert
        v-if="purgeError"
        type="error"
        role="alert"
        :title="purgeError"
        :closable="false"
        show-icon
        class="dialog-error"
      />

      <template #footer>
        <div class="dialog-footer">
          <el-button
            autofocus
            native-type="button"
            :disabled="purgeSubmitting"
            @click="purgeVisible = false"
          >
            取消
          </el-button>
          <el-button
            type="danger"
            native-type="button"
            :disabled="!purgeConfirmed"
            :loading="purgeSubmitting"
            @click="handleSubmitPurge"
          >
            {{ purgeMode === 'empty' ? '确认清空回收站' : '确认彻底销毁' }}
          </el-button>
        </div>
      </template>
    </el-dialog>

    <RecycleRestoreTargetDialog
      v-model="restoreTargetVisible"
      :items="restoreTargetItems"
      @restored="handleRestoredToTarget"
    />
  </div>
</template>

<style scoped>
.summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
  margin-block-end: 16px;
}

.summary-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.summary-label {
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
}

.summary-value {
  font-size: 1.25rem;
  font-weight: 700;
  color: var(--mcd-text-primary);
}

.panel-alert {
  margin-block-end: 14px;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-block-end: 14px;
}

.filter-controls,
.toolbar-actions,
.selection-actions,
.row-actions,
.dialog-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.dialog-footer {
  justify-content: flex-end;
}

.keyword-input {
  inline-size: 230px;
  max-inline-size: 100%;
}

.filter-select {
  inline-size: 120px;
}

.sort-select {
  inline-size: 175px;
}

.selection-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 14px;
  margin-block-end: 12px;
  border: 1px solid #bfdbfe;
  border-radius: 6px;
  background-color: var(--mcd-accent-soft);
  font-size: 0.85rem;
  color: var(--mcd-text-primary);
}

.error-actions {
  margin-block-start: 8px;
}

.table-container {
  inline-size: 100%;
  min-inline-size: 0;
  overflow: auto;
}

.table-container:focus-visible {
  outline: 2px solid var(--mcd-accent);
  outline-offset: 2px;
}

.node-cell {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-inline-size: 0;
}

.node-icon {
  margin-block-start: 2px;
  font-size: 1.2rem;
  flex-shrink: 0;
}

.node-icon.is-folder {
  color: #d97706;
}

.node-icon.is-file {
  color: var(--mcd-accent);
}

.node-info,
.purge-target-meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-inline-size: 0;
}

.node-name,
.purge-target-name {
  font-weight: 600;
  color: var(--mcd-text-primary);
  word-break: break-word;
}

.source-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.source-name {
  font-size: 0.86rem;
  color: var(--mcd-text-primary);
}

.cell-sub {
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cell-time {
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.muted-label {
  font-size: 0.82rem;
  color: var(--mcd-text-muted);
}

.mono-text {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
}

.dialog-context {
  margin: 0 0 12px;
  font-size: 0.86rem;
  color: var(--mcd-text-secondary);
}

.purge-target-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0 0 12px;
  padding: 0;
  list-style: none;
  max-block-size: 200px;
  overflow: auto;
}

.purge-target-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--mcd-border);
  border-radius: 6px;
  background-color: var(--mcd-bg-page);
}

.purge-target-path {
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
  word-break: break-all;
}

.purge-overflow-note {
  margin: 0 0 12px;
  font-size: 0.8rem;
  color: var(--mcd-text-muted);
}

.dialog-warning {
  margin-block-end: 12px;
}

.confirm-checkbox {
  margin-block-end: 8px;
}

.dialog-error {
  margin-block-start: 8px;
}

@media (max-width: 640px) {
  .keyword-input,
  .filter-select,
  .sort-select {
    inline-size: 100%;
  }
}
</style>
