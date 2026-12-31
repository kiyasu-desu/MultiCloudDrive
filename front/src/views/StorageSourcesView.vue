<script setup lang="ts">
import {computed, onMounted, reactive, ref} from 'vue'
import {ElMessage, ElMessageBox} from 'element-plus'
import {Plus, Refresh, Search} from '@element-plus/icons-vue'
import {ApiError} from '@/api/http'
import {
  deleteSource,
  getSource,
  listSources,
  probeSource,
  updateSourceStatus,
  type HealthStatus,
  type StorageScanResponse,
  type StorageSourceResponse,
  type StorageType
} from '@/api/sources'
import StorageSourceFormDrawer from '@/components/sources/StorageSourceFormDrawer.vue'
import StorageScanDialog from '@/components/sources/StorageScanDialog.vue'
import {
  HEALTH_STATUS_META,
  STORAGE_TYPE_OPTIONS,
  calcUsagePercent,
  formatBytes,
  formatDateTime,
  formatLatency,
  getStorageTypeShortLabel,
  summarizeSourceLocation
} from '@/utils/storageSource'

const sources = ref<StorageSourceResponse[]>([])
const loading = ref(false)
const loadError = ref('')

const keyword = ref('')
const typeFilter = ref<StorageType | 'ALL'>('ALL')
const statusFilter = ref<HealthStatus | 'ALL'>('ALL')

const probingMap = reactive<Record<number, boolean>>({})
const togglingMap = reactive<Record<number, boolean>>({})
const deletingMap = reactive<Record<number, boolean>>({})
const loadingDetailMap = reactive<Record<number, boolean>>({})

const drawerVisible = ref(false)
const drawerMode = ref<'create' | 'edit'>('create')
const editingSource = ref<StorageSourceResponse | null>(null)

const scanDialogVisible = ref(false)
const scanningSource = ref<StorageSourceResponse | null>(null)

let listSeq = 0
let activeListRequestSeq = 0
let drawerIntentSeq = 0

const statusFilterOptions: { value: HealthStatus; label: string }[] = (
  ['ONLINE', 'DEGRADED', 'OFFLINE', 'UNVERIFIED', 'DISABLED'] as HealthStatus[]
).map((status) => ({
  value: status,
  label: `${HEALTH_STATUS_META[status].symbol} ${HEALTH_STATUS_META[status].label}`
}))

const hasActiveFilters = computed(
  () =>
    keyword.value.trim().length > 0 ||
    typeFilter.value !== 'ALL' ||
    statusFilter.value !== 'ALL'
)

const filteredSources = computed(() => {
  const query = keyword.value.trim().toLowerCase()
  return sources.value.filter((item) => {
    if (typeFilter.value !== 'ALL' && item.sourceType !== typeFilter.value) {
      return false
    }
    if (statusFilter.value !== 'ALL' && item.healthStatus !== statusFilter.value) {
      return false
    }
    if (!query) {
      return true
    }
    const haystack = [
      item.name,
      item.basePath,
      item.endpoint,
      item.bucket,
      item.username
    ]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
    return haystack.includes(query)
  })
})

const typeCounts = computed(() => {
  const counts: Record<StorageType, number> = {LOCAL: 0, S3: 0, WEBDAV: 0}
  for (const item of sources.value) {
    counts[item.sourceType]++
  }
  return counts
})

const statusCounts = computed(() => {
  const counts: Record<HealthStatus, number> = {
    ONLINE: 0,
    DEGRADED: 0,
    OFFLINE: 0,
    UNVERIFIED: 0,
    DISABLED: 0
  }
  for (const item of sources.value) {
    counts[item.healthStatus]++
  }
  return counts
})

const capacitySummary = computed(() => {
  let totalBytes = 0
  let usedBytes = 0
  let counted = 0
  for (const item of sources.value) {
    if (item.healthStatus !== 'DISABLED' && item.totalBytes > 0) {
      totalBytes += item.totalBytes
      usedBytes += Math.max(0, item.usedBytes)
      counted++
    }
  }
  return {
    totalBytes,
    usedBytes,
    counted,
    percent: calcUsagePercent(usedBytes, totalBytes)
  }
})

