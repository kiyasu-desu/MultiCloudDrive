<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import {
  DataAnalysis,
  FolderOpened,
  Connection,
  Files,
  Delete,
  Fold,
  Expand,
  Refresh
} from '@element-plus/icons-vue'
import { useAppStore } from '@/stores/app'

const route = useRoute()
const appStore = useAppStore()
const mainContentRef = ref<HTMLElement | null>(null)

const navItems = [
  { path: '/dashboard', label: '全景看板', icon: DataAnalysis },
  { path: '/vfs', label: '文件工作台', icon: FolderOpened },
  { path: '/sources', label: '存储源管理', icon: Connection },
  { path: '/dedup', label: '重复文件清洗', icon: Files },
  { path: '/recycle', label: '回收站与快照', icon: Delete }
]

const currentTitle = computed(() =>
  typeof route.meta.title === 'string' ? route.meta.title : 'MultiCloudDrive'
)

const statusMeta = computed(() => {
  switch (appStore.probeState) {
    case 'up':
      return { type: 'success' as const, label: '服务在线 · DB 正常' }
    case 'loading':
      return { type: 'info' as const, label: '正在探活…' }
    case 'down':
      return { type: 'danger' as const, label: '服务离线' }
    default:
      return { type: 'info' as const, label: '待检测' }
  }
})

function resetMainScroll() {
  if (mainContentRef.value) {
    mainContentRef.value.scrollTop = 0
    mainContentRef.value.scrollLeft = 0
  }
}

watch(
  [() => route.path, () => route.query.dir, () => route.query.tab],
  () => {
    resetMainScroll()
  }
)

onMounted(() => {
  appStore.refreshHealth()
})
</script>

<template>
  <a href="#main-content" class="skip-link visually-hidden">跳转到主内容</a>

  <div class="app-shell" :class="{ 'is-collapsed': appStore.sidebarCollapsed }">
    <aside class="app-sidebar" aria-label="系统侧边栏">
      <div class="brand">
        <span class="brand-mark" aria-hidden="true">M</span>
        <div v-if="!appStore.sidebarCollapsed" class="brand-text">
          <div class="brand-name">MultiCloudDrive</div>
          <div class="brand-caption">异构云存储聚合平台</div>
        </div>
      </div>

      <nav class="sidebar-nav" aria-label="主导航">
        <ul class="nav-list">
          <li v-for="item in navItems" :key="item.path">
            <RouterLink
              :to="item.path"
              class="nav-link"
              :class="{ 'is-active': route.path === item.path }"
              :aria-current="route.path === item.path ? 'page' : undefined"
              :aria-label="appStore.sidebarCollapsed ? item.label : undefined"
            >
              <el-icon class="nav-icon" aria-hidden="true">
                <component :is="item.icon" />
              </el-icon>
              <span v-if="!appStore.sidebarCollapsed" class="nav-label">{{ item.label }}</span>
            </RouterLink>
          </li>
        </ul>
      </nav>
    </aside>

    <div class="app-body">
      <header class="app-header">
        <div class="header-left">
          <el-button
            text
            :icon="appStore.sidebarCollapsed ? Expand : Fold"
            :aria-label="appStore.sidebarCollapsed ? '展开侧边栏' : '折叠侧边栏'"
            @click="appStore.toggleSidebar"
          />
          <span class="header-title">{{ currentTitle }}</span>
        </div>

        <div class="header-right">
          <el-tag :type="statusMeta.type" effect="light" round>
            {{ statusMeta.label }}
          </el-tag>
          <span v-if="appStore.lastCheckedAt" class="checked-time">
            检测于 {{ appStore.lastCheckedAt }}
          </span>
          <el-button
            size="small"
            :icon="Refresh"
            :loading="appStore.probeState === 'loading'"
            @click="appStore.refreshHealth"
          >
            刷新状态
          </el-button>
        </div>
      </header>

      <main id="main-content" ref="mainContentRef" class="app-main" tabindex="-1">
        <RouterView />
      </main>
    </div>
  </div>
</template>

<style scoped>
.app-shell {
  display: grid;
  grid-template-columns: var(--sidebar-width) minmax(0, 1fr);
  grid-template-rows: minmax(0, 1fr);
  block-size: 100vh;
  block-size: 100dvb;
  max-block-size: 100%;
  overflow: clip;
  transition: grid-template-columns 0.2s ease;
}

.app-shell.is-collapsed {
  --sidebar-width: 72px;
}

.app-sidebar {
  display: flex;
  flex-direction: column;
  min-block-size: 0;
  overflow: clip;
  background-color: var(--mcd-bg-sidebar);
  border-inline-end: 1px solid var(--mcd-border);
}

.brand {
  display: flex;
  align-items: center;
  flex-shrink: 0;
  gap: 12px;
  block-size: var(--header-height);
  padding-inline: 18px;
  border-block-end: 1px solid var(--mcd-border);
}

.brand-mark {
  display: grid;
  place-items: center;
  flex-shrink: 0;
  inline-size: 32px;
  block-size: 32px;
  border-radius: 8px;
  background-color: var(--mcd-accent);
  color: #ffffff;
  font-weight: 700;
  font-size: 1rem;
}

.brand-text {
  min-inline-size: 0;
}

.brand-name {
  font-size: 0.95rem;
  font-weight: 650;
  color: var(--mcd-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.brand-caption {
  font-size: 0.72rem;
  color: var(--mcd-text-muted);
  white-space: nowrap;
}

.sidebar-nav {
  flex: 1 1 auto;
  min-block-size: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding-block: 12px;
  padding-inline: 10px;
}

.nav-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 4px;
}

.nav-link {
  display: flex;
  align-items: center;
  gap: 10px;
  min-block-size: 40px;
  padding-inline: 12px;
  border-radius: 8px;
  color: var(--mcd-text-secondary);
  text-decoration: none;
  font-size: 0.9rem;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.nav-link:hover {
  background-color: #f3f4f6;
  color: var(--mcd-text-primary);
}

.nav-link.is-active {
  background-color: var(--mcd-accent-soft);
  color: var(--mcd-accent);
  font-weight: 600;
}

.nav-icon {
  flex-shrink: 0;
  font-size: 1.1rem;
}

.nav-label {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.app-body {
  display: grid;
  grid-template-rows: minmax(var(--header-height), auto) minmax(0, 1fr);
  min-inline-size: 0;
  min-block-size: 0;
}

.app-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  min-block-size: var(--header-height);
  padding-block: 8px;
  padding-inline: 20px;
  background-color: var(--mcd-bg-surface);
  border-block-end: 1px solid var(--mcd-border);
}

.header-left,
.header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.header-title {
  font-size: 1rem;
  font-weight: 600;
  color: var(--mcd-text-primary);
}

.checked-time {
  font-size: 0.78rem;
  color: var(--mcd-text-muted);
}

.app-main {
  min-inline-size: 0;
  min-block-size: 0;
  padding-block: 24px;
  padding-inline: 24px;
  overflow-y: auto;
  scrollbar-gutter: stable;
  overscroll-behavior: contain;
}

@media (max-width: 768px) {
  .checked-time {
    display: none;
  }

  .app-main {
    padding: 16px;
  }
}
</style>
