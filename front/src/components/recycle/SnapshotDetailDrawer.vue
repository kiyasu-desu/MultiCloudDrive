<script setup lang="ts">
import {computed, ref, watch} from 'vue'
import {Document, Folder, Refresh, RefreshLeft} from '@element-plus/icons-vue'
import {
  getSnapshotBatchDetail,
  type SnapshotBatchDetailResponse,
  type SnapshotBatchSummary,
  type SnapshotItemDetail
} from '@/api/snapshots'
import {
  canTriggerSnapshotRollback,
  describeSnapshotItemTransition,
  formatOriginalParentLabel,
  formatSnapshotBatchHeadline,
  formatSnapshotParentLabel,
  getNodeStatusMeta,
  getOperationTypeMeta,
  getSnapshotStatusMeta
} from '@/utils/recycleSnapshot'
import {formatDateTime} from '@/utils/storageSource'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    batchId: string | null
    rollbackBusy?: boolean
  }>(),
  {
    rollbackBusy: false
  }
)

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'request-rollback': [batch: SnapshotBatchSummary]
}>()

const detail = ref<SnapshotBatchDetailResponse | null>(null)
const loading = ref(false)
const loadError = ref('')

let loadSeq = 0

const nonRollbackReason = computed(() => {
  if (!detail.value) {
    return ''
  }
  const explicit = detail.value.nonRollbackReason?.trim()
  if (explicit) {
    return explicit
  }
  if (detail.value.status === 'ROLLED_BACK') {
    return '该批次已完成回滚，不可重复执行'
  }
  return '该批次关联节点状态已变化，暂不支持回滚'
})

const pathOnlyDriftedCount = computed(() => {
  if (!detail.value) {
    return 0
  }
  return detail.value.items.filter((item) => describeSnapshotItemTransition(item).pathOnlyDrifted)
    .length
})

const canRollback = computed(() =>
  canTriggerSnapshotRollback(detail.value, loading.value, loadError.value, props.rollbackBusy)
)

const decoratedItems = computed(() => {
  if (!detail.value) {
    return []
  }
  return detail.value.items.map((item) => ({
    item,
    transition: describeSnapshotItemTransition(item)
  }))
})

function formatItemTitle(item: SnapshotItemDetail): string {
  if (item.beforeState.name !== item.afterState.name) {
    return `${item.beforeState.name} → ${item.afterState.name}`
  }
  return item.afterState.name
}

function toBatchSummary(data: SnapshotBatchDetailResponse): SnapshotBatchSummary {
  return {
    batchId: data.batchId,
    opType: data.opType,
    status: data.status,
    targetCount: data.targetCount,
    summary: data.summary,
    rollbackable: data.rollbackable,
    nonRollbackReason: data.nonRollbackReason,
    createdAt: data.createdAt,
    rolledBackAt: data.rolledBackAt
  }
}