const latencySummary = computed(() => {
  const samples = sources.value
    .map((item) => item.lastLatencyMs)
    .filter((ms): ms is number => ms != null && Number.isFinite(ms))
  if (samples.length === 0) {
    return {count: 0, avg: null as number | null, max: null as number | null}
  }
  const sum = samples.reduce((acc, value) => acc + value, 0)
  return {
    count: samples.length,
    avg: sum / samples.length,
    max: Math.max(...samples)
  }
})

function isRowBusy(id: number): boolean {
  return Boolean(probingMap[id] || togglingMap[id] || deletingMap[id] || loadingDetailMap[id])
}

function getProgressStatus(percent: number): '' | 'warning' | 'exception' {
  if (percent >= 90) return 'exception'
  if (percent >= 75) return 'warning'
  return ''
}

function getCredentialSummary(row: StorageSourceResponse): string {
  if (row.sourceType === 'S3') {
    return row.maskedAccessKey ? `AK ${row.maskedAccessKey}` : 'AK 未配置'
  }
  if (row.sourceType === 'WEBDAV') {
    return row.username ? `用户 ${row.username}` : '匿名访问'
  }
  return '本地直连'
}

function resetFilters() {
  keyword.value = ''
  typeFilter.value = 'ALL'
  statusFilter.value = 'ALL'
}

function replaceSourceRow(updated: StorageSourceResponse) {
  listSeq++
  const index = sources.value.findIndex((item) => item.id === updated.id)
  if (index >= 0) {
    sources.value[index] = updated
  }
}

async function loadSources() {
  const seq = ++listSeq
  activeListRequestSeq = seq
  loading.value = true
  loadError.value = ''
  try {
    const items = await listSources()
    if (seq !== listSeq) {
      return
    }
    sources.value = items
  } catch (err) {
    if (seq !== listSeq) {
      return
    }
    loadError.value = err instanceof Error ? err.message : '加载存储源列表失败，请检查后端服务状态'
  } finally {
    if (seq === activeListRequestSeq) {
      loading.value = false
    }
  }
}

function openCreateDrawer() {
  drawerIntentSeq++
  drawerMode.value = 'create'
  editingSource.value = null
  drawerVisible.value = true
}

async function openEditDrawer(row: StorageSourceResponse) {
  if (loadingDetailMap[row.id]) {
    return
  }
  const seq = ++drawerIntentSeq
  loadingDetailMap[row.id] = true
  try {
    const detail = await getSource(row.id)
    if (seq !== drawerIntentSeq) {
      return
    }
    drawerMode.value = 'edit'
    editingSource.value = detail
    drawerVisible.value = true
  } catch (err) {
    if (seq !== drawerIntentSeq) {
      return
    }
    ElMessage.error(err instanceof Error ? err.message : `获取存储源「${row.name}」详情失败`)
    if (err instanceof ApiError && err.code === 404) {
      await loadSources()
    }
  } finally {
    loadingDetailMap[row.id] = false
  }
}

async function handleSourceSaved(saved: StorageSourceResponse) {
  const action = drawerMode.value === 'create' ? '已新增' : '已更新'
  ElMessage.success(`${action}存储源「${saved.name}」`)
  await loadSources()
}

async function handleToggleStatus(row: StorageSourceResponse, enabled: boolean) {
  togglingMap[row.id] = true
  try {
    const updated = await updateSourceStatus(row.id, enabled)
    replaceSourceRow(updated)
    const statusLabel = HEALTH_STATUS_META[updated.healthStatus].label
    ElMessage.success(`存储源「${updated.name}」已${enabled ? '启用' : '停用'}（当前状态：${statusLabel}）`)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : `切换「${row.name}」启停状态失败`)
    if (err instanceof ApiError && (err.code === 404 || err.code === 409)) {
      await loadSources()
    }
  } finally {
    togglingMap[row.id] = false
  }
}

