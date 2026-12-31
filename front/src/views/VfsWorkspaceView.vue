<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {useRoute, useRouter} from 'vue-router'
import {ElMessage} from 'element-plus'
import {
  ArrowLeft,
  Close,
  Delete,
  Document,
  Download,
  EditPen,
  Folder,
  FolderAdd,
  FolderOpened,
  Headset,
  Picture,
  Rank,
  Refresh,
  RefreshLeft,
  Search,
  Tickets,
  Upload,
  VideoCamera,
  View
} from '@element-plus/icons-vue'
import {ApiError} from '@/api/http'
import {
  MAX_RECYCLE_BATCH_SIZE,
  softDeleteNodes,
  type RecycleSoftDeleteResponse
} from '@/api/recycle'
import {rollbackSnapshotBatch} from '@/api/snapshots'
import {
  createVfsDirectory,
  listVfsChildren,
  renameVfsNode,
  type BreadcrumbItem,
  type VfsMutationResponse,
  type VfsNodeResponse,
  type VfsSortField,
  type VfsSortOrder,
  type VirtualNodeType
} from '@/api/vfs'
import VfsMoveDialog from '@/components/vfs/VfsMoveDialog.vue'
import VfsPreviewDialog from '@/components/vfs/VfsPreviewDialog.vue'
import VfsUploadDialog from '@/components/vfs/VfsUploadDialog.vue'
import {
  formatRollbackMessage,
  formatShortBatchId,
  formatSoftDeleteMessage,
  hasWatchedFilterChanged,
  type RecycleSnapshotTab
} from '@/utils/recycleSnapshot'
import {
  formatBytes,
  formatDateTime,
  getHealthStatusMeta,
  getStorageTypeShortLabel
} from '@/utils/storageSource'
import {
  MAX_VFS_NODE_NAME_LENGTH,
  ROOT_PARENT_ID,
  classifyVfsNode,
  getFileCategoryLabel,
  parseParentIdFromQuery,
  triggerFileDownload,
  validateVfsNodeName,
  type VfsFileCategory
} from '@/utils/vfs'

interface SortOption {
  key: string
  label: string
  sortBy: VfsSortField
  sortOrder: VfsSortOrder
}

const SORT_OPTIONS: SortOption[] = [
  {key: 'name-asc', label: '名称 (A → Z)', sortBy: 'name', sortOrder: 'asc'},
  {key: 'name-desc', label: '名称 (Z → A)', sortBy: 'name', sortOrder: 'desc'},
  {key: 'size-desc', label: '大小 (大 → 小)', sortBy: 'size', sortOrder: 'desc'},
  {key: 'size-asc', label: '大小 (小 → 大)', sortBy: 'size', sortOrder: 'asc'},
  {key: 'updatedAt-desc', label: '更新时间 (新 → 旧)', sortBy: 'updatedAt', sortOrder: 'desc'},
  {key: 'updatedAt-asc', label: '更新时间 (旧 → 新)', sortBy: 'updatedAt', sortOrder: 'asc'}
]

const route = useRoute()
const router = useRouter()

const tableRef = ref<{ clearSelection: () => void } | null>(null)
const currentParentId = ref<number>(parseParentIdFromQuery(route.query.dir))
const currentPath = ref<string>('/')
const breadcrumbs = ref<BreadcrumbItem[]>([{id: ROOT_PARENT_ID, name: '根目录', logicalPath: '/'}])
const items = ref<VfsNodeResponse[]>([])
const loading = ref(false)
const loadError = ref('')
const isNotFoundError = ref(false)

const keyword = ref('')
const nodeTypeFilter = ref<VirtualNodeType | 'ALL'>('ALL')
const sortKey = ref<string>('name-asc')
const selectedNodes = ref<VfsNodeResponse[]>([])

const mkdirVisible = ref(false)
const mkdirName = ref('')
const mkdirError = ref('')
const mkdirSubmitting = ref(false)

const renameVisible = ref(false)
const renamingNode = ref<VfsNodeResponse | null>(null)
const renameName = ref('')
const renameError = ref('')
const renameSubmitting = ref(false)

const moveVisible = ref(false)
const movingNodes = ref<VfsNodeResponse[]>([])

const DELETE_PREVIEW_LIMIT = 6

interface RecentSoftDeleteBanner {
  batchId: string
  summary: string
}

