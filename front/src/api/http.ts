import axios, { AxiosError, type AxiosRequestConfig } from 'axios'

export interface ApiResponse<T> {
  code: number
  message: string
  data: T
  timestamp: string
}

export class ApiError extends Error {
  readonly code: number
  readonly timestamp?: string

  constructor(code: number, message: string, timestamp?: string) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.timestamp = timestamp
  }
}

export const http = axios.create({
  baseURL: '/api/v1',
  timeout: 15000
})

function resolveNetworkErrorMessage(
  error: AxiosError<ApiResponse<unknown>>,
  status: number
): string {
  const isTimeout =
    error.code === 'ECONNABORTED' ||
    error.code === 'ETIMEDOUT' ||
    (status === 0 && typeof error.message === 'string' && error.message.toLowerCase().includes('timeout'))
  if (isTimeout) {
    return '请求超时，请检查后端服务状态或稍后重试'
  }
  if (error.code === 'ERR_NETWORK') {
    return '网络连接失败，请确认后端服务已启动'
  }
  return error.message || '网络请求失败，请检查后端服务状态'
}

http.interceptors.response.use(
  (response) => {
    const payload = response.data as ApiResponse<unknown> | undefined
    if (payload && typeof payload === 'object' && 'code' in payload) {
      if (payload.code === 200) {
        return payload.data as never
      }
      return Promise.reject(new ApiError(payload.code, payload.message || '请求失败', payload.timestamp))
    }
    return response.data as never
  },
  (error: AxiosError<ApiResponse<unknown>>) => {
    const payload = error.response?.data
    if (payload && typeof payload === 'object' && 'code' in payload) {
      return Promise.reject(
        new ApiError(payload.code, payload.message || '服务返回异常', payload.timestamp)
      )
    }
    const status = error.response?.status ?? 0
    const message = resolveNetworkErrorMessage(error, status)
    return Promise.reject(new ApiError(status, message))
  }
)

export async function getJson<T>(url: string, config?: AxiosRequestConfig): Promise<T> {
  const data = await http.get(url, config)
  return data as unknown as T
}

export async function postJson<T, D = unknown>(
  url: string,
  body?: D,
  config?: AxiosRequestConfig
): Promise<T> {
  const data = await http.post(url, body, config)
  return data as unknown as T
}

export async function putJson<T, D = unknown>(
  url: string,
  body?: D,
  config?: AxiosRequestConfig
): Promise<T> {
  const data = await http.put(url, body, config)
  return data as unknown as T
}

export async function patchJson<T, D = unknown>(
  url: string,
  body?: D,
  config?: AxiosRequestConfig
): Promise<T> {
  const data = await http.patch(url, body, config)
  return data as unknown as T
}

export async function deleteJson<T = void>(url: string, config?: AxiosRequestConfig): Promise<T> {
  const data = await http.delete(url, config)
  return data as unknown as T
}
