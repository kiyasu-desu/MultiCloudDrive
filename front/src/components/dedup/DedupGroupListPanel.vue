<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {ElMessage} from 'element-plus'
import {Check, Close, Delete, Refresh, RefreshLeft, Search, View} from '@element-plus/icons-vue'
import {
  DEFAULT_DEDUP_GROUP_PAGE_SIZE,
  MAX_DEDUP_CLEAN_BATCH_SIZE,
  cleanDedupItems,
  listDedupGroups,
  type DedupCleanResponse,
  type DedupGroupItemResponse,
  type DedupGroupPageResponse,
  type DedupGroupResponse,
  type DedupGroupStatusFilter,
  type DedupMatchType
} from '@/api/dedup'
import type {StorageSourceResponse} from '@/api/sources'
import {rollbackSnapshotBatch, type VirtualNodeStatus} from '@/api/snapshots'
import type {VfsNodeResponse} from '@/api/vfs'
import VfsPreviewDialog from '@/components/vfs/VfsPreviewDialog.vue'
import DedupCleanConfirmDialog from './DedupCleanConfirmDialog.vue'
import {
  DEDUP_GROUP_SORT_OPTIONS,
  DEDUP_GROUP_STATUS_FILTER_OPTIONS,
  formatDedupCleanMessage,
  formatShortFingerprint,
  getDedupGroupStatusMeta,
  getDedupItemActionStatusMeta,
  getDedupItemPreviewGuard,
  getDedupItemSelectionGuard,
  getDedupMatchTypeMeta,
  pruneDedupSelection,
  selectRecommendedCleanItemIds,
  summarizeDedupSelection,
  toPreviewVfsNode,
  type DedupGroupSortOption,
  type DedupItemSelectionGuard,
  type DedupPreviewGuard,
  type DedupSelectionSummary,
  type DedupSmartSelectResult
} from '@/utils/dedup'
import {
  NODE_STATUS_META,
  formatRollbackMessage,
  formatShortBatchId,
  hasWatchedFilterChanged,
  type RecycleSnapshotTab,
  type StatusBadgeMeta
} from '@/utils/recycleSnapshot'
import {
  formatBytes,
  getHealthStatusMeta,
  getStorageTypeShortLabel
} from '@/utils/storageSource'

const ALL_SCOPE_VALUE = 'ALL'
const DEFAULT_SORT_KEY = DEDUP_GROUP_SORT_OPTIONS[0].value
const PAGE_SIZE_OPTIONS = [10, 20, 50]
const UNKNOWN_NODE_STATUS_META: StatusBadgeMeta = {label: '未知', tagType: 'info'}

const props = withDefaults(
  defineProps<{
    taskId: number | null
    sources?: StorageSourceResponse[]
    scanning?: boolean
  }>(),
  {
    sources: () => [],
    scanning: false
  }
)

const emit = defineEmits<{
  'selection-change': [payload: {itemIds: number[]; summary: DedupSelectionSummary}]
  'clean-busy-change': [busy: boolean]
  'open-recycle-tab': [tab: RecycleSnapshotTab]
}>()

const pageData = ref<DedupGroupPageResponse>({
  task: null,
  summary: {
    totalGroups: 0,
    pendingGroups: 0,
    resolvedGroups: 0,
    initialReclaimableBytes: 0,
    remainingReclaimableBytes: 0
  },
  page: 1,
  pageSize: DEFAULT_DEDUP_GROUP_PAGE_SIZE,
  total: 0,
  items: []
})
const loading = ref(false)
const loadError = ref('')

const keyword = ref('')
const storageSourceFilter = ref<'ALL' | number>(ALL_SCOPE_VALUE)
const statusFilter = ref<DedupGroupStatusFilter>('ALL')
const sortKey = ref<string>(DEFAULT_SORT_KEY)
const page = ref(1)
const pageSize = ref(DEFAULT_DEDUP_GROUP_PAGE_SIZE)
const selectedItemIds = ref<number[]>([])
const previewVisible = ref(false)
const previewNode = ref<VfsNodeResponse | null>(null)
const cleanDialogVisible = ref(false)
const pendingCleanItemIds = ref<number[]>([])
const pendingCleanSummary = ref<DedupSelectionSummary | null>(null)
const cleanSubmitting = ref(false)
const cleanError = ref('')
const recentClean = ref<DedupCleanResponse | null>(null)
const undoSubmitting = ref(false)
const undoError = ref('')

let loadSeq = 0
let searchDebounceTimer: number | null = null
let lastQueriedKeyword = ''
let isUnmounted = false

