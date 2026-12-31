<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {ElMessage} from 'element-plus'
import {Refresh, RefreshLeft, Search, View} from '@element-plus/icons-vue'
import {
  listSnapshotBatches,
  rollbackSnapshotBatch,
  type OperationType,
  type SnapshotBatchPageResponse,
  type SnapshotBatchSummary,
  type SnapshotRollbackResponse,
  type SnapshotStatus
} from '@/api/snapshots'
import {
  OPERATION_TYPE_OPTIONS,
  SNAPSHOT_STATUS_OPTIONS,
  formatRollbackMessage,
  formatShortBatchId,
  formatSnapshotBatchHeadline,
  getOperationTypeMeta,
  getSnapshotStatusMeta,
  hasWatchedFilterChanged
} from '@/utils/recycleSnapshot'
import {formatDateTime} from '@/utils/storageSource'
import SnapshotDetailDrawer from './SnapshotDetailDrawer.vue'

interface RollbackNotice {
  type: 'success' | 'warning'
  title: string
  description: string
}

const PAGE_SIZE_OPTIONS = [10, 20, 50]

const emit = defineEmits<{
  'rolled-back': [result: SnapshotRollbackResponse]
}>()

const pageData = ref<SnapshotBatchPageResponse>({
  page: 1,
  pageSize: 20,
  total: 0,
  items: []
})
const loading = ref(false)
const loadError = ref('')

const keyword = ref('')
const opTypeFilter = ref<OperationType | 'ALL'>('ALL')
const statusFilter = ref<SnapshotStatus | 'ALL'>('ALL')
const page = ref(1)
const pageSize = ref(20)

const rollbackNotice = ref<RollbackNotice | null>(null)
const rollbackVisible = ref(false)
const rollbackTarget = ref<SnapshotBatchSummary | null>(null)
const rollbackSubmitting = ref(false)
const rollbackError = ref('')

const detailDrawerRef = ref<{ refresh: () => Promise<void> } | null>(null)
const detailVisible = ref(false)
const detailBatchId = ref<string | null>(null)

let loadSeq = 0
let searchDebounceTimer: number | null = null

const hasActiveFilters = computed(
  () =>
    keyword.value.trim().length > 0 ||
    opTypeFilter.value !== 'ALL' ||
    statusFilter.value !== 'ALL'
)

function getNonRollbackReason(row: SnapshotBatchSummary): string {
  const explicit = row.nonRollbackReason?.trim()
  if (explicit) {
    return explicit
  }
  if (row.status === 'ROLLED_BACK') {
    return '该批次已完成回滚，不可重复执行'
  }
  return '该批次关联节点状态已变化，暂不支持回滚'
}

function getRollbackImpactText(opType: OperationType): string {
  switch (opType) {
    case 'MOVE':
    case 'RENAME':
      return '将恢复本批次节点的原始名称与父目录，并级联重算子目录路径；若原父目录已失效，将自动回退至根目录 /。'
    case 'SOFT_DELETE':
    case 'DEDUP_CLEAN':
      return '将本批次节点恢复为活跃状态并按实时父路径级联重算；若原父目录已失效，将自动回退至根目录 /。'
    case 'RESTORE':
      return '将本批次已还原的节点撤回至虚拟回收站；若目标目录内已新增活跃子节点，服务端将返回 409 冲突拦截。'
  }
}

function clearSearchTimer() {
  if (searchDebounceTimer !== null) {
    window.clearTimeout(searchDebounceTimer)
    searchDebounceTimer = null
  }
}

