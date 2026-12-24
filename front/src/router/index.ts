import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AppShell from '@/layout/AppShell.vue'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    component: AppShell,
    redirect: '/dashboard',
    children: [
      {
        path: 'dashboard',
        name: 'dashboard',
        component: () => import('@/views/DashboardView.vue'),
        meta: { title: '多云全景监控看板' }
      },
      {
        path: 'vfs',
        name: 'vfs',
        component: () => import('@/views/VfsWorkspaceView.vue'),
        meta: { title: 'VFS 统一文件工作台' }
      },
      {
        path: 'sources',
        name: 'sources',
        component: () => import('@/views/StorageSourcesView.vue'),
        meta: { title: '异构存储源管理' }
      },
      {
        path: 'dedup',
        name: 'dedup',
        component: () => import('@/views/DedupCenterView.vue'),
        meta: { title: '重复文件查重清洗' }
      },
      {
        path: 'recycle',
        name: 'recycle',
        component: () => import('@/views/RecycleSnapshotView.vue'),
        meta: { title: '回收站与操作快照' }
      }
    ]
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : '工作台'
  document.title = `${title} | MultiCloudDrive`
})

export default router