function createEmptyPageData(currentPageSize: number): DedupGroupPageResponse {
  return {
    task: null,
    summary: {
      totalGroups: 0,
      pendingGroups: 0,
      resolvedGroups: 0,
      initialReclaimableBytes: 0,
      remainingReclaimableBytes: 0
    },
    page: 1,
    pageSize: currentPageSize,
    total: 0,
    items: []
  }
}

function closeCleanDialogIfIdle() {
  if (cleanSubmitting.value) return
  cleanDialogVisible.value = false
  pendingCleanItemIds.value = []
  pendingCleanSummary.value = null
  cleanError.value = ''
}

const activeSort = computed<DedupGroupSortOption>(
  () => DEDUP_GROUP_SORT_OPTIONS.find((item) => item.value === sortKey.value) ?? DEDUP_GROUP_SORT_OPTIONS[0]
)

const hasActiveFilters = computed(
  () =>
    keyword.value.trim().length > 0 ||
    storageSourceFilter.value !== ALL_SCOPE_VALUE ||
    statusFilter.value !== 'ALL' ||
    sortKey.value !== DEFAULT_SORT_KEY
)

const summary = computed(() => pageData.value.summary)
const selectedSet = computed(() => new Set(selectedItemIds.value))
const selectionSummary = computed(() =>
  summarizeDedupSelection(selectedItemIds.value, pageData.value.items, MAX_DEDUP_CLEAN_BATCH_SIZE)
)
const cleanLocked = computed(
  () => props.scanning || cleanSubmitting.value || undoSubmitting.value
)
const interactionLocked = computed(() => loading.value || cleanLocked.value)
const canSmartSelect = computed(
  () => !interactionLocked.value && pageData.value.items.length > 0
)

function getNodeStatusMetaSafe(status: VirtualNodeStatus | string | null | undefined): StatusBadgeMeta {
  if (!status || !Object.prototype.hasOwnProperty.call(NODE_STATUS_META, status)) {
    return UNKNOWN_NODE_STATUS_META
  }
  return NODE_STATUS_META[status as VirtualNodeStatus]
}

function getSourceOptionLabel(source: StorageSourceResponse): string {
  return `${source.name}（${getStorageTypeShortLabel(source.sourceType)}）`
}

function clearSearchTimer() {
  if (searchDebounceTimer !== null) {
    window.clearTimeout(searchDebounceTimer)
    searchDebounceTimer = null
  }
}

async function loadGroups() {
  clearSearchTimer()
  lastQueriedKeyword = keyword.value.trim()
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const response = await listDedupGroups({
      taskId: props.taskId ?? undefined,
      keyword: lastQueriedKeyword || undefined,
      storageSourceId: storageSourceFilter.value === ALL_SCOPE_VALUE ? undefined : storageSourceFilter.value,
      status: statusFilter.value,
      sortBy: activeSort.value.sortBy,
      sortOrder: activeSort.value.sortOrder,
      page: page.value,
      pageSize: pageSize.value
    })
    if (seq !== loadSeq || isUnmounted) return
    if (response.total > 0 && response.items.length === 0 && page.value > 1) {
      page.value = Math.max(1, Math.ceil(response.total / pageSize.value))
      await loadGroups()
      return
    }
    pageData.value = response
    page.value = response.page
    pageSize.value = response.pageSize
    resetSelectionAndPreview()
    closeCleanDialogIfIdle()
  } catch (err) {
    if (seq !== loadSeq || isUnmounted) return
    loadError.value = err instanceof Error ? err.message : '加载冗余簇列表失败，请检查后端服务状态'
  } finally {
    if (!isUnmounted && seq === loadSeq) {
      loading.value = false
    }
  }
}

function handleKeywordInput() {
  clearSearchTimer()
  if (keyword.value.trim() === lastQueriedKeyword) {
    return
  }
  searchDebounceTimer = window.setTimeout(() => {
    page.value = 1
    void loadGroups()
  }, 250)
}

function handleSearchImmediate() {
  clearSearchTimer()
  page.value = 1
  void loadGroups()
}

function handleStorageSourceChange(value: string | number) {
  if (value === ALL_SCOPE_VALUE || value === '') {
    storageSourceFilter.value = ALL_SCOPE_VALUE
    return
  }
  const parsed = Number(value)
  storageSourceFilter.value = Number.isFinite(parsed) && parsed > 0 ? parsed : ALL_SCOPE_VALUE
}

function handleResetFilters() {
  clearSearchTimer()
  const willTriggerWatch = hasWatchedFilterChanged(
    {
      storageSourceFilter: storageSourceFilter.value,
      statusFilter: statusFilter.value,
      sortKey: sortKey.value
    },
    {
      storageSourceFilter: ALL_SCOPE_VALUE,
      statusFilter: 'ALL',
      sortKey: DEFAULT_SORT_KEY
    }
  )
  keyword.value = ''
  storageSourceFilter.value = ALL_SCOPE_VALUE
  statusFilter.value = 'ALL'
  sortKey.value = DEFAULT_SORT_KEY
  page.value = 1
  if (!willTriggerWatch) {
    void loadGroups()
  }
}