async function handleProbe(row: StorageSourceResponse) {
  probingMap[row.id] = true
  try {
    const result = await probeSource(row.id)
    listSeq++
    const index = sources.value.findIndex((item) => item.id === row.id)
    if (index >= 0) {
      const current = sources.value[index]
      sources.value[index] = {
        ...current,
        healthStatus: result.sourceHealthStatus,
        lastLatencyMs: Math.round(result.latencyMs),
        lastProbedAt: result.probedAt,
        totalBytes: result.totalBytes ?? current.totalBytes,
        usedBytes: result.usedBytes ?? current.usedBytes
      }
    }
    const probeLabel = HEALTH_STATUS_META[result.probeStatus].label
    const aggLabel = HEALTH_STATUS_META[result.sourceHealthStatus].label
    if (result.probeStatus !== result.sourceHealthStatus) {
      const detailSuffix = result.message ? `：${result.message}` : ''
      ElMessage.warning(
        `「${row.name}」本次探活：${probeLabel}（${formatLatency(result.latencyMs)}），状态机聚合判定为：${aggLabel}${detailSuffix}`
      )
    } else if (result.sourceHealthStatus === 'ONLINE') {
      ElMessage.success(`「${row.name}」探活在线，耗时 ${formatLatency(result.latencyMs)}`)
    } else if (result.sourceHealthStatus === 'DEGRADED') {
      ElMessage.warning(`「${row.name}」探活降级（${formatLatency(result.latencyMs)}）：${result.message || '响应延迟偏高'}`)
    } else {
      ElMessage.error(`「${row.name}」探活离线：${result.message || '节点不可达或鉴权失败'}`)
    }
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : `探活「${row.name}」失败`)
    if (err instanceof ApiError && (err.code === 404 || err.code === 409)) {
      await loadSources()
    }
  } finally {
    probingMap[row.id] = false
  }
}

function openScanDialog(row: StorageSourceResponse) {
  drawerIntentSeq++
  scanningSource.value = row
  scanDialogVisible.value = true
}

async function handleScanned(result: StorageScanResponse) {
  ElMessage.success(
    `扫描完成：新增纳管 ${result.importedFiles} 个文件，幂等跳过 ${result.skippedExisting} 个`
  )
  await loadSources()
}

async function handleDelete(row: StorageSourceResponse) {
  try {
    await ElMessageBox.confirm(
      `确定删除存储源「${row.name}」吗？若该节点下仍存在已纳管文件，后端将拒绝删除以保障元数据一致性。`,
      '删除存储源确认',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger'
      }
    )
  } catch {
    return
  }

  deletingMap[row.id] = true
  try {
    await deleteSource(row.id)
    ElMessage.success(`已删除存储源「${row.name}」`)
    await loadSources()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : `删除「${row.name}」失败`)
    if (err instanceof ApiError && (err.code === 404 || err.code === 409)) {
      await loadSources()
    }
  } finally {
    deletingMap[row.id] = false
  }
}

onMounted(() => {
  loadSources()
})
</script>

