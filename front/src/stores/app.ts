import { defineStore } from 'pinia'
import { ref } from 'vue'
import { fetchHealth, type HealthStatus } from '@/api/health'

export type BackendProbeState = 'idle' | 'loading' | 'up' | 'down'

export const useAppStore = defineStore('app', () => {
  const sidebarCollapsed = ref(false)
  const probeState = ref<BackendProbeState>('idle')
  const health = ref<HealthStatus | null>(null)
  const lastProbeError = ref<string>('')
  const lastCheckedAt = ref<string>('')

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
  }

  async function refreshHealth() {
    probeState.value = 'loading'
    lastProbeError.value = ''
    try {
      const result = await fetchHealth()
      health.value = result
      probeState.value = result.status === 'UP' && result.database === 'UP' ? 'up' : 'down'
    } catch (err) {
      health.value = null
      probeState.value = 'down'
      lastProbeError.value = err instanceof Error ? err.message : '无法连接后端服务'
    } finally {
      lastCheckedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
    }
  }

  return {
    sidebarCollapsed,
    probeState,
    health,
    lastProbeError,
    lastCheckedAt,
    toggleSidebar,
    refreshHealth
  }
})