function handlePageChange(nextPage: number) {
  if (nextPage === page.value) return
  page.value = nextPage
  void loadGroups()
}

function handlePageSizeChange(nextSize: number) {
  if (nextSize === pageSize.value) return
  pageSize.value = nextSize
  page.value = 1
  void loadGroups()
}

function getMatchTypeMeta(matchType: DedupMatchType | string | null | undefined) {
  return getDedupMatchTypeMeta(matchType)
}

function getGroupStatusMeta(status: DedupGroupResponse['groupStatus'] | string | null | undefined) {
  return getDedupGroupStatusMeta(status)
}

function getItemActionStatusMeta(actionStatus: DedupGroupItemResponse['actionStatus'] | string | null | undefined) {
  return getDedupItemActionStatusMeta(actionStatus)
}

function emitSelectionChange() {
  emit('selection-change', {
    itemIds: [...selectedItemIds.value],
    summary: selectionSummary.value
  })
}

function resetSelectionAndPreview() {
  const hadSelection = selectedItemIds.value.length > 0
  selectedItemIds.value = []
  previewVisible.value = false
  previewNode.value = null
  if (hadSelection) {
    emitSelectionChange()
  }
}

function isItemSelected(itemId: number): boolean {
  return selectedSet.value.has(itemId)
}

function getSelectionGuard(
  group: DedupGroupResponse,
  item: DedupGroupItemResponse
): DedupItemSelectionGuard {
  return getDedupItemSelectionGuard(group, item, selectedItemIds.value)
}

function handleToggleSelection(itemId: number, checked: boolean) {
  if (interactionLocked.value) return
  const next = checked
    ? [...selectedItemIds.value, itemId]
    : selectedItemIds.value.filter((id) => id !== itemId)
  selectedItemIds.value = pruneDedupSelection(next, pageData.value.items)
  emitSelectionChange()
}

function handleSmartSelect() {
  if (interactionLocked.value) return
  const result = selectRecommendedCleanItemIds(pageData.value.items, MAX_DEDUP_CLEAN_BATCH_SIZE)
  const pruned = pruneDedupSelection(result.itemIds, pageData.value.items)
  if (pruned.length === 0) {
    ElMessage.info('当前页没有可智能选中的非推荐冗余副本')
    return
  }
  selectedItemIds.value = pruned
  emitSelectionChange()
  if (result.truncatedByLimit) {
    ElMessage.warning(
      `单次批量清理最多支持 ${MAX_DEDUP_CLEAN_BATCH_SIZE} 项，已按上限选中，跳过 ${result.skippedByLimitCount} 项`
    )
  }
}

function handleClearSelection() {
  if (selectedItemIds.value.length === 0 || interactionLocked.value) return
  selectedItemIds.value = []
  emitSelectionChange()
}

function isSelectionChoiceDisabled(group: DedupGroupResponse, item: DedupGroupItemResponse): boolean {
  return interactionLocked.value || getSelectionGuard(group, item).disabled
}

function getSelectionChoiceReason(
  group: DedupGroupResponse,
  item: DedupGroupItemResponse
): string | undefined {
  const guard = getSelectionGuard(group, item)
  if (guard.reason) return guard.reason
  if (loading.value) return '正在加载冗余簇列表，请稍候'
  return cleanLocked.value ? '当前正在执行扫描或清理操作，暂不可变更勾选' : undefined
}

function resolveGroupCleanSelection(group: DedupGroupResponse): DedupSmartSelectResult {
  const result = selectRecommendedCleanItemIds([group], MAX_DEDUP_CLEAN_BATCH_SIZE)
  const pruned = pruneDedupSelection(result.itemIds, [group])
  return {
    itemIds: pruned,
    truncatedByLimit: result.truncatedByLimit,
    skippedByLimitCount: result.skippedByLimitCount
  }
}

function getGroupCleanItemIds(group: DedupGroupResponse): number[] {
  return resolveGroupCleanSelection(group).itemIds
}

function canCleanGroup(group: DedupGroupResponse): boolean {
  return group.activeFileCount >= 2 && getGroupCleanItemIds(group).length > 0
}

function getGroupCleanGuard(group: DedupGroupResponse): string | null {
  if (group.activeFileCount < 2) return '该冗余簇仅剩 1 份活跃副本，禁止整组全删'
  if (!canCleanGroup(group)) return '暂无可清理的非推荐活跃副本'
  if (loading.value) return '正在加载冗余簇列表，请稍候'
  if (props.scanning) return '查重扫描执行中，暂不可清理冗余副本'
  if (cleanSubmitting.value) return '正在执行冗余副本安全清理，请稍候'
  if (undoSubmitting.value) return '正在撤销清理回滚，请稍候'
  return null
}