const deleteVisible = ref(false)
const deletingNodes = ref<VfsNodeResponse[]>([])
const deleteError = ref('')
const deleteSubmitting = ref(false)

const recentSoftDelete = ref<RecentSoftDeleteBanner | null>(null)
const undoSubmitting = ref(false)
const undoError = ref('')

const uploadVisible = ref(false)

const previewVisible = ref(false)
const previewNode = ref<VfsNodeResponse | null>(null)

let loadSeq = 0
let searchDebounceTimer: number | null = null

const deletingDirCount = computed(
  () => deletingNodes.value.filter((item) => item.nodeType === 'DIR').length
)

const deletingPreviewNodes = computed(() => deletingNodes.value.slice(0, DELETE_PREVIEW_LIMIT))

const deletingOverflowCount = computed(() =>
  Math.max(0, deletingNodes.value.length - DELETE_PREVIEW_LIMIT)
)

const hasActiveFilters = computed(
  () =>
    keyword.value.trim().length > 0 ||
    nodeTypeFilter.value !== 'ALL' ||
    sortKey.value !== 'name-asc'
)

const activeSort = computed<SortOption>(
  () => SORT_OPTIONS.find((item) => item.key === sortKey.value) ?? SORT_OPTIONS[0]
)

const parentBreadcrumb = computed<BreadcrumbItem | null>(() => {
  if (breadcrumbs.value.length <= 1) {
    return null
  }
  return breadcrumbs.value[breadcrumbs.value.length - 2]
})

function buildDirectoryHref(dirId: number): string {
  return dirId === ROOT_PARENT_ID ? '/vfs' : `/vfs?dir=${dirId}`
}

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
    case 'code':
    case 'archive':
    default:
      return Document
  }
}

function isDownloadDisabled(row: VfsNodeResponse): boolean {
  return row.storageHealthStatus === 'DISABLED' || row.storageHealthStatus === 'OFFLINE'
}

function getDownloadDisabledReason(row: VfsNodeResponse): string {
  if (row.storageHealthStatus === 'DISABLED') {
    return '所属存储源已停用，无法下载'
  }
  if (row.storageHealthStatus === 'OFFLINE') {
    return '所属存储源当前离线，无法下载'
  }
  return `下载 ${row.name}`
}

function getPreviewDisabledReason(row: VfsNodeResponse): string {
  if (row.storageHealthStatus === 'DISABLED') {
    return '所属存储源已停用，无法预览'
  }
  if (row.storageHealthStatus === 'OFFLINE') {
    return '所属存储源当前离线，无法预览'
  }
  return `预览 ${row.name}`
}

function clearSearchTimer() {
  if (searchDebounceTimer !== null) {
    window.clearTimeout(searchDebounceTimer)
    searchDebounceTimer = null
  }
}