async function loadSnapshots() {
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const response = await listSnapshotBatches({
      opType: opTypeFilter.value === 'ALL' ? undefined : opTypeFilter.value,
      status: statusFilter.value === 'ALL' ? undefined : statusFilter.value,
      keyword: keyword.value.trim() || undefined,
      page: page.value,
      pageSize: pageSize.value
    })
    if (seq !== loadSeq) {
      return
    }
    if (response.total > 0 && response.items.length === 0 && page.value > 1) {
      page.value = Math.max(1, Math.ceil(response.total / pageSize.value))
      await loadSnapshots()
      return
    }
    pageData.value = response
  } catch (err) {
    if (seq !== loadSeq) {
      return
    }
    loadError.value = err instanceof Error ? err.message : '加载操作快照列表失败，请检查后端服务状态'
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

function handleKeywordInput() {
  clearSearchTimer()
  searchDebounceTimer = window.setTimeout(() => {
    page.value = 1
    void loadSnapshots()
  }, 250)
}

function handleSearchImmediate() {
  clearSearchTimer()
  page.value = 1
  void loadSnapshots()
}

function handleResetFilters() {
  clearSearchTimer()
  const willTriggerWatch = hasWatchedFilterChanged(
    {opTypeFilter: opTypeFilter.value, statusFilter: statusFilter.value},
    {opTypeFilter: 'ALL', statusFilter: 'ALL'}
  )
  keyword.value = ''
  opTypeFilter.value = 'ALL'
  statusFilter.value = 'ALL'
  page.value = 1
  if (!willTriggerWatch) {
    void loadSnapshots()
  }
}

function handlePageChange(nextPage: number) {
  page.value = nextPage
  void loadSnapshots()
}

function handlePageSizeChange(nextSize: number) {
  pageSize.value = nextSize
  page.value = 1
  void loadSnapshots()
}

function openRollbackDialog(row: SnapshotBatchSummary) {
  if (!row.rollbackable || rollbackSubmitting.value) {
    return
  }
  rollbackTarget.value = row
  rollbackError.value = ''
  rollbackVisible.value = true
}

function openDetailDrawer(row: SnapshotBatchSummary) {
  detailBatchId.value = row.batchId
  detailVisible.value = true
}

function handleDrawerRequestRollback(batch: SnapshotBatchSummary) {
  openRollbackDialog(batch)
}

function handleRollbackVisibleChange(nextVisible: boolean) {
  if (!nextVisible && rollbackSubmitting.value) {
    return
  }
  rollbackVisible.value = nextVisible
}

async function handleConfirmRollback() {
  if (rollbackSubmitting.value || !rollbackTarget.value) {
    return
  }
  const target = rollbackTarget.value
  rollbackSubmitting.value = true
  rollbackError.value = ''
  try {
    const result = await rollbackSnapshotBatch(target.batchId)
    const message = formatRollbackMessage(result)
    const shortId = formatShortBatchId(result.batchId)
    if (result.fallbackToRootCount > 0) {
      ElMessage.warning(message)
      rollbackNotice.value = {
        type: 'warning',
        title: '回滚完成（部分节点已回退至根目录 /）',
        description: `批次 ${shortId}：${message}`
      }
    } else {
      ElMessage.success(message)
      rollbackNotice.value = {
        type: 'success',
        title: '操作快照已回滚',
        description: `批次 ${shortId}：${message}`
      }
    }
    rollbackVisible.value = false
    emit('rolled-back', result)
    await loadSnapshots()
    if (detailVisible.value && detailBatchId.value === result.batchId) {
      await detailDrawerRef.value?.refresh()
    }
  } catch (err) {
    rollbackError.value =
      err instanceof Error ? err.message : '回滚失败，节点状态可能已发生变更，请刷新后重试'
  } finally {
    rollbackSubmitting.value = false
  }
}

watch([opTypeFilter, statusFilter], () => {
  page.value = 1
  void loadSnapshots()
})

onMounted(() => {
  void loadSnapshots()
})

onBeforeUnmount(() => {
  clearSearchTimer()
})

defineExpose({
  refresh: loadSnapshots
})
</script>

<template>
  <div class="snapshot-panel">
    <el-alert
      v-if="rollbackNotice"
      :type="rollbackNotice.type"
      show-icon
      closable
      class="panel-alert"
      :title="rollbackNotice.title"
      :description="rollbackNotice.description"
      @close="rollbackNotice = null"
    />

    <div role="search" class="filter-bar" aria-label="筛选操作快照批次">
      <div class="filter-controls">
        <el-input
          v-model="keyword"
          class="keyword-input"
          clearable
          :prefix-icon="Search"
          placeholder="搜索批次号或节点名称/路径"
          aria-label="按批次号或节点名称路径搜索操作快照"
          @input="handleKeywordInput"
          @clear="handleSearchImmediate"
          @keyup.enter="handleSearchImmediate"
        />
        <el-select v-model="opTypeFilter" class="filter-select" aria-label="按操作类型筛选">
          <el-option label="全部操作" value="ALL" />
          <el-option
            v-for="option in OPERATION_TYPE_OPTIONS"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
        <el-select v-model="statusFilter" class="filter-select" aria-label="按快照状态筛选">
          <el-option label="全部状态" value="ALL" />
          <el-option
            v-for="option in SNAPSHOT_STATUS_OPTIONS"
            :key="option.value"
            :label="option.label"
            :value="option.value"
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
        <span class="total-hint" role="status" aria-live="polite">
          共 <strong>{{ pageData.total }}</strong> 个批次
        </span>
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loading"
          @click="loadSnapshots"
        >
          刷新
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
        <el-button native-type="button" size="small" @click="loadSnapshots">重新加载</el-button>
      </div>
    </el-alert>

    <el-empty
      v-if="!loading && !loadError && pageData.items.length === 0 && !hasActiveFilters"
      description="暂无操作快照记录，VFS 重命名、移动、软删除与回收站还原操作将自动生成可回滚快照。"
    />

    <el-empty
      v-else-if="!loading && !loadError && pageData.items.length === 0 && hasActiveFilters"
      description="当前筛选条件下没有匹配的快照批次。"
    >
      <el-button native-type="button" @click="handleResetFilters">重置筛选</el-button>
    </el-empty>

    <template v-else>
      <div
        class="table-container"
        tabindex="0"
        role="region"
        aria-label="操作快照批次列表"
      >
        <el-table
          v-loading="loading"
          :data="pageData.items"
          row-key="batchId"
          stripe
          style="inline-size: 100%"
        >
          <el-table-column label="操作类型" width="115">
            <template #default="{ row }">
              <el-tag
                size="small"
                effect="light"
                :type="getOperationTypeMeta(row.opType).tagType"
              >
                {{ getOperationTypeMeta(row.opType).label }}
              </el-tag>
            </template>
          </el-table-column>

          <el-table-column label="变更摘要与批次号" min-width="260">
            <template #default="{ row }">
              <div class="summary-cell">
                <span class="summary-headline" :title="formatSnapshotBatchHeadline(row)">
                  {{ formatSnapshotBatchHeadline(row) }}
                </span>
                <div class="cell-sub">
                  批次 <code class="batch-code" :title="row.batchId">{{ formatShortBatchId(row.batchId) }}</code>
                  · 涉及 {{ row.targetCount }} 项
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="快照状态" width="105">
            <template #default="{ row }">
              <el-tag
                size="small"
                effect="plain"
                :type="getSnapshotStatusMeta(row.status).tagType"
              >
                {{ getSnapshotStatusMeta(row.status).label }}
              </el-tag>
            </template>
          </el-table-column>

          <el-table-column label="可回滚状态" min-width="210">
            <template #default="{ row }">
              <el-tag v-if="row.rollbackable" size="small" effect="light" type="success">
                可一键回滚
              </el-tag>
              <div v-else class="rollback-disabled-cell">
                <el-tag size="small" effect="plain" type="info">不可回滚</el-tag>
                <el-tooltip :content="getNonRollbackReason(row)" placement="top">
                  <span class="reason-text">{{ getNonRollbackReason(row) }}</span>
                </el-tooltip>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作时间" width="180">
            <template #default="{ row }">
              <div class="time-cell">
                <span class="cell-time">{{ formatDateTime(row.createdAt) }}</span>
                <span v-if="row.rolledBackAt" class="cell-sub">
                  回滚于 {{ formatDateTime(row.rolledBackAt) }}
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="195" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button
                  link
                  type="primary"
                  native-type="button"
                  :icon="View"
                  :aria-label="`详情 ${formatSnapshotBatchHeadline(row)}`"
                  @click="openDetailDrawer(row)"
                >
                  详情
                </el-button>
                <el-button
                  v-if="row.rollbackable"
                  link
                  type="primary"
                  native-type="button"
                  :icon="RefreshLeft"
                  :disabled="rollbackSubmitting"
                  :aria-label="`一键回滚 ${formatSnapshotBatchHeadline(row)}`"
                  @click="openRollbackDialog(row)"
                >
                  一键回滚
                </el-button>
                <el-tooltip v-else :content="getNonRollbackReason(row)" placement="top">
                  <span class="action-tooltip-wrap">
                    <el-button
                      link
                      type="info"
                      native-type="button"
                      :icon="RefreshLeft"
                      disabled
                    >
                      一键回滚
                    </el-button>
                  </span>
                </el-tooltip>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div class="pagination-bar">
        <el-pagination
          :current-page="page"
          :page-size="pageSize"
          :page-sizes="PAGE_SIZE_OPTIONS"
          :total="pageData.total"
          :disabled="loading"
          background
          layout="total, sizes, prev, pager, next"
          @current-change="handlePageChange"
          @size-change="handlePageSizeChange"
        />
      </div>
    </template>

    <el-dialog
      :model-value="rollbackVisible"
      title="确认一键回滚操作快照"
      width="min(500px, 94vw)"
      append-to-body
      destroy-on-close
      :close-on-click-modal="!rollbackSubmitting"
      :close-on-press-escape="!rollbackSubmitting"
      :show-close="!rollbackSubmitting"
      @update:model-value="handleRollbackVisibleChange"
    >
      <template v-if="rollbackTarget">
        <div class="confirm-meta">
          <div class="confirm-meta-row">
            <el-tag
              size="small"
              effect="light"
              :type="getOperationTypeMeta(rollbackTarget.opType).tagType"
            >
              {{ getOperationTypeMeta(rollbackTarget.opType).label }}
            </el-tag>
            <strong class="confirm-headline">{{ formatSnapshotBatchHeadline(rollbackTarget) }}</strong>
          </div>
          <div class="confirm-meta-sub">
            批次 <code>{{ formatShortBatchId(rollbackTarget.batchId) }}</code>
            · 涉及 {{ rollbackTarget.targetCount }} 项
            · {{ formatDateTime(rollbackTarget.createdAt) }}
          </div>
        </div>

        <el-alert
          type="info"
          show-icon
          :closable="false"
          class="dialog-info"
          title="回滚影响说明"
          :description="getRollbackImpactText(rollbackTarget.opType)"
        />
      </template>

      <el-alert
        v-if="rollbackError"
        type="error"
        role="alert"
        :title="rollbackError"
        :closable="false"
        show-icon
        class="dialog-error"
      />

      <template #footer>
        <div class="dialog-footer">
          <el-button
            autofocus
            native-type="button"
            :disabled="rollbackSubmitting"
            @click="rollbackVisible = false"
          >
            取消
          </el-button>
          <el-button
            type="primary"
            native-type="button"
            :loading="rollbackSubmitting"
            @click="handleConfirmRollback"
          >
            确认回滚
          </el-button>
        </div>
      </template>
    </el-dialog>

    <SnapshotDetailDrawer
      ref="detailDrawerRef"
      v-model="detailVisible"
      :batch-id="detailBatchId"
      :rollback-busy="rollbackSubmitting"
      @request-rollback="handleDrawerRequestRollback"
    />
  </div>
</template>

<style scoped>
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
  inline-size: 240px;
  max-inline-size: 100%;
}

.filter-select {
  inline-size: 130px;
}

.total-hint {
  font-size: 0.84rem;
  color: var(--mcd-text-secondary);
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

.summary-cell,
.time-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-inline-size: 0;
}

.summary-headline {
  font-weight: 600;
  color: var(--mcd-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cell-sub {
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
}

.batch-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  color: var(--mcd-text-secondary);
}

.cell-time {
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.rollback-disabled-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  min-inline-size: 0;
}

.reason-text {
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-inline-size: 190px;
}

.action-tooltip-wrap {
  display: inline-flex;
}

.pagination-bar {
  display: flex;
  justify-content: flex-end;
  margin-block-start: 16px;
  overflow-x: auto;
}

.confirm-meta {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 14px;
  margin-block-end: 12px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.confirm-meta-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.confirm-headline {
  font-size: 0.92rem;
  color: var(--mcd-text-primary);
  word-break: break-word;
}

.confirm-meta-sub {
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
}

.dialog-info {
  margin-block-end: 8px;
}

.dialog-error {
  margin-block-start: 10px;
}

@media (max-width: 640px) {
  .keyword-input,
  .filter-select {
    inline-size: 100%;
  }

  .pagination-bar {
    justify-content: center;
  }
}
</style>