function openCleanDialog(itemIds: number[], summary: DedupSelectionSummary) {
  pendingCleanItemIds.value = [...itemIds]
  pendingCleanSummary.value = summary
  cleanError.value = ''
  cleanDialogVisible.value = true
}

function handleOpenSelectionClean() {
  if (interactionLocked.value) return
  if (props.scanning) {
    ElMessage.warning('查重扫描执行中，暂不可清理冗余副本')
    return
  }
  if (selectedItemIds.value.length > MAX_DEDUP_CLEAN_BATCH_SIZE) {
    const message = `单次批量清理最多支持 ${MAX_DEDUP_CLEAN_BATCH_SIZE} 项，请取消部分勾选后重试`
    ElMessage.warning(message)
    return
  }
  const summary = selectionSummary.value
  if (!summary.canSubmit) {
    ElMessage.warning(summary.blockingReason ?? '请先勾选待清理的冗余副本')
    return
  }
  openCleanDialog(selectedItemIds.value, snapshotSummary(summary))
}

function snapshotSummary(summary: DedupSelectionSummary): DedupSelectionSummary {
  return {...summary, violatedGroupIds: [...summary.violatedGroupIds]}
}

function handleOpenGroupClean(group: DedupGroupResponse) {
  if (interactionLocked.value) return
  if (props.scanning) {
    ElMessage.warning('查重扫描执行中，暂不可清理冗余副本')
    return
  }
  const result = resolveGroupCleanSelection(group)
  const itemIds = result.itemIds
  if (itemIds.length === 0) {
    ElMessage.info('该冗余簇暂无可清理的非推荐活跃副本')
    return
  }
  if (result.truncatedByLimit) {
    ElMessage.warning(
      `单次批量清理最多支持 ${MAX_DEDUP_CLEAN_BATCH_SIZE} 项，已按上限选取本组前 ${itemIds.length} 项，剩余 ${result.skippedByLimitCount} 项请分批清理`
    )
  }
  const summary = summarizeDedupSelection(itemIds, [group], MAX_DEDUP_CLEAN_BATCH_SIZE)
  if (!summary.canSubmit) {
    ElMessage.warning(summary.blockingReason ?? '当前无法清理该冗余簇')
    return
  }
  openCleanDialog(itemIds, snapshotSummary(summary))
}

function handleCleanDialogVisibleChange(nextVisible: boolean) {
  if (!nextVisible && cleanSubmitting.value) return
  cleanDialogVisible.value = nextVisible
  if (!nextVisible) {
    pendingCleanItemIds.value = []
    pendingCleanSummary.value = null
    cleanError.value = ''
  }
}

async function handleConfirmClean() {
  if (cleanSubmitting.value || props.scanning || loading.value) return
  const itemIds = pendingCleanItemIds.value
  const summary = pendingCleanSummary.value
  if (!summary || itemIds.length === 0) return
  if (itemIds.length > MAX_DEDUP_CLEAN_BATCH_SIZE) {
    cleanError.value = `单次批量清理最多支持 ${MAX_DEDUP_CLEAN_BATCH_SIZE} 项，请取消部分勾选后重试`
    ElMessage.warning(cleanError.value)
    return
  }
  if (!summary.canSubmit) {
    cleanError.value = summary.blockingReason ?? '当前选择不满足安全清理条件'
    return
  }
  cleanSubmitting.value = true
  cleanError.value = ''
  emit('clean-busy-change', true)
  try {
    const result = await cleanDedupItems({itemIds: [...itemIds]})
    if (isUnmounted) return
    ElMessage.success(formatDedupCleanMessage(result))
    recentClean.value = result
    undoError.value = ''
    cleanDialogVisible.value = false
    pendingCleanItemIds.value = []
    pendingCleanSummary.value = null
    resetSelectionAndPreview()
    await loadGroups()
  } catch (err) {
    if (isUnmounted) return
    cleanError.value = err instanceof Error ? err.message : '安全清理失败，请稍后重试'
  } finally {
    cleanSubmitting.value = false
    if (!isUnmounted) {
      emit('clean-busy-change', false)
    }
  }
}

async function handleUndoClean() {
  if (!recentClean.value || interactionLocked.value) return
  const batchId = recentClean.value.batchId
  undoSubmitting.value = true
  undoError.value = ''
  emit('clean-busy-change', true)
  try {
    const result = await rollbackSnapshotBatch(batchId)
    if (isUnmounted) return
    recentClean.value = null
    const message = formatRollbackMessage(result)
    if (result.fallbackToRootCount > 0) {
      ElMessage.warning(message)
    } else {
      ElMessage.success(message)
    }
    resetSelectionAndPreview()
    await loadGroups()
  } catch (err) {
    if (isUnmounted) return
    undoError.value =
      err instanceof Error ? err.message : '撤销清理回滚失败，请前往操作快照页重试'
  } finally {
    undoSubmitting.value = false
    if (!isUnmounted) {
      emit('clean-busy-change', false)
    }
  }
}

