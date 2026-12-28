import { fileURLToPath, URL } from 'node:url'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

const repoRoot = fileURLToPath(new URL('..', import.meta.url))

function resolvePort(raw: string | undefined, fallback: number): number {
  const trimmed = raw?.trim()
  if (!trimmed || !/^\d+$/.test(trimmed)) {
    return fallback
  }
  const parsed = Number(trimmed)
  return Number.isInteger(parsed) && parsed >= 1 && parsed <= 65535 ? parsed : fallback
}

export default defineConfig(({ mode }) => {
  // 仅在 Node 配置阶段读取仓库根 .env，不设置 envDir，避免敏感配置注入浏览器产物
  const rootEnv = loadEnv(mode, repoRoot, '')
  const frontHost = (process.env.MCD_FRONT_HOST || rootEnv.MCD_FRONT_HOST || '127.0.0.1').trim()
  const frontPort = resolvePort(process.env.MCD_FRONT_PORT ?? rootEnv.MCD_FRONT_PORT, 5173)
  const serverPort = resolvePort(process.env.SERVER_PORT ?? rootEnv.SERVER_PORT, 8088)
  const apiProxyTarget =
    process.env.VITE_API_PROXY_TARGET ||
    rootEnv.VITE_API_PROXY_TARGET ||
    `http://127.0.0.1:${serverPort}`

  return {
    plugins: [vue()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url))
      }
    },
    server: {
      host: frontHost,
      port: frontPort,
      proxy: {
        '/api': {
          target: apiProxyTarget,
          changeOrigin: true
        }
      }
    }
  }
})