async function loadDetail(
  targetBatchId?: string | null,
  options: { clearOnError?: boolean } = {}
): Promise<void> {
  const id = (targetBatchId ?? props.batchId)?.trim() ?? ''
  if (!id) {
    return
  }
  if (detail.value && detail.value.batchId !== id) {
    detail.value = null
  }
  const clearOnError = options.clearOnError ?? false
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const response = await getSnapshotBatchDetail(id)
    if (seq !== loadSeq) {
      return
    }
    detail.value = response
  } catch (err) {
    if (seq !== loadSeq) {
      return
    }
    if (clearOnError) {
      detail.value = null
    }
    loadError.value = err instanceof Error ? err.message : '加载操作快照详情失败，请重试'
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

function handleVisibleChange(nextVisible: boolean) {
  if (!nextVisible && props.rollbackBusy) {
    return
  }
  emit('update:modelValue', nextVisible)
}

function handleClose() {
  if (props.rollbackBusy) {
    return
  }
  emit('update:modelValue', false)
}

function handleRequestRollback() {
  if (!detail.value || !canRollback.value) {
    return
  }
  emit('request-rollback', toBatchSummary(detail.value))
}

watch(
  [() => props.modelValue, () => props.batchId],
  ([visible, nextBatchId]) => {
    if (!visible || !nextBatchId) {
      loadSeq += 1
      loading.value = false
      return
    }
    void loadDetail(nextBatchId, {clearOnError: true})
  },
  {immediate: true}
)

defineExpose({
  refresh: () => loadDetail(undefined, {clearOnError: false})
})
</script>

<template>
  <el-drawer
    :model-value="modelValue"
    size="min(760px, 95vw)"
    append-to-body
    destroy-on-close
    :close-on-click-modal="!rollbackBusy"
    :close-on-press-escape="!rollbackBusy"
    :show-close="!rollbackBusy"
    @update:model-value="handleVisibleChange"
  >
    <template #header>
      <h2 class="drawer-title">操作快照详情对照</h2>
    </template>

    <div v-loading="loading" class="drawer-body">
      <el-alert
        v-if="loadError"
        type="error"
        role="alert"
        :title="loadError"
        :closable="false"
        show-icon
        class="section-gap"
      >
        <div class="error-actions">
          <el-button native-type="button" size="small" @click="loadDetail()">
            重新加载
          </el-button>
        </div>
      </el-alert>

      <template v-if="detail">
        <section class="batch-card section-gap" aria-label="快照批次摘要">
          <div class="tag-row">
            <el-tag
              size="small"
              effect="light"
              :type="getOperationTypeMeta(detail.opType).tagType"
            >
              {{ getOperationTypeMeta(detail.opType).label }}
            </el-tag>
            <el-tag
              size="small"
              effect="plain"
              :type="getSnapshotStatusMeta(detail.status).tagType"
            >
              {{ getSnapshotStatusMeta(detail.status).label }}
            </el-tag>
            <el-tag
              size="small"
              effect="light"
              :type="detail.rollbackable ? 'success' : 'info'"
            >
              {{ detail.rollbackable ? '可一键回滚' : '不可回滚' }}
            </el-tag>
          </div>

          <h3 class="batch-headline">{{ formatSnapshotBatchHeadline(detail) }}</h3>

          <dl class="meta-grid">
            <div class="meta-item meta-item-wide">
              <dt>批次号</dt>
              <dd><code class="mono-text">{{ detail.batchId }}</code></dd>
            </div>
            <div class="meta-item">
              <dt>涉及节点</dt>
              <dd>{{ detail.targetCount }} 项</dd>
            </div>
            <div class="meta-item">
              <dt>操作时间</dt>
              <dd>{{ formatDateTime(detail.createdAt) }}</dd>
            </div>
            <div class="meta-item">
              <dt>回滚时间</dt>
              <dd>{{ detail.rolledBackAt ? formatDateTime(detail.rolledBackAt) : '未回滚' }}</dd>
            </div>
          </dl>
        </section>

        <el-alert
          v-if="!detail.rollbackable"
          type="warning"
          show-icon
          :closable="false"
          class="section-gap"
          title="当前批次不可回滚"
          :description="nonRollbackReason"
        />

        <el-alert
          v-else-if="detail.status === 'COMMITTED' && pathOnlyDriftedCount > 0"
          type="info"
          show-icon
          :closable="false"
          class="section-gap"
          :title="`检测到 ${pathOnlyDriftedCount} 个节点所在上级路径已变化（不影响回滚）`"
          description="上级目录发生更名或移动导致当前逻辑路径变化，节点本身仍与操作后快照一致，可安全执行回滚。"
        />

        <section aria-label="逐节点三态对照">
          <div class="list-header">
            <h3 class="section-title">逐节点状态对照（{{ decoratedItems.length }}）</h3>
          </div>

          <el-empty
            v-if="decoratedItems.length === 0"
            description="该批次未包含可展示的节点快照记录。"
          />

          <ul v-else class="item-list" role="list">
            <li
              v-for="{item, transition} in decoratedItems"
              :key="item.snapshotId"
              class="item-card"
            >
              <div class="item-header">
                <div class="item-title-group">
                  <el-icon
                    class="node-icon"
                    :class="item.afterState.nodeType === 'DIR' ? 'is-folder' : 'is-file'"
                    aria-hidden="true"
                  >
                    <Folder v-if="item.afterState.nodeType === 'DIR'" />
                    <Document v-else />
                  </el-icon>
                  <el-tag size="small" effect="plain" type="info">
                    {{ item.afterState.nodeType === 'DIR' ? '目录' : '文件' }}
                  </el-tag>
                  <span class="item-name">{{ formatItemTitle(item) }}</span>
                  <span class="node-id mono-text">#{{ item.targetNodeId }}</span>
                </div>
                <div class="diff-tags">
                  <el-tag v-if="transition.pathChanged" size="small" effect="plain" type="primary">
                    路径已变更
                  </el-tag>
                  <el-tag v-if="transition.statusChanged" size="small" effect="plain" type="warning">
                    状态已变更
                  </el-tag>
                  <el-tag
                    size="small"
                    effect="light"
                    :type="transition.driftedFromAfter ? 'danger' : 'success'"
                  >
                    {{ transition.driftedFromAfter ? '当前已漂移' : '与操作后一致' }}
                  </el-tag>
                </div>
              </div>

              <div class="state-grid">
                <div class="state-col">
                  <div class="state-col-head">
                    <span class="state-label">变更前（Before）</span>
                    <el-tag
                      size="small"
                      effect="plain"
                      :type="getNodeStatusMeta(item.beforeState.status).tagType"
                    >
                      {{ getNodeStatusMeta(item.beforeState.status).label }}
                    </el-tag>
                  </div>
                  <div class="state-field">
                    <span class="field-key">名称</span>
                    <span class="field-val">{{ item.beforeState.name }}</span>
                  </div>
                  <div class="state-field">
                    <span class="field-key">路径</span>
                    <code class="field-path">{{ item.beforeState.logicalPath }}</code>
                  </div>
                  <div class="state-field">
                    <span class="field-key">父目录</span>
                    <span class="field-val mono-text">
                      {{ formatSnapshotParentLabel(item.beforeState.parentId, item.beforeState.status) }}
                    </span>
                  </div>
                  <template v-if="item.beforeState.status === 'RECYCLED'">
                    <div class="state-field">
                      <span class="field-key">原父目录</span>
                      <span class="field-val mono-text">
                        {{ formatOriginalParentLabel(item.beforeState.originalParentId) }}
                      </span>
                    </div>
                    <div class="state-field">
                      <span class="field-key">移入时间</span>
                      <span class="field-val">{{ formatDateTime(item.beforeState.deletedAt) }}</span>
                    </div>
                  </template>
                </div>

                <div class="state-col">
                  <div class="state-col-head">
                    <span class="state-label">变更后（After）</span>
                    <el-tag
                      size="small"
                      effect="plain"
                      :type="getNodeStatusMeta(item.afterState.status).tagType"
                    >
                      {{ getNodeStatusMeta(item.afterState.status).label }}
                    </el-tag>
                  </div>
                  <div class="state-field">
                    <span class="field-key">名称</span>
                    <span
                      class="field-val"
                      :class="{'is-changed': item.beforeState.name !== item.afterState.name}"
                    >
                      {{ item.afterState.name }}
                    </span>
                  </div>
                  <div class="state-field">
                    <span class="field-key">路径</span>
                    <code class="field-path" :class="{'is-changed': transition.pathChanged}">
                      {{ item.afterState.logicalPath }}
                    </code>
                  </div>
                  <div class="state-field">
                    <span class="field-key">父目录</span>
                    <span class="field-val mono-text">
                      {{ formatSnapshotParentLabel(item.afterState.parentId, item.afterState.status) }}
                    </span>
                  </div>
                  <template v-if="item.afterState.status === 'RECYCLED'">
                    <div class="state-field">
                      <span class="field-key">原父目录</span>
                      <span class="field-val mono-text">
                        {{ formatOriginalParentLabel(item.afterState.originalParentId) }}
                      </span>
                    </div>
                    <div class="state-field">
                      <span class="field-key">移入时间</span>
                      <span class="field-val">{{ formatDateTime(item.afterState.deletedAt) }}</span>
                    </div>
                  </template>
                </div>

                <div
                  class="state-col"
                  :class="{'is-drifted': transition.driftedFromAfter}"
                >
                  <div class="state-col-head">
                    <span class="state-label">当前实时（Current）</span>
                    <el-tag
                      v-if="!item.currentState.exists"
                      size="small"
                      effect="light"
                      type="danger"
                    >
                      记录已不存在
                    </el-tag>
                    <el-tag
                      v-else-if="item.currentState.status"
                      size="small"
                      effect="plain"
                      :type="getNodeStatusMeta(item.currentState.status).tagType"
                    >
                      {{ getNodeStatusMeta(item.currentState.status).label }}
                    </el-tag>
                  </div>

                  <p v-if="!item.currentState.exists" class="missing-note">
                    该节点记录已被物理清除，无法还原至此节点。
                  </p>
                  <template v-else>
                    <div class="state-field">
                      <span class="field-key">名称</span>
                      <span class="field-val">{{ item.currentState.name || '--' }}</span>
                    </div>
                    <div class="state-field">
                      <span class="field-key">路径</span>
                      <code class="field-path">{{ item.currentState.logicalPath || '--' }}</code>
                    </div>
                    <div class="state-field">
                      <span class="field-key">父目录</span>
                      <span class="field-val mono-text">
                        {{ formatSnapshotParentLabel(item.currentState.parentId, item.currentState.status) }}
                      </span>
                    </div>
                    <template v-if="item.currentState.status === 'RECYCLED'">
                      <div class="state-field">
                        <span class="field-key">原父目录</span>
                        <span class="field-val mono-text">
                          {{ formatOriginalParentLabel(item.currentState.originalParentId) }}
                        </span>
                      </div>
                      <div class="state-field">
                        <span class="field-key">移入时间</span>
                        <span class="field-val">{{ formatDateTime(item.currentState.deletedAt) }}</span>
                      </div>
                    </template>
                    <p v-if="transition.driftedFromAfter" class="drift-note">
                      与操作后快照不一致
                    </p>
                  </template>
                </div>
              </div>
            </li>
          </ul>
        </section>
      </template>

      <el-empty
        v-else-if="!loading && !loadError"
        description="请选择一个操作快照批次以查看变更详情。"
      />
    </div>

    <template #footer>
      <div class="drawer-footer">
        <el-button
          native-type="button"
          :icon="Refresh"
          :loading="loading"
          :disabled="rollbackBusy || !batchId"
          @click="loadDetail()"
        >
          刷新实时状态
        </el-button>
        <div class="footer-actions">
          <el-button native-type="button" :disabled="rollbackBusy" @click="handleClose">
            关闭
          </el-button>
          <el-button
            v-if="detail?.rollbackable"
            type="primary"
            native-type="button"
            :icon="RefreshLeft"
            :loading="rollbackBusy"
            :disabled="!canRollback"
            @click="handleRequestRollback"
          >
            一键回滚此批次
          </el-button>
          <el-tooltip
            v-else-if="detail"
            :content="nonRollbackReason"
            placement="top"
          >
            <span class="action-tooltip-wrap">
              <el-button
                native-type="button"
                type="info"
                :icon="RefreshLeft"
                disabled
              >
                不可回滚
              </el-button>
            </span>
          </el-tooltip>
        </div>
      </div>
    </template>
  </el-drawer>
</template>

<style scoped>
.drawer-title {
  margin: 0;
  font-size: 1.05rem;
  font-weight: 650;
  color: var(--mcd-text-primary);
}

.drawer-body {
  min-block-size: 200px;
  overscroll-behavior: contain;
}

.section-gap {
  margin-block-end: 14px;
}

.error-actions {
  margin-block-start: 8px;
}

.batch-card {
  padding: 14px 16px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-page);
}