function dismissRecentClean() {
  if (undoSubmitting.value) return
  recentClean.value = null
  undoError.value = ''
}

function goToRecycleTab(tab: RecycleSnapshotTab) {
  emit('open-recycle-tab', tab)
}

function getPreviewGuard(item: DedupGroupItemResponse): DedupPreviewGuard {
  return getDedupItemPreviewGuard(item)
}

function handlePreviewItem(item: DedupGroupItemResponse, group: DedupGroupResponse) {
  const guard = getDedupItemPreviewGuard(item)
  if (!guard.previewable) {
    if (guard.reason) {
      ElMessage.warning(guard.reason)
    }
    return
  }
  previewNode.value = toPreviewVfsNode(item, group.fileSize)
  previewVisible.value = true
}

function handlePreviewVisibleChange(nextVisible: boolean) {
  previewVisible.value = nextVisible
  if (!nextVisible) {
    previewNode.value = null
  }
}

watch(
  () => props.taskId,
  () => {
    clearSearchTimer()
    resetSelectionAndPreview()
    closeCleanDialogIfIdle()
    recentClean.value = null
    undoError.value = ''
    loadError.value = ''
    pageData.value = createEmptyPageData(pageSize.value)
    page.value = 1
    void loadGroups()
  }
)

watch([storageSourceFilter, statusFilter, sortKey], () => {
  page.value = 1
  void loadGroups()
})

onMounted(() => {
  void loadGroups()
})

onBeforeUnmount(() => {
  const wasBusy = cleanSubmitting.value || undoSubmitting.value
  isUnmounted = true
  clearSearchTimer()
  if (wasBusy) {
    emit('clean-busy-change', false)
  }
})

defineExpose({
  refresh: loadGroups,
  clearSelection: handleClearSelection
})
</script>