async function loadChildren(targetParentId = currentParentId.value) {
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  isNotFoundError.value = false
  try {
    const response = await listVfsChildren({
      parentId: targetParentId,
      keyword: keyword.value.trim() || undefined,
      nodeType: nodeTypeFilter.value === 'ALL' ? undefined : nodeTypeFilter.value,
      sortBy: activeSort.value.sortBy,
      sortOrder: activeSort.value.sortOrder
    })
    if (seq !== loadSeq) return
    currentParentId.value = response.parentId
    currentPath.value = response.currentPath
    breadcrumbs.value = response.breadcrumbs
    items.value = response.items
    clearSelection()
  } catch (err) {
    if (seq !== loadSeq) return
    isNotFoundError.value = err instanceof ApiError && err.code === 404
    loadError.value = err instanceof Error ? err.message : '加载目录内容失败，请检查后端服务状态'
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

function navigateToDirectory(dirId: number) {
  clearSearchTimer()
  const targetQuery = dirId === ROOT_PARENT_ID ? {} : {dir: String(dirId)}
  if (dirId === currentParentId.value && parseParentIdFromQuery(route.query.dir) === dirId) {
    void loadChildren(dirId)
    return
  }
  void router.push({path: '/vfs', query: targetQuery})
}

function handleKeywordInput() {
  clearSearchTimer()
  searchDebounceTimer = window.setTimeout(() => {
    void loadChildren()
  }, 250)
}

function handleSearchImmediate() {
  clearSearchTimer()
  void loadChildren()
}

function handleResetFilters() {
  clearSearchTimer()
  const willTriggerWatch = hasWatchedFilterChanged(
    {nodeTypeFilter: nodeTypeFilter.value, sortKey: sortKey.value},
    {nodeTypeFilter: 'ALL', sortKey: 'name-asc'}
  )
  keyword.value = ''
  nodeTypeFilter.value = 'ALL'
  sortKey.value = 'name-asc'
  if (!willTriggerWatch) {
    void loadChildren()
  }
}

function handleSelectionChange(rows: VfsNodeResponse[]) {
  selectedNodes.value = rows
}

function clearSelection() {
  selectedNodes.value = []
  tableRef.value?.clearSelection()
}

function handleRowDoubleClick(row: VfsNodeResponse) {
  if (row.nodeType === 'DIR') {
    navigateToDirectory(row.id)
    return
  }
  openPreviewDialog(row)
}

function openMkdirDialog() {
  mkdirName.value = ''
  mkdirError.value = ''
  mkdirVisible.value = true
}

function handleMkdirVisibleChange(nextVisible: boolean) {
  if (!nextVisible && mkdirSubmitting.value) return
  mkdirVisible.value = nextVisible
}

async function handleSubmitMkdir() {
  if (mkdirSubmitting.value) return
  const validationError = validateVfsNodeName(mkdirName.value)
  if (validationError) {
    mkdirError.value = validationError
    return
  }
  mkdirSubmitting.value = true
  mkdirError.value = ''
  try {
    const created = await createVfsDirectory({
      parentId: currentParentId.value,
      name: mkdirName.value.trim()
    })
    ElMessage.success(`已创建目录「${created.name}」`)
    mkdirVisible.value = false
    await loadChildren()
  } catch (err) {
    mkdirError.value = err instanceof Error ? err.message : '新建目录失败，请重试'
  } finally {
    mkdirSubmitting.value = false
  }
}

function openRenameDialog(row: VfsNodeResponse) {
  renamingNode.value = row
  renameName.value = row.name
  renameError.value = ''
  renameVisible.value = true
}

function handleRenameVisibleChange(nextVisible: boolean) {
  if (!nextVisible && renameSubmitting.value) return
  renameVisible.value = nextVisible
}

async function handleSubmitRename() {
  if (renameSubmitting.value || !renamingNode.value) return
  const validationError = validateVfsNodeName(renameName.value)
  if (validationError) {
    renameError.value = validationError
    return
  }
  const trimmedName = renameName.value.trim()
  if (trimmedName === renamingNode.value.name) {
    renameVisible.value = false
    return
  }
  renameSubmitting.value = true
  renameError.value = ''
  try {
    const result = await renameVfsNode({
      nodeId: renamingNode.value.id,
      newName: trimmedName
    })
    const cascadeHint =
      result.cascadedDescendantCount > 0
        ? `（同步更新 ${result.cascadedDescendantCount} 项后代路径）`
        : ''
    ElMessage.success(`已重命名为「${trimmedName}」${cascadeHint}`)
    renameVisible.value = false
    await loadChildren()
  } catch (err) {
    renameError.value = err instanceof Error ? err.message : '重命名失败，请重试'
  } finally {
    renameSubmitting.value = false
  }
}

function openMoveDialogForNodes(nodes: VfsNodeResponse[]) {
  if (nodes.length === 0) return
  movingNodes.value = [...nodes]
  moveVisible.value = true
}

function handleMoved(result: VfsMutationResponse) {
  const cascadeHint =
    result.cascadedDescendantCount > 0
      ? `（同步更新 ${result.cascadedDescendantCount} 项后代路径）`
      : ''
  ElMessage.success(`已移动 ${result.affectedCount} 项${cascadeHint}`)
  clearSelection()
  void loadChildren()
}

function openSoftDeleteDialog(nodes: VfsNodeResponse[]) {
  if (nodes.length === 0) return
  if (nodes.length > MAX_RECYCLE_BATCH_SIZE) {
    ElMessage.warning(`单次最多移入回收站 ${MAX_RECYCLE_BATCH_SIZE} 项`)
    return
  }
  deletingNodes.value = [...nodes]
  deleteError.value = ''
  deleteVisible.value = true
}

function handleDeleteVisibleChange(nextVisible: boolean) {
  if (!nextVisible && deleteSubmitting.value) return
  deleteVisible.value = nextVisible
}

async function handleSubmitSoftDelete() {
  if (deleteSubmitting.value || deletingNodes.value.length === 0) return
  deleteSubmitting.value = true
  deleteError.value = ''
  try {
    const result: RecycleSoftDeleteResponse = await softDeleteNodes({
      nodeIds: deletingNodes.value.map((node) => node.id)
    })
    ElMessage.success(formatSoftDeleteMessage(result))
    recentSoftDelete.value = {
      batchId: result.batchId,
      summary: formatSoftDeleteMessage(result)
    }
    undoError.value = ''
    deleteVisible.value = false
    clearSelection()
    await loadChildren()
  } catch (err) {
    deleteError.value = err instanceof Error ? err.message : '移入回收站失败，请重试'
  } finally {
    deleteSubmitting.value = false
  }
}

async function handleUndoSoftDelete() {
  if (undoSubmitting.value || !recentSoftDelete.value) return
  undoSubmitting.value = true
  undoError.value = ''
  try {
    const result = await rollbackSnapshotBatch(recentSoftDelete.value.batchId)
    recentSoftDelete.value = null
    const message = formatRollbackMessage(result)
    if (result.fallbackToRootCount > 0) {
      ElMessage.warning(message)
    } else {
      ElMessage.success(message)
    }
    await loadChildren()
  } catch (err) {
    undoError.value = err instanceof Error ? err.message : '撤销软删除失败，请前往回收站或快照页处理'
  } finally {
    undoSubmitting.value = false
  }
}

function goToRecycleView(tab: RecycleSnapshotTab) {
  void router.push({path: '/recycle', query: {tab}})
}

function dismissUndoBanner() {
  if (undoSubmitting.value) return
  recentSoftDelete.value = null
  undoError.value = ''
}

function handleDownload(row: VfsNodeResponse) {
  if (isDownloadDisabled(row)) return
  triggerFileDownload(row.id, row.name)
}

function openUploadDialog() {
  uploadVisible.value = true
}

function handleFileUploaded() {
  void loadChildren()
}

function openPreviewDialog(row: VfsNodeResponse) {
  previewNode.value = row
  previewVisible.value = true
}

watch(
  () => route.query.dir,
  (rawDir) => {
    const nextParentId = parseParentIdFromQuery(rawDir)
    if (nextParentId !== currentParentId.value) {
      currentParentId.value = nextParentId
      void loadChildren(nextParentId)
    }
  }
)

watch([nodeTypeFilter, sortKey], () => {
  void loadChildren()
})

onMounted(() => {
  void loadChildren(currentParentId.value)
})

onBeforeUnmount(() => {
  clearSearchTimer()
})
</script>

<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">VFS 统一文件工作台</h1>
        <p class="page-subtitle">
          跨存储源统一逻辑目录视图，支持智能上传、在线流式预览、重命名、防成环批量移动、移入回收站与原生流式下载。
        </p>
      </div>
      <div class="header-actions">
        <el-button type="primary" native-type="button" :icon="Upload" @click="openUploadDialog">
          上传文件
        </el-button>
        <el-button native-type="button" :icon="FolderAdd" @click="openMkdirDialog">
          新建目录
        </el-button>
        <el-button
          native-type="button"
          :icon="Rank"
          :disabled="selectedNodes.length === 0"
          @click="openMoveDialogForNodes(selectedNodes)"
        >
          批量移动
        </el-button>
        <el-button
          native-type="button"
          type="danger"
          plain
          :icon="Delete"
          :disabled="selectedNodes.length === 0"
          @click="openSoftDeleteDialog(selectedNodes)"
        >
          移入回收站
        </el-button>
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loading"
          @click="loadChildren()"
        >
          刷新
        </el-button>
      </div>
    </div>

    <el-card shadow="never">
      <div class="nav-row">
        <div class="breadcrumb-group">
          <el-button
            v-if="parentBreadcrumb"
            native-type="button"
            size="small"
            :icon="ArrowLeft"
            @click="navigateToDirectory(parentBreadcrumb.id)"
          >
            返回上级
          </el-button>
          <nav aria-label="目录面包屑导航" class="vfs-breadcrumb">
            <ol class="vfs-breadcrumb-list">
              <li
                v-for="(crumb, index) in breadcrumbs"
                :key="crumb.id"
              >
                <a
                  :href="buildDirectoryHref(crumb.id)"
                  :aria-current="index === breadcrumbs.length - 1 ? 'page' : undefined"
                  class="breadcrumb-link"
                  @click.prevent="navigateToDirectory(crumb.id)"
                >
                  {{ crumb.name }}
                </a>
              </li>
            </ol>
          </nav>
        </div>
        <span class="dir-meta">
          共 {{ items.length }} 项
        </span>
      </div>

      <div role="search" class="filter-bar" aria-label="筛选当前目录文件">
        <div class="filter-controls">
          <el-input
            v-model="keyword"
            class="keyword-input"
            clearable
            :prefix-icon="Search"
            placeholder="搜索当前目录名称"
            aria-label="按名称筛选当前目录"
            @input="handleKeywordInput"
            @clear="handleSearchImmediate"
            @keyup.enter="handleSearchImmediate"
          />
          <el-select
            v-model="nodeTypeFilter"
            class="filter-select"
            aria-label="按节点类型筛选"
          >
            <el-option label="全部类型" value="ALL" />
            <el-option label="仅文件夹" value="DIR" />
            <el-option label="仅文件" value="FILE" />
          </el-select>
          <el-select
            v-model="sortKey"
            class="sort-select"
            aria-label="排序方式"
          >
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
        <span class="path-indicator" :title="currentPath">
          <code>{{ currentPath }}</code>
        </span>
      </div>

      <div
        v-if="selectedNodes.length > 0"
        class="selection-bar"
        role="status"
        aria-live="polite"
      >
        <span>已选择 <strong>{{ selectedNodes.length }}</strong> 项</span>
        <div class="selection-actions">
          <el-button
            native-type="button"
            size="small"
            type="primary"
            :icon="Rank"
            @click="openMoveDialogForNodes(selectedNodes)"
          >
            移动到…
          </el-button>
          <el-button
            native-type="button"
            size="small"
            type="danger"
            plain
            :icon="Delete"
            @click="openSoftDeleteDialog(selectedNodes)"
          >
            移入回收站
          </el-button>
          <el-button native-type="button" size="small" link @click="clearSelection">
            取消选择
          </el-button>
        </div>
      </div>

      <div
        v-if="recentSoftDelete"
        class="undo-banner"
        role="status"
        aria-live="polite"
      >
        <div class="undo-banner-main">
          <div class="undo-banner-text">
            <span>{{ recentSoftDelete.summary }}</span>
            <el-tag size="small" type="info" effect="plain">
              批次 {{ formatShortBatchId(recentSoftDelete.batchId) }}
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
            @click="handleUndoSoftDelete"
          >
            立即撤销
          </el-button>
          <el-button
            native-type="button"
            size="small"
            link
            type="primary"
            :disabled="undoSubmitting"
            @click="goToRecycleView('recycle')"
          >
            前往回收站
          </el-button>
          <el-button
            native-type="button"
            size="small"
            link
            type="primary"
            :disabled="undoSubmitting"
            @click="goToRecycleView('snapshots')"
          >
            查看快照
          </el-button>
          <el-button
            native-type="button"
            size="small"
            link
            :icon="Close"
            :disabled="undoSubmitting"
            aria-label="关闭撤销提示"
            @click="dismissUndoBanner"
          />
        </div>
      </div>

      <el-alert
        v-if="loadError"
        type="error"
        role="alert"
        :title="loadError"
        :closable="false"
        show-icon
        class="load-error"
      >
        <div class="error-actions">
          <el-button native-type="button" size="small" @click="loadChildren()">
            重新加载
          </el-button>
          <el-button
            v-if="isNotFoundError && currentParentId !== ROOT_PARENT_ID"
            native-type="button"
            size="small"
            type="primary"
            @click="navigateToDirectory(ROOT_PARENT_ID)"
          >
            返回根目录
          </el-button>
        </div>
      </el-alert>

      <el-empty
        v-if="!loading && !loadError && items.length === 0 && !hasActiveFilters"
        description="当前目录为空，可上传文件、新建目录或前往存储源页执行存量扫描纳管。"
      >
        <div class="empty-actions">
          <el-button type="primary" native-type="button" :icon="Upload" @click="openUploadDialog">
            上传文件
          </el-button>
          <el-button native-type="button" :icon="FolderAdd" @click="openMkdirDialog">
            新建目录
          </el-button>
        </div>
      </el-empty>

      <el-empty
        v-else-if="!loading && !loadError && items.length === 0 && hasActiveFilters"
        description="当前筛选条件下没有匹配的节点。"
      >
        <el-button native-type="button" @click="handleResetFilters">重置筛选</el-button>
      </el-empty>

      <div
        v-else
        class="table-container"
        tabindex="0"
        role="region"
        aria-label="虚拟目录内容列表"
      >
        <el-table
          ref="tableRef"
          v-loading="loading"
          :data="items"
          row-key="id"
          stripe
          style="inline-size: 100%"
          @selection-change="handleSelectionChange"
          @row-dblclick="handleRowDoubleClick"
        >
          <el-table-column type="selection" width="44" />

          <el-table-column label="名称" min-width="260">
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
                  <button
                    v-if="row.nodeType === 'DIR'"
                    type="button"
                    class="node-name-button"
                    :title="row.logicalPath"
                    @click="navigateToDirectory(row.id)"
                  >
                    {{ row.name }}
                  </button>
                  <button
                    v-else
                    type="button"
                    class="node-name-button is-file"
                    :title="row.name"
                    @click="openPreviewDialog(row)"
                  >
                    {{ row.name }}
                  </button>
                  <div class="cell-sub">
                    {{ getFileCategoryLabel(classifyVfsNode(row)) }}
                    <template v-if="row.nodeType === 'FILE' && row.mimeType">
                      · {{ row.mimeType }}
                    </template>
                  </div>
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="所属存储源" min-width="190">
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

          <el-table-column label="大小" width="120" align="right">
            <template #default="{ row }">
              <span v-if="row.nodeType === 'DIR'" class="muted-label">--</span>
              <span v-else class="mono-text">{{ formatBytes(row.fileSize) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="更新时间" width="175">
            <template #default="{ row }">
              <span class="cell-time">{{ formatDateTime(row.updatedAt) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="330" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button
                  v-if="row.nodeType === 'DIR'"
                  link
                  type="primary"
                  native-type="button"
                  :icon="FolderOpened"
                  :aria-label="`打开 ${row.name}`"
                  @click="navigateToDirectory(row.id)"
                >
                  打开
                </el-button>
                <template v-else>
                  <el-button
                    link
                    type="primary"
                    native-type="button"
                    :icon="View"
                    :disabled="isDownloadDisabled(row)"
                    :title="getPreviewDisabledReason(row)"
                    :aria-label="getPreviewDisabledReason(row)"
                    @click="openPreviewDialog(row)"
                  >
                    预览
                  </el-button>
                  <el-button
                    link
                    type="primary"
                    native-type="button"
                    :icon="Download"
                    :disabled="isDownloadDisabled(row)"
                    :title="getDownloadDisabledReason(row)"
                    :aria-label="getDownloadDisabledReason(row)"
                    @click="handleDownload(row)"
                  >
                    下载
                  </el-button>
                </template>
                <el-button
                  link
                  type="primary"
                  native-type="button"
                  :icon="EditPen"
                  :aria-label="`重命名 ${row.name}`"
                  @click="openRenameDialog(row)"
                >
                  重命名
                </el-button>
                <el-button
                  link
                  type="primary"
                  native-type="button"
                  :icon="Rank"
                  :aria-label="`移动 ${row.name}`"
                  @click="openMoveDialogForNodes([row])"
                >
                  移动
                </el-button>
                <el-button
                  link
                  type="danger"
                  native-type="button"
                  :icon="Delete"
                  :aria-label="`删除 ${row.name}（移入回收站）`"
                  @click="openSoftDeleteDialog([row])"
                >
                  删除
                </el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </el-card>

    <el-dialog
      :model-value="mkdirVisible"
      title="新建虚拟目录"
      width="min(460px, 94vw)"
      destroy-on-close
      :close-on-click-modal="!mkdirSubmitting"
      :close-on-press-escape="!mkdirSubmitting"
      :show-close="!mkdirSubmitting"
      @update:model-value="handleMkdirVisibleChange"
    >
      <el-form label-position="top" :disabled="mkdirSubmitting" @submit.prevent="handleSubmitMkdir">
        <p class="dialog-context">
          创建位置：<code>{{ currentPath }}</code>
        </p>
        <el-form-item label="目录名称" :error="mkdirError">
          <el-input
            v-model="mkdirName"
            autofocus
            :maxlength="MAX_VFS_NODE_NAME_LENGTH"
            show-word-limit
            placeholder="请输入新目录名称"
            @input="mkdirError = ''"
            @keyup.enter="handleSubmitMkdir"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <div class="dialog-footer">
          <el-button native-type="button" :disabled="mkdirSubmitting" @click="mkdirVisible = false">
            取消
          </el-button>
          <el-button
            type="primary"
            native-type="button"
            :loading="mkdirSubmitting"
            @click="handleSubmitMkdir"
          >
            创建
          </el-button>
        </div>
      </template>
    </el-dialog>

    <el-dialog
      :model-value="renameVisible"
      title="重命名节点"
      width="min(460px, 94vw)"
      destroy-on-close
      :close-on-click-modal="!renameSubmitting"
      :close-on-press-escape="!renameSubmitting"
      :show-close="!renameSubmitting"
      @update:model-value="handleRenameVisibleChange"
    >
      <el-form label-position="top" :disabled="renameSubmitting" @submit.prevent="handleSubmitRename">
        <p v-if="renamingNode" class="dialog-context">
          当前路径：<code>{{ renamingNode.logicalPath }}</code>
        </p>
        <el-form-item label="新名称" :error="renameError">
          <el-input
            v-model="renameName"
            autofocus
            :maxlength="MAX_VFS_NODE_NAME_LENGTH"
            show-word-limit
            placeholder="请输入新名称"
            @input="renameError = ''"
            @keyup.enter="handleSubmitRename"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <div class="dialog-footer">
          <el-button native-type="button" :disabled="renameSubmitting" @click="renameVisible = false">
            取消
          </el-button>
          <el-button
            type="primary"
            native-type="button"
            :loading="renameSubmitting"
            @click="handleSubmitRename"
          >
            确定
          </el-button>
        </div>
      </template>
    </el-dialog>

    <el-dialog
      :model-value="deleteVisible"
      title="移入虚拟回收站"
      width="min(480px, 94vw)"
      destroy-on-close
      :close-on-click-modal="!deleteSubmitting"
      :close-on-press-escape="!deleteSubmitting"
      :show-close="!deleteSubmitting"
      @update:model-value="handleDeleteVisibleChange"
    >
      <p class="dialog-context">
        即将把以下 <strong>{{ deletingNodes.length }}</strong> 项移入虚拟回收站。此操作仅逻辑隔离，不会立即删除底层物理文件。
      </p>
      <p v-if="deletingDirCount > 0" class="delete-cascade-note">
        所选内容包含 <strong>{{ deletingDirCount }}</strong> 个目录，其下当前活跃子项将一并移入回收站，历史已回收条目保持隔离。
      </p>
      <ul class="delete-target-list">
        <li v-for="node in deletingPreviewNodes" :key="node.id" class="delete-target-item">
          <el-tag size="small" effect="plain" :type="node.nodeType === 'DIR' ? 'warning' : 'info'">
            {{ node.nodeType === 'DIR' ? '目录' : '文件' }}
          </el-tag>
          <div class="delete-target-meta">
            <span class="delete-target-name">{{ node.name }}</span>
            <code class="delete-target-path">{{ node.logicalPath }}</code>
          </div>
        </li>
      </ul>
      <p v-if="deletingOverflowCount > 0" class="delete-overflow-note">
        另有 {{ deletingOverflowCount }} 项未展开显示。
      </p>
      <el-alert
        v-if="deleteError"
        type="error"
        role="alert"
        :title="deleteError"
        :closable="false"
        show-icon
        class="dialog-error"
      />
      <template #footer>
        <div class="dialog-footer">
          <el-button
            autofocus
            native-type="button"
            :disabled="deleteSubmitting"
            @click="deleteVisible = false"
          >
            取消
          </el-button>
          <el-button
            type="danger"
            native-type="button"
            :loading="deleteSubmitting"
            @click="handleSubmitSoftDelete"
          >
            确认移入回收站
          </el-button>
        </div>
      </template>
    </el-dialog>

    <VfsMoveDialog
      v-model="moveVisible"
      :nodes="movingNodes"
      :current-parent-id="currentParentId"
      @moved="handleMoved"
    />

    <VfsUploadDialog
      v-model="uploadVisible"
      :parent-id="currentParentId"
      :current-path="currentPath"
      @uploaded="handleFileUploaded"
    />

    <VfsPreviewDialog
      v-model="previewVisible"
      :node="previewNode"
    />
  </section>
</template>

<style scoped>
.header-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.nav-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-block-end: 14px;
  margin-block-end: 14px;
  border-block-end: 1px solid var(--mcd-border);
}

.breadcrumb-group {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  min-inline-size: 0;
}

.vfs-breadcrumb-list {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.vfs-breadcrumb-list > li {
  display: flex;
  align-items: center;
  gap: 4px;
}

.vfs-breadcrumb-list > li + li::before {
  content: "/" / "";
  color: var(--mcd-text-muted);
  user-select: none;
}

.breadcrumb-link {
  position: relative;
  padding: 2px 6px;
  border-radius: 4px;
  font-size: 0.9rem;
  color: var(--mcd-text-secondary);
  text-decoration: none;
}

.breadcrumb-link:hover {
  background-color: var(--mcd-bg-page);
  color: var(--mcd-accent);
  text-decoration: underline;
}

.breadcrumb-link[aria-current='page'] {
  color: var(--mcd-text-primary);
  font-weight: 650;
}

.breadcrumb-link:focus-visible {
  z-index: 1;
  outline: 2px solid var(--mcd-accent);
  outline-offset: 2px;
}

@media (forced-colors: active) {
  .breadcrumb-link[aria-current='page'] {
    text-decoration: underline;
  }
}

.dir-meta {
  font-size: 0.82rem;
  color: var(--mcd-text-muted);
  white-space: nowrap;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-block-end: 14px;
}

.filter-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.keyword-input {
  inline-size: 240px;
  max-inline-size: 100%;
}

.filter-select {
  inline-size: 124px;
}

.sort-select {
  inline-size: 170px;
}

.path-indicator {
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
  max-inline-size: 320px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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
  margin-block-end: 12px;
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

.undo-banner-text {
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

.undo-banner-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.load-error {
  margin-block-end: 14px;
}

.error-actions {
  margin-block-start: 8px;
  display: flex;
  gap: 8px;
}

.empty-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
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
  align-items: center;
  gap: 10px;
  min-inline-size: 0;
}

.node-icon {
  font-size: 1.25rem;
  flex-shrink: 0;
}

.node-icon.is-folder {
  color: #d97706;
}

.node-icon.is-file {
  color: var(--mcd-accent);
}

.node-info {
  min-inline-size: 0;
}

.node-name-button {
  appearance: none;
  border: 0;
  background: transparent;
  padding: 0;
  font: inherit;
  font-weight: 600;
  color: var(--mcd-text-primary);
  cursor: pointer;
  text-align: start;
  max-inline-size: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  display: block;
}

.node-name-button:hover {
  color: var(--mcd-accent);
  text-decoration: underline;
}

.node-name-button:focus-visible {
  outline: 2px solid var(--mcd-accent);
  outline-offset: 2px;
  border-radius: 3px;
}

.node-name-button.is-file {
  font-weight: 500;
}

.node-name-text {
  font-weight: 500;
  color: var(--mcd-text-primary);
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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
  margin-block-start: 2px;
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
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dialog-context {
  margin: 0 0 12px;
  font-size: 0.84rem;
  color: var(--mcd-text-secondary);
  word-break: break-all;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.delete-cascade-note {
  margin: 0 0 12px;
  font-size: 0.84rem;
  color: #b45309;
}

.delete-target-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0 0 12px;
  padding: 0;
  list-style: none;
  max-block-size: 220px;
  overflow: auto;
}

.delete-target-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--mcd-border);
  border-radius: 6px;
  background-color: var(--mcd-bg-page);
}

.delete-target-meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-inline-size: 0;
}

.delete-target-name {
  font-size: 0.86rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
  word-break: break-word;
}

.delete-target-path {
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
  word-break: break-all;
}

.delete-overflow-note {
  margin: 0 0 12px;
  font-size: 0.8rem;
  color: var(--mcd-text-muted);
}

.dialog-error {
  margin-block-start: 4px;
}

@media (max-width: 640px) {
  .keyword-input,
  .filter-select,
  .sort-select {
    inline-size: 100%;
  }
}
</style>
