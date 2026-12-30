<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {Refresh, Search} from '@element-plus/icons-vue'
import {
  DEFAULT_DEDUP_GROUP_PAGE_SIZE,
  listDedupGroups,
  type DedupGroupItemResponse,
  type DedupGroupPageResponse,
  type DedupGroupResponse,
  type DedupGroupStatusFilter,
  type DedupMatchType
} from '@/api/dedup'
import type {StorageSourceResponse} from '@/api/sources'
import type {VirtualNodeStatus} from '@/api/snapshots'
import {
  DEDUP_GROUP_SORT_OPTIONS,
  DEDUP_GROUP_STATUS_FILTER_OPTIONS,
  formatShortFingerprint,
  getDedupGroupStatusMeta,
  getDedupItemActionStatusMeta,
  getDedupMatchTypeMeta,
  type DedupGroupSortOption
} from '@/utils/dedup'
import {NODE_STATUS_META, hasWatchedFilterChanged, type StatusBadgeMeta} from '@/utils/recycleSnapshot'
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
  }>(),
  {
    sources: () => []
  }
)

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

let loadSeq = 0
let searchDebounceTimer: number | null = null
let isUnmounted = false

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
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const response = await listDedupGroups({
      taskId: props.taskId ?? undefined,
      keyword: keyword.value.trim() || undefined,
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

watch(
  () => props.taskId,
  () => {
    clearSearchTimer()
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
  isUnmounted = true
  clearSearchTimer()
})

defineExpose({
  refresh: loadGroups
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
        <span class="total-hint" role="status" aria-live="polite">
          共 <strong>{{ pageData.total }}</strong> 个冗余簇
        </span>
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loading"
          @click="loadGroups"
        >
          刷新列表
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
        v-else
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
            </div>
          </header>

          <div class="member-table-wrap">
            <table class="member-table">
              <caption class="visually-hidden">
                冗余簇 #{{ group.id }} 副本对比明细
              </caption>
              <thead>
                <tr>
                  <th scope="col">副本文件与逻辑路径</th>
                  <th scope="col">所属存储源与健康状态</th>
                  <th scope="col">节点状态</th>
                  <th scope="col">处置状态</th>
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