<template>
  <div class="dedup-group-panel">
    <div v-if="pageData.task" class="summary-strip" role="region" aria-label="任务冗余簇实时汇总">
      <div class="summary-tile">
        <span class="summary-label">冗余簇总数</span>
        <strong class="summary-value">{{ summary.totalGroups }}</strong>
      </div>
      <div class="summary-tile">
        <span class="summary-label">待处理冗余簇</span>
        <strong class="summary-value">{{ summary.pendingGroups }}</strong>
      </div>
      <div class="summary-tile">
        <span class="summary-label">已解决冗余簇</span>
        <strong class="summary-value">{{ summary.resolvedGroups }}</strong>
      </div>
      <div class="summary-tile">
        <span class="summary-label">剩余可释放空间</span>
        <strong class="summary-value">{{ formatBytes(summary.remainingReclaimableBytes) }}</strong>
        <span class="summary-hint">初始可释放 {{ formatBytes(summary.initialReclaimableBytes) }}</span>
      </div>
    </div>

    <div
      v-if="recentClean && recentClean.taskId === props.taskId"
      class="undo-banner"
      role="status"
      aria-live="polite"
    >
      <div class="undo-banner-main">
        <div class="undo-banner-text">
          <span>{{ formatDedupCleanMessage(recentClean) }}</span>
          <el-tag size="small" type="info" effect="plain" :title="recentClean.batchId">
            批次 {{ formatShortBatchId(recentClean.batchId) }}
          </el-tag>
        </div>
        <p v-if="undoError" class="undo-banner-error" role="alert">
          {{ undoError }}
        </p>
      </div>
      <div class="undo-banner-actions">
        <el-button
          native-type="button"
          size="small"
          type="warning"
          plain
          :icon="RefreshLeft"
          :loading="undoSubmitting"
          :disabled="interactionLocked"
          @click="handleUndoClean"
        >
          立即撤销
        </el-button>
        <el-button
          native-type="button"
          size="small"
          link
          type="primary"
          :disabled="undoSubmitting"
          @click="goToRecycleTab('recycle')"
        >
          前往回收站
        </el-button>
        <el-button
          native-type="button"
          size="small"
          link
          type="primary"
          :disabled="undoSubmitting"
          @click="goToRecycleTab('snapshots')"
        >
          查看操作快照
        </el-button>
        <el-button
          native-type="button"
          size="small"
          link
          :icon="Close"
          :disabled="undoSubmitting"
          aria-label="关闭撤销提示"
          @click="dismissRecentClean"
        />
      </div>
    </div>

    <div role="search" class="filter-bar">
      <div class="filter-controls">
        <el-input
          v-model="keyword"
          class="keyword-input"
          clearable
          :prefix-icon="Search"
          placeholder="搜索文件名、逻辑路径或 SHA-256 指纹"
          aria-label="按文件名、逻辑路径或指纹搜索冗余簇"
          @input="handleKeywordInput"
          @clear="handleSearchImmediate"
          @keyup.enter="handleSearchImmediate"
        />
        <el-select
          :model-value="storageSourceFilter"
          class="filter-select"
          aria-label="按存储源筛选冗余簇"
          @update:model-value="handleStorageSourceChange"
        >
          <el-option label="全部存储源" :value="ALL_SCOPE_VALUE" />
          <el-option
            v-for="source in props.sources"
            :key="source.id"
            :label="getSourceOptionLabel(source)"
            :value="source.id"
          />
        </el-select>
        <el-select v-model="statusFilter" class="filter-select" aria-label="按冗余簇状态筛选">
          <el-option
            v-for="option in DEDUP_GROUP_STATUS_FILTER_OPTIONS"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
        <el-select v-model="sortKey" class="sort-select" aria-label="冗余簇排序方式">
          <el-option
            v-for="option in DEDUP_GROUP_SORT_OPTIONS"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
        <el-button
          v-if="hasActiveFilters"
          link
          type="primary"
          native-type="button"
          @click="handleResetFilters"
        >
          重置筛选
        </el-button>
      </div>
      <div class="toolbar-actions">
        <el-button
          v-if="pageData.items.length > 0"
          plain
          type="primary"
          native-type="button"
          :icon="Check"
          :disabled="!canSmartSelect"
          @click="handleSmartSelect"
        >
          智能选中本页非推荐项
        </el-button>
        <span class="total-hint" role="status" aria-live="polite">
          共 <strong>{{ pageData.total }}</strong> 个冗余簇
        </span>
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loading"
          :disabled="cleanLocked"
          @click="loadGroups"
        >
          刷新列表
        </el-button>
      </div>
    </div>

    <div
      v-if="selectedItemIds.length > 0"
      class="selection-bar"
      role="status"
      aria-live="polite"
    >
      <span class="selection-copy">
        已选 <strong>{{ selectionSummary.selectedCount }}</strong> 项，涉及
        <strong>{{ selectionSummary.affectedGroupCount }}</strong> 个冗余簇，{{
          selectionSummary.isUpperBoundEstimate ? '至多可释放' : '预计可释放'
        }}
        <strong>{{ formatBytes(selectionSummary.estimatedReclaimableBytes) }}</strong>
        <span v-if="selectionSummary.isUpperBoundEstimate">
          （含共享物理对象，以实际清理核算为准）
        </span>
        <span v-if="selectionSummary.blockingReason" class="selection-warning">
          · {{ selectionSummary.blockingReason }}
        </span>
      </span>
      <div class="selection-actions">
        <el-button
          size="small"
          type="danger"
          plain
          native-type="button"
          :icon="Delete"
          :loading="cleanSubmitting"
          :disabled="!selectionSummary.canSubmit || interactionLocked"
          @click="handleOpenSelectionClean"
        >
          安全清理选中项（{{ selectionSummary.selectedCount }}）
        </el-button>
        <el-button
          size="small"
          native-type="button"
          :disabled="interactionLocked"
          @click="handleClearSelection"
        >
          取消勾选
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
      <el-button native-type="button" size="small" @click="loadGroups">重新加载</el-button>
    </el-alert>

    <template v-if="!loading && !loadError && pageData.items.length === 0">
      <el-empty
        v-if="!pageData.task"
        description="当前暂无已完成查重任务，请先发起一次跨源精确查重扫描。"
      />
      <el-empty
        v-else-if="!hasActiveFilters"
        description="本次查重未发现可展示的重复文件冗余簇。"
      />
      <el-empty v-else description="当前筛选条件下没有匹配的冗余簇。">
        <el-button native-type="button" @click="handleResetFilters">重置筛选</el-button>
      </el-empty>
    </template>

    <template v-else>
      <p
        v-if="loading && pageData.items.length === 0"
        class="loading-hint"
        role="status"
        aria-live="polite"
      >
        正在加载冗余簇对比列表…
      </p>

      <div
        v-else-if="pageData.items.length > 0"
        class="group-list"
        role="region"
        aria-label="冗余簇副本对比列表"
        :aria-busy="loading"
        :class="{'is-refreshing': loading}"
      >
        <article
          v-for="group in pageData.items"
          :key="group.id"
          class="group-card"
          :data-group-id="group.id"
        >
          <header class="group-head">
            <div class="group-title">
              <el-tag size="small" effect="light" :type="getMatchTypeMeta(group.matchType).tagType">
                {{ getMatchTypeMeta(group.matchType).label }}
              </el-tag>
              <el-tag size="small" effect="plain" :type="getGroupStatusMeta(group.groupStatus).tagType">
                {{ getGroupStatusMeta(group.groupStatus).label }}
              </el-tag>
              <span class="fingerprint" :title="group.fingerprint">
                指纹：<code>{{ formatShortFingerprint(group.fingerprint) }}</code>
              </span>
            </div>
            <div class="group-metrics">
              <span class="group-metric">
                单文件 <strong>{{ formatBytes(group.fileSize) }}</strong>
              </span>
              <span class="group-metric">
                活跃副本 <strong>{{ group.activeFileCount }}</strong> / {{ group.fileCount }} 份
              </span>
              <span class="group-metric">
                剩余可释放 <strong>{{ formatBytes(group.remainingReclaimableBytes) }}</strong>
              </span>
              <el-button
                size="small"
                type="danger"
                plain
                native-type="button"
                :icon="Delete"
                :disabled="interactionLocked || !canCleanGroup(group)"
                :title="getGroupCleanGuard(group) ?? undefined"
                :aria-label="`清理冗余簇 #${group.id} 的非推荐副本`"
                @click="handleOpenGroupClean(group)"
              >
                清理本组副本
              </el-button>
            </div>
          </header>

          <div class="member-table-wrap">
            <table class="member-table">
              <caption class="visually-hidden">
                冗余簇 #{{ group.id }} 副本对比明细
              </caption>
              <thead>
                <tr>
                  <th scope="col">清理勾选</th>
                  <th scope="col">副本文件与逻辑路径</th>
                  <th scope="col">所属存储源与健康状态</th>
                  <th scope="col">节点状态</th>
                  <th scope="col">处置状态</th>
                  <th scope="col">在线预览</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="item in group.items"
                  :key="item.itemId"
                  class="member-row"
                  :class="{'is-inactive': item.nodeStatus !== 'ACTIVE'}"
                  :data-item-id="item.itemId"
                >
                  <td>
                    <el-checkbox
                      :model-value="isItemSelected(item.itemId)"
                      :disabled="isSelectionChoiceDisabled(group, item)"
                      :title="getSelectionChoiceReason(group, item)"
                      :aria-label="`选择清理 ${item.fileName}`"
                      @change="(checked: boolean) => handleToggleSelection(item.itemId, checked)"
                    />
                  </td>
                  <td>
                    <div class="member-title">
                      <span class="member-name">{{ item.fileName }}</span>
                      <el-tag
                        v-if="item.recommended"
                        size="small"
                        effect="light"
                        type="success"
                      >
                        推荐保留
                      </el-tag>
                    </div>
                    <code class="member-path" :title="item.logicalPath">{{ item.logicalPath }}</code>
                  </td>
                  <td>
                    <div class="source-cell">
                      <span class="source-name">{{ item.storageSourceName || '--' }}</span>
                      <el-tag
                        v-if="item.storageSourceType"
                        size="small"
                        effect="plain"
                      >
                        {{ getStorageTypeShortLabel(item.storageSourceType) }}
                      </el-tag>
                    </div>
                    <div class="health-cell">
                      <el-tag
                        size="small"
                        effect="light"
                        :type="getHealthStatusMeta(item.storageHealthStatus).tagType"
                      >
                        {{ getHealthStatusMeta(item.storageHealthStatus).symbol }}
                        {{ getHealthStatusMeta(item.storageHealthStatus).label }}
                      </el-tag>
                    </div>
                  </td>
                  <td>
                    <el-tag
                      size="small"
                      effect="light"
                      :type="getNodeStatusMetaSafe(item.nodeStatus).tagType"
                    >
                      {{ getNodeStatusMetaSafe(item.nodeStatus).label }}
                    </el-tag>
                  </td>
                  <td>
                    <el-tag
                      size="small"
                      effect="plain"
                      :type="getItemActionStatusMeta(item.actionStatus).tagType"
                    >
                      {{ getItemActionStatusMeta(item.actionStatus).label }}
                    </el-tag>
                  </td>
                  <td>
                    <el-button
                      link
                      type="primary"
                      native-type="button"
                      :icon="View"
                      :disabled="!getPreviewGuard(item).previewable"
                      :title="getPreviewGuard(item).reason ?? undefined"
                      :aria-label="`预览 ${item.fileName}`"
                      @click="handlePreviewItem(item, group)"
                    >
                      预览
                    </el-button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </article>
      </div>

      <div v-if="pageData.total > 0" class="pagination-bar">
        <el-pagination
          :current-page="page"
          :page-size="pageSize"
          :page-sizes="PAGE_SIZE_OPTIONS"
          :total="pageData.total"
          layout="total, sizes, prev, pager, next"
          background
          @current-change="handlePageChange"
          @size-change="handlePageSizeChange"
        />
      </div>
    </template>

    <VfsPreviewDialog
      :model-value="previewVisible"
      :node="previewNode"
      @update:model-value="handlePreviewVisibleChange"
    />

    <DedupCleanConfirmDialog
      v-if="pendingCleanSummary"
      :model-value="cleanDialogVisible"
      :selected-count="pendingCleanSummary.selectedCount"
      :affected-group-count="pendingCleanSummary.affectedGroupCount"
      :estimated-reclaimable-bytes="pendingCleanSummary.estimatedReclaimableBytes"
      :is-upper-bound-estimate="pendingCleanSummary.isUpperBoundEstimate"
      :submitting="cleanSubmitting"
      :disabled="interactionLocked"
      :error="cleanError"
      @update:model-value="handleCleanDialogVisibleChange"
      @confirm="handleConfirmClean"
    />
  </div>