.tag-row,
.diff-tags,
.item-title-group,
.footer-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.batch-headline {
  margin: 10px 0 12px;
  font-size: 0.98rem;
  font-weight: 650;
  color: var(--mcd-text-primary);
  word-break: break-word;
}

.meta-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px 14px;
  margin: 0;
}

.meta-item-wide {
  grid-column: 1 / -1;
}

.meta-item dt {
  font-size: 0.74rem;
  color: var(--mcd-text-muted);
  margin-block-end: 2px;
}

.meta-item dd {
  margin: 0;
  font-size: 0.82rem;
  color: var(--mcd-text-primary);
  word-break: break-all;
}

.list-header {
  margin-block-end: 10px;
}

.section-title {
  margin: 0;
  font-size: 0.9rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.item-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.item-card {
  padding: 12px 14px;
  border: 1px solid var(--mcd-border);
  border-radius: 8px;
  background-color: var(--mcd-bg-surface);
}

.item-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-block-end: 10px;
}

.node-icon {
  font-size: 1.05rem;
  flex-shrink: 0;
}

.node-icon.is-folder {
  color: #d97706;
}

.node-icon.is-file {
  color: var(--mcd-accent);
}

.item-name {
  font-size: 0.88rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
  word-break: break-word;
}

.node-id {
  font-size: 0.75rem;
  color: var(--mcd-text-muted);
}

.state-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.state-col {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px;
  border: 1px solid var(--mcd-border);
  border-radius: 6px;
  background-color: var(--mcd-bg-page);
  min-inline-size: 0;
}

.state-col.is-drifted {
  border-color: #fca5a5;
  background-color: #fef2f2;
}

.state-col-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.state-label {
  font-size: 0.75rem;
  font-weight: 600;
  color: var(--mcd-text-secondary);
}

.state-field {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-inline-size: 0;
}

.field-key {
  font-size: 0.72rem;
  color: var(--mcd-text-muted);
}

.field-val {
  font-size: 0.8rem;
  color: var(--mcd-text-primary);
  word-break: break-word;
}

.field-path {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.74rem;
  color: var(--mcd-text-secondary);
  word-break: break-all;
}

.is-changed {
  color: var(--mcd-accent);
  font-weight: 600;
}

.missing-note,
.drift-note {
  margin: 2px 0 0;
  font-size: 0.76rem;
  line-height: 1.45;
  color: #b91c1c;
}

.mono-text {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
}

.drawer-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.action-tooltip-wrap {
  display: inline-flex;
}

@media (max-width: 640px) {
  .meta-grid,
  .state-grid {
    grid-template-columns: 1fr;
  }
}
</style>
