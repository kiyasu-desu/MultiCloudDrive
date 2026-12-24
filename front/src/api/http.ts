import axios, { AxiosError } from 'axios'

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
    const message = error.message || '网络请求失败，请检查后端服务状态'
    return Promise.reject(new ApiError(status, message))
  }
)

export async function getJson<T>(url: string): Promise<T> {
  const data = await http.get(url)
  return data as unknown as T
}