</template>

<style scoped>
.dedup-group-panel {
  display: grid;
  gap: 14px;
}

.summary-strip {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 12px;
}

.summary-tile {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
  min-inline-size: 0;
}

.summary-label {
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
}

.summary-value {
  font-size: 1.2rem;
  font-weight: 700;
  color: var(--mcd-text-primary);
}

.summary-hint {
  font-size: 0.74rem;
  color: var(--mcd-text-muted);
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.filter-controls,
.toolbar-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.keyword-input {
  inline-size: 260px;
  max-inline-size: 100%;
}

.filter-select {
  inline-size: 160px;
}

.sort-select {
  inline-size: 190px;
}

.total-hint {
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.selection-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 14px;
  border: 1px solid #bfdbfe;
  border-radius: 6px;
  background-color: var(--mcd-accent-soft);
  font-size: 0.84rem;
  color: var(--mcd-text-primary);
}

.selection-copy {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.selection-warning {
  color: #b45309;
  font-weight: 600;
}

.selection-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.undo-banner {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 14px;
  padding: 10px 14px;
  border: 1px solid #fde68a;
  border-radius: 6px;
  background-color: #fffbeb;
  font-size: 0.85rem;
  color: var(--mcd-text-primary);
}

.undo-banner-main {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-inline-size: 0;
}

.undo-banner-text,
.undo-banner-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.undo-banner-error {
  margin: 0;
  font-size: 0.8rem;
  color: #b91c1c;
}

.panel-alert {
  margin: 0;
}

.loading-hint {
  margin: 0;
  padding: 28px 12px;
  text-align: center;
  font-size: 0.88rem;
  color: var(--mcd-text-muted);
}

.group-list {
  display: grid;
  gap: 14px;
}

.group-list.is-refreshing {
  opacity: 0.72;
}

.group-card {
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-surface);
  overflow: clip;
}

.group-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 14px;
  padding: 10px 14px;
  border-block-end: 1px solid var(--mcd-border);
  background-color: var(--mcd-bg-page);
}

