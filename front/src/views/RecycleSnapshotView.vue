<script setup lang="ts">
import {ref, watch} from 'vue'
import {useRoute, useRouter} from 'vue-router'
import {ArrowLeft, Refresh} from '@element-plus/icons-vue'
import RecycleBinPanel from '@/components/recycle/RecycleBinPanel.vue'
import SnapshotHistoryPanel from '@/components/recycle/SnapshotHistoryPanel.vue'
import {parseRecycleSnapshotTab, type RecycleSnapshotTab} from '@/utils/recycleSnapshot'

const route = useRoute()
const router = useRouter()

const activeTab = ref<RecycleSnapshotTab>(parseRecycleSnapshotTab(route.query.tab))
const recyclePanelRef = ref<{ refresh: () => Promise<void> } | null>(null)
const snapshotPanelRef = ref<{ refresh: () => Promise<void> } | null>(null)
const recycleDirty = ref(false)
const snapshotsDirty = ref(false)

function syncTabPanel(nextTab: RecycleSnapshotTab) {
  if (nextTab === 'recycle') {
    recycleDirty.value = false
    if (recyclePanelRef.value) {
      void recyclePanelRef.value.refresh()
    }
    return
  }
  snapshotsDirty.value = false
  if (snapshotPanelRef.value) {
    void snapshotPanelRef.value.refresh()
  }
}

function handleTabChange(nextTabName: string | number) {
  const nextTab: RecycleSnapshotTab = nextTabName === 'snapshots' ? 'snapshots' : 'recycle'
  activeTab.value = nextTab
  if (parseRecycleSnapshotTab(route.query.tab) !== nextTab) {
    void router.replace({
      path: '/recycle',
      query: {...route.query, tab: nextTab}
    })
  }
  syncTabPanel(nextTab)
}

function handleRecycleMutated() {
  snapshotsDirty.value = true
}

function handleSnapshotRolledBack() {
  recycleDirty.value = true
}

function handleRefreshActive() {
  syncTabPanel(activeTab.value)
}

function goBackToVfs() {
  void router.push('/vfs')
}

watch(
  () => route.query.tab,
  (rawTab) => {
    const parsed = parseRecycleSnapshotTab(rawTab)
    if (parsed !== activeTab.value) {
      activeTab.value = parsed
      syncTabPanel(parsed)
    }
  }
)
</script>

<template>
  <section class="module-page">
    <div class="page-intro">
      <div>
        <h1 class="page-title">回收站与操作快照</h1>
        <p class="page-subtitle">
          软删除隔离暂存、引用计数安全物理销毁，以及基于事务快照的一键回滚（Undo）。
        </p>
      </div>
      <div class="header-actions">
        <el-button native-type="button" :icon="ArrowLeft" @click="goBackToVfs">
          返回 VFS 工作台
        </el-button>
        <el-button
          native-type="button"
          :icon="Refresh"
          @click="handleRefreshActive"
        >
          刷新当前页
        </el-button>
      </div>
    </div>

    <el-card shadow="never">
      <el-tabs :model-value="activeTab" @tab-change="handleTabChange">
        <el-tab-pane name="recycle" lazy>
          <template #label>
            <span class="tab-label">
              虚拟回收站
              <span v-if="recycleDirty" class="dirty-dot" aria-hidden="true" />
            </span>
          </template>
          <RecycleBinPanel ref="recyclePanelRef" @mutated="handleRecycleMutated" />
        </el-tab-pane>

        <el-tab-pane name="snapshots" lazy>
          <template #label>
            <span class="tab-label">
              操作快照与回滚
              <span v-if="snapshotsDirty" class="dirty-dot" aria-hidden="true" />
            </span>
          </template>
          <SnapshotHistoryPanel
            ref="snapshotPanelRef"
            @rolled-back="handleSnapshotRolledBack"
          />
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </section>
</template>

<style scoped>
.header-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.dirty-dot {
  inline-size: 6px;
  block-size: 6px;
  border-radius: 50%;
  background-color: var(--mcd-accent);
  flex-shrink: 0;
}
</style>
