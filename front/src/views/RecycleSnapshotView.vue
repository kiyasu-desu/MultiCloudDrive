<script setup lang="ts">
import {ref, watch} from 'vue'
import {useRoute, useRouter} from 'vue-router'
import {ArrowLeft, Refresh} from '@element-plus/icons-vue'
import RecycleBinPanel from '@/components/recycle/RecycleBinPanel.vue'
import {parseRecycleSnapshotTab, type RecycleSnapshotTab} from '@/utils/recycleSnapshot'

const route = useRoute()
const router = useRouter()

const activeTab = ref<RecycleSnapshotTab>(parseRecycleSnapshotTab(route.query.tab))
const recyclePanelRef = ref<{ refresh: () => Promise<void> } | null>(null)
const snapshotsDirty = ref(false)

function handleTabChange(nextTabName: string | number) {
  const nextTab: RecycleSnapshotTab = nextTabName === 'snapshots' ? 'snapshots' : 'recycle'
  activeTab.value = nextTab
  if (parseRecycleSnapshotTab(route.query.tab) !== nextTab) {
    void router.replace({
      path: '/recycle',
      query: {...route.query, tab: nextTab}
    })
  }
  if (nextTab === 'recycle') {
    void recyclePanelRef.value?.refresh()
  }
}

function handleRecycleMutated() {
  snapshotsDirty.value = true
}

function handleRefreshActive() {
  if (activeTab.value === 'recycle') {
    void recyclePanelRef.value?.refresh()
  }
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
      if (parsed === 'recycle') {
        void recyclePanelRef.value?.refresh()
      }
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
          :disabled="activeTab === 'snapshots'"
          @click="handleRefreshActive"
        >
          刷新当前页
        </el-button>
      </div>
    </div>

    <el-card shadow="never">
      <el-tabs :model-value="activeTab" @tab-change="handleTabChange">
        <el-tab-pane label="虚拟回收站" name="recycle">
          <RecycleBinPanel ref="recyclePanelRef" @mutated="handleRecycleMutated" />
        </el-tab-pane>

        <el-tab-pane label="操作快照与回滚" name="snapshots">
          <el-empty
            description="操作快照批次筛选、逐节点三态对照与一键回滚列表将在后续切片中接入。"
          >
            <el-button type="primary" native-type="button" @click="handleTabChange('recycle')">
              返回虚拟回收站
            </el-button>
          </el-empty>
          <p v-if="snapshotsDirty" class="dirty-hint" role="status">
            回收站已产生新的变更记录，快照历史面板接入后将自动同步刷新。
          </p>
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

.dirty-hint {
  margin: 0;
  text-align: center;
  font-size: 0.82rem;
  color: var(--mcd-text-muted);
}
</style>