.group-title,
.group-metrics {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.group-metrics {
  justify-content: flex-end;
}

.group-metric {
  font-size: 0.8rem;
  color: var(--mcd-text-secondary);
}

.group-metric strong {
  color: var(--mcd-text-primary);
}

.fingerprint {
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
}

.fingerprint code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  color: var(--mcd-text-secondary);
}

.member-table-wrap {
  inline-size: 100%;
  overflow-x: auto;
}

.member-table {
  inline-size: 100%;
  border-collapse: collapse;
  font-size: 0.82rem;
}

.member-table th,
.member-table td {
  padding: 10px 14px;
  border-block-end: 1px solid var(--mcd-border);
  text-align: start;
  vertical-align: top;
}

.member-table tr:last-child td {
  border-block-end: 0;
}

.member-table th {
  font-size: 0.76rem;
  font-weight: 600;
  color: var(--mcd-text-muted);
  white-space: nowrap;
}

.member-row.is-inactive {
  background-color: var(--mcd-bg-page);
  color: var(--mcd-text-muted);
}

.member-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-block-end: 4px;
}

.member-name {
  font-weight: 600;
  color: var(--mcd-text-primary);
  word-break: break-word;
}

.member-row.is-inactive .member-name {
  color: var(--mcd-text-muted);
}

.member-path {
  display: block;
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
  word-break: break-all;
}

.source-cell,
.health-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.health-cell {
  margin-block-start: 4px;
}

.source-name {
  color: var(--mcd-text-primary);
}

.pagination-bar {
  display: flex;
  justify-content: flex-end;
}

@media (max-width: 640px) {
  .keyword-input,
  .filter-select,
  .sort-select {
    inline-size: 100%;
  }
}
</style>