<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">异构存储源管理</h1>
        <p class="page-subtitle">
          统一接入本地磁盘、S3/MinIO 与 WebDAV/OpenList 存储节点，敏感凭证采用 AES-256-GCM 密文落库。
        </p>
      </div>
      <div class="header-actions">
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loading"
          @click="loadSources"
        >
          刷新列表
        </el-button>
        <el-button
          type="primary"
          native-type="button"
          :icon="Plus"
          @click="openCreateDrawer"
        >
          新增存储源
        </el-button>
      </div>
    </div>

    <div class="card-grid">
      <el-card shadow="never">
        <div class="kpi-label">已接入存储源</div>
        <div class="kpi-value">{{ sources.length }}</div>
        <div class="kpi-hint">
          LOCAL {{ typeCounts.LOCAL }} · S3 {{ typeCounts.S3 }} · WebDAV {{ typeCounts.WEBDAV }}
        </div>
      </el-card>

      <el-card shadow="never">
        <div class="kpi-label">节点健康分布</div>
        <div class="kpi-value">在线 {{ statusCounts.ONLINE }}</div>
        <div class="kpi-hint">
          降级 {{ statusCounts.DEGRADED }} · 离线 {{ statusCounts.OFFLINE }} · 待探活 {{ statusCounts.UNVERIFIED }} · 停用
          {{ statusCounts.DISABLED }}
        </div>
      </el-card>

      <el-card shadow="never">
        <div class="kpi-label">已启用聚合容量水位</div>
        <div class="kpi-value">
          {{ capacitySummary.percent !== null ? `${capacitySummary.percent}%` : '--' }}
        </div>
        <div class="kpi-hint">
          <template v-if="capacitySummary.counted > 0">
            {{ formatBytes(capacitySummary.usedBytes) }} / {{ formatBytes(capacitySummary.totalBytes) }}（计入
            {{ capacitySummary.counted }} 个节点）
          </template>
          <template v-else>暂无上报总容量的已启用节点</template>
        </div>
      </el-card>

      <el-card shadow="never">
        <div class="kpi-label">最近探活平均延迟</div>
        <div class="kpi-value">{{ formatLatency(latencySummary.avg) }}</div>
        <div class="kpi-hint">
          <template v-if="latencySummary.count > 0">
            最高 {{ formatLatency(latencySummary.max) }}（{{ latencySummary.count }} 个样本）
          </template>
          <template v-else>尚未执行节点探活采样</template>
        </div>
      </el-card>
    </div>

    <el-card shadow="never" class="table-card">
      <template #header>
        <div role="search" class="filter-bar" aria-label="筛选异构存储源">
          <div class="filter-controls">
            <el-input
              v-model="keyword"
              :prefix-icon="Search"
              clearable
              placeholder="搜索名称、路径、端点或桶名"
              class="keyword-input"
              aria-label="关键词搜索存储源"
            />
            <el-select
              v-model="typeFilter"
              class="filter-select"
              aria-label="按存储类型筛选"
            >
              <el-option label="全部类型" value="ALL"/>
              <el-option
                v-for="item in STORAGE_TYPE_OPTIONS"
                :key="item.value"
                :label="item.shortLabel"
                :value="item.value"
              />
            </el-select>
            <el-select
              v-model="statusFilter"
              class="filter-select"
              aria-label="按健康状态筛选"
            >
              <el-option label="全部状态" value="ALL"/>
              <el-option
                v-for="item in statusFilterOptions"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
            <el-button
              v-if="hasActiveFilters"
              native-type="button"
              link
              type="primary"
              @click="resetFilters"
            >
              重置筛选
            </el-button>
          </div>
          <span class="filter-count">
            显示 {{ filteredSources.length }} / {{ sources.length }} 个节点
          </span>
        </div>
      </template>

      <el-alert
        v-if="loadError"
        type="error"
        role="alert"
        :title="loadError"
        :closable="false"
        show-icon
        class="load-error"
      >
        <el-button native-type="button" size="small" @click="loadSources">
          重新加载
        </el-button>
      </el-alert>

      <el-empty
        v-if="!loading && !loadError && sources.length === 0"
        description="尚未接入任何异构存储源，请先添加本地目录、S3/MinIO 或 WebDAV 节点。"
      >
        <el-button type="primary" native-type="button" :icon="Plus" @click="openCreateDrawer">
          立即新增存储源
        </el-button>
      </el-empty>

      <el-empty
        v-else-if="!loading && !loadError && filteredSources.length === 0"
        description="当前筛选条件下没有匹配的存储源。"
      >
        <el-button native-type="button" @click="resetFilters">重置筛选</el-button>
      </el-empty>

      <div
        v-else-if="sources.length > 0 || loading"
        class="table-container"
        role="region"
        aria-label="异构存储源列表"
      >
        <el-table
          v-loading="loading"
          :data="filteredSources"
          row-key="id"
          stripe
          style="inline-size: 100%"
        >
          <el-table-column label="存储源" min-width="200">
            <template #default="{ row }">
              <div class="source-name-row">
                <span class="source-name">{{ row.name }}</span>
                <el-tag size="small" effect="plain">
                  {{ getStorageTypeShortLabel(row.sourceType) }}
                </el-tag>
              </div>
              <div class="cell-sub">
                ID {{ row.id }} · {{ getCredentialSummary(row) }}
              </div>
            </template>
          </el-table-column>

          <el-table-column label="存储定位（脱敏）" min-width="220" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="mono-text">{{ summarizeSourceLocation(row) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="容量水位" min-width="175">
            <template #default="{ row }">
              <template v-if="calcUsagePercent(row.usedBytes, row.totalBytes) !== null">
                <el-progress
                  :percentage="calcUsagePercent(row.usedBytes, row.totalBytes) ?? 0"
                  :status="getProgressStatus(calcUsagePercent(row.usedBytes, row.totalBytes) ?? 0)"
                  :stroke-width="7"
                />
                <div class="cell-sub">
                  {{ formatBytes(row.usedBytes) }} / {{ formatBytes(row.totalBytes) }}
                </div>
              </template>
              <template v-else>
                <div class="capacity-empty">已用 {{ formatBytes(row.usedBytes) }}</div>
                <div class="cell-sub">未配置配额 / 待探活</div>
              </template>
            </template>
          </el-table-column>

          <el-table-column label="权重" width="76" align="center">
            <template #default="{ row }">
              <span class="weight-badge">{{ row.priorityWeight }}</span>
            </template>
          </el-table-column>

          <el-table-column label="健康状态与最近探活" min-width="175">
            <template #default="{ row }">
              <div class="status-row">
                <el-tag
                  :type="HEALTH_STATUS_META[row.healthStatus as HealthStatus].tagType"
                  size="small"
                  effect="light"
                >
                  {{ HEALTH_STATUS_META[row.healthStatus as HealthStatus].symbol }}
                  {{ HEALTH_STATUS_META[row.healthStatus as HealthStatus].label }}
                </el-tag>
                <span class="latency-text">{{ formatLatency(row.lastLatencyMs) }}</span>
              </div>
              <div class="cell-sub">{{ formatDateTime(row.lastProbedAt) }}</div>
            </template>
          </el-table-column>

          <el-table-column label="启用" width="80" align="center">
            <template #default="{ row }">
              <el-switch
                :model-value="row.healthStatus !== 'DISABLED'"
                :loading="Boolean(togglingMap[row.id])"
                :disabled="isRowBusy(row.id) && !togglingMap[row.id]"
                :aria-label="`切换 ${row.name} 启用状态`"
                @change="(val: string | number | boolean) => handleToggleStatus(row, Boolean(val))"
              />
            </template>
          </el-table-column>

          <el-table-column label="操作" width="220" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button
                  link
                  type="primary"
                  native-type="button"
                  :loading="Boolean(probingMap[row.id])"
                  :disabled="row.healthStatus === 'DISABLED' || (isRowBusy(row.id) && !probingMap[row.id])"
                  :aria-label="`探活 ${row.name}`"
                  @click="handleProbe(row)"
                >
                  探活
                </el-button>
                <el-button
                  link
                  type="primary"
                  native-type="button"
                  :disabled="row.healthStatus === 'DISABLED' || isRowBusy(row.id)"
                  :aria-label="`扫描 ${row.name}`"
                  @click="openScanDialog(row)"
                >
                  扫描
                </el-button>
                <el-button
                  link
                  type="primary"
                  native-type="button"
                  :loading="Boolean(loadingDetailMap[row.id])"
                  :disabled="isRowBusy(row.id) && !loadingDetailMap[row.id]"
                  :aria-label="`编辑 ${row.name}`"
                  @click="openEditDrawer(row)"
                >
                  编辑
                </el-button>
                <el-button
                  link
                  type="danger"
                  native-type="button"
                  :loading="Boolean(deletingMap[row.id])"
                  :disabled="isRowBusy(row.id) && !deletingMap[row.id]"
                  :aria-label="`删除 ${row.name}`"
                  @click="handleDelete(row)"
                >
                  删除
                </el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </el-card>

    <StorageSourceFormDrawer
      v-model="drawerVisible"
      :mode="drawerMode"
      :source="editingSource"
      @saved="handleSourceSaved"
    />

    <StorageScanDialog
      v-model="scanDialogVisible"
      :source="scanningSource"
      @scanned="handleScanned"
      @sync-needed="loadSources"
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

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.filter-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.keyword-input {
  inline-size: 260px;
  max-inline-size: 100%;
}

.filter-select {
  inline-size: 136px;
}

.filter-count {
  font-size: 0.82rem;
  color: var(--mcd-text-muted);
}

.load-error {
  margin-block-end: 16px;
}

.table-container {
  inline-size: 100%;
  min-inline-size: 0;
}

.source-name-row,
.status-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.source-name {
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.cell-sub {
  margin-block-start: 3px;
  font-size: 0.76rem;
  color: var(--mcd-text-muted);
}

.mono-text {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.8rem;
  color: var(--mcd-text-secondary);
}

.capacity-empty {
  font-size: 0.82rem;
  color: var(--mcd-text-secondary);
}

.weight-badge {
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.latency-text {
  font-size: 0.78rem;
  color: var(--mcd-text-secondary);
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

@media (max-width: 640px) {
  .keyword-input,
  .filter-select {
    inline-size: 100%;
  }
}
</style>
