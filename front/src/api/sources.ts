import {deleteJson, getJson, patchJson, postJson, putJson} from './http'

/**
 * 支持的异构存储源类型
 */
export type StorageType = 'LOCAL' | 'S3' | 'WEBDAV'

/**
 * 异构存储源健康状态
 */
export type HealthStatus = 'UNVERIFIED' | 'ONLINE' | 'DEGRADED' | 'OFFLINE' | 'DISABLED'

/**
 * 存量扫描遇到同名有效虚拟节点时的冲突处理策略
 */
export type ConflictStrategy = 'AUTO_RENAME' | 'SKIP'

/**
 * 异构存储源脱敏响应视图对象
 */
export interface StorageSourceResponse {
  id: number
  name: string
  sourceType: StorageType
  basePath: string
  totalBytes: number
  usedBytes: number
  quotaBytes: number | null
  priorityWeight: number
  healthStatus: HealthStatus
  lastLatencyMs: number | null
  lastProbedAt: string | null
  createdAt: string
  updatedAt: string
  endpoint: string | null
  region: string | null
  bucket: string | null
  maskedAccessKey: string | null
  pathStyleAccess: boolean | null
  username: string | null
  secretKeyConfigured: boolean
  passwordConfigured: boolean
}

/**
 * 新增或更新异构存储源请求参数
 */
export interface StorageSourceSaveRequest {
  name: string
  sourceType?: StorageType
  basePath?: string
  priorityWeight?: number
  quotaBytes?: number | null
  endpoint?: string
  region?: string
  bucket?: string
  accessKey?: string
  secretKey?: string
  pathStyleAccess?: boolean
  username?: string
  password?: string
}

/**
 * 存储源保存前连通性预检请求参数
 */
export interface ConnectionTestRequest {
  sourceId?: number
  sourceType?: StorageType
  basePath?: string
  quotaBytes?: number | null
  endpoint?: string
  region?: string
  bucket?: string
  accessKey?: string
  secretKey?: string
  pathStyleAccess?: boolean
  username?: string
  password?: string
}

/**
 * 存储源启停状态更新请求体
 */
export interface StatusUpdateRequest {
  enabled: boolean
}

/**
 * 存储源连通性与健康探活响应对象
 */
export interface StorageProbeResponse {
  sourceId: number | null
  reachable: boolean
  probeStatus: HealthStatus
  sourceHealthStatus: HealthStatus
  latencyMs: number
  totalBytes: number | null
  usedBytes: number | null
  message: string | null
  probedAt: string
}

/**
 * 存量物理文件扫描纳管请求参数
 */
export interface StorageScanRequest {
  prefix?: string
  targetParentId?: number
  conflictStrategy?: ConflictStrategy
}

/**
 * 存量物理文件扫描纳管结果报告
 */
export interface StorageScanResponse {
  sourceId: number
  scannedTotal: number
  importedFiles: number
  createdDirectories: number
  skippedExisting: number
  skippedConflict: number
  failedCount: number
  importedBytes: number
  durationMs: number
  warnings: string[]
}

/**
 * 探活与连通性预检请求超时（毫秒）
 * 对齐后端外部连接超时 5s + 读取超时 15s 并预留缓冲
 */
export const PROBE_REQUEST_TIMEOUT_MS = 30_000

/**
 * 存量物理文件扫描请求超时（毫秒）
 */
export const SCAN_REQUEST_TIMEOUT_MS = 120_000

/**
 * 查询全部异构存储源脱敏列表
 */
export function listSources(): Promise<StorageSourceResponse[]> {
  return getJson<StorageSourceResponse[]>('/sources')
}

/**
 * 查询指定存储源脱敏详情
 */
export function getSource(id: number): Promise<StorageSourceResponse> {
  return getJson<StorageSourceResponse>(`/sources/${id}`)
}

/**
 * 新增异构存储源
 */
export function createSource(payload: StorageSourceSaveRequest): Promise<StorageSourceResponse> {
  return postJson<StorageSourceResponse, StorageSourceSaveRequest>('/sources', payload)
}

/**
 * 更新指定存储源配置
 */
export function updateSource(
  id: number,
  payload: StorageSourceSaveRequest
): Promise<StorageSourceResponse> {
  return putJson<StorageSourceResponse, StorageSourceSaveRequest>(`/sources/${id}`, payload)
}

/**
 * 切换存储源启用/停用状态
 */
export function updateSourceStatus(id: number, enabled: boolean): Promise<StorageSourceResponse> {
  return patchJson<StorageSourceResponse, StatusUpdateRequest>(`/sources/${id}/status`, {enabled})
}

/**
 * 安全删除指定存储源
 */
export function deleteSource(id: number): Promise<void> {
  return deleteJson<void>(`/sources/${id}`)
}

/**
 * 保存前预检存储源连通性与容量
 */
export function testSourceConnection(payload: ConnectionTestRequest): Promise<StorageProbeResponse> {
  return postJson<StorageProbeResponse, ConnectionTestRequest>(
    '/sources/test-connection',
    payload,
    {timeout: PROBE_REQUEST_TIMEOUT_MS}
  )
}

/**
 * 对已保存存储源执行一次健康探活
 */
export function probeSource(id: number): Promise<StorageProbeResponse> {
  return postJson<StorageProbeResponse>(
    `/sources/${id}/test`,
    undefined,
    {timeout: PROBE_REQUEST_TIMEOUT_MS}
  )
}

/**
 * 触发指定存储源存量物理文件幂等扫描纳管
 */
export function scanSource(
  id: number,
  payload?: StorageScanRequest
): Promise<StorageScanResponse> {
  return postJson<StorageScanResponse, StorageScanRequest | undefined>(
    `/sources/${id}/scan`,
    payload,
    {timeout: SCAN_REQUEST_TIMEOUT_MS}
  )
}
