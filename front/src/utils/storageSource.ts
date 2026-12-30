import type {
  ConflictStrategy,
  ConnectionTestRequest,
  HealthStatus,
  StorageSourceResponse,
  StorageSourceSaveRequest,
  StorageType
} from '@/api/sources'

export type QuotaUnit = 'B' | 'KB' | 'MB' | 'GB' | 'TB'

export type StatusTagType = 'success' | 'warning' | 'danger' | 'info'

export interface QuotaUnitOption {
  label: string
  value: QuotaUnit
}

export interface StorageTypeOption {
  value: StorageType
  label: string
  shortLabel: string
  description: string
}

export interface HealthStatusMeta {
  label: string
  tagType: StatusTagType
  symbol: string
}

export interface ConflictStrategyOption {
  value: ConflictStrategy
  label: string
  description: string
}

export interface StorageSourceFormState {
  name: string
  sourceType: StorageType
  basePath: string
  priorityWeight: number
  quotaValue: number | null
  quotaUnit: QuotaUnit
  endpoint: string
  region: string
  bucket: string
  accessKey: string
  secretKey: string
  pathStyleAccess: boolean
  username: string
  password: string
}

export interface EditCredentialContext {
  sourceId: number
  originalUsername: string | null
  maskedAccessKey: string | null
  secretKeyConfigured: boolean
  passwordConfigured: boolean
}

export const DEFAULT_PRIORITY_WEIGHT = 50
export const MIN_PRIORITY_WEIGHT = 1
export const MAX_PRIORITY_WEIGHT = 100
export const MAX_NAME_LENGTH = 64
export const MAX_BASE_PATH_LENGTH = 512

const BYTES_PER_UNIT = 1024
const MIN_PORT = 1
const MAX_PORT = 65535
const CONTROL_CHAR_PATTERN = /[\u0000-\u001F\u007F-\u009F]/
const DRIVE_PREFIX_PATTERN = /^[A-Za-z]:/
const ENDPOINT_FORBIDDEN_CHAR_PATTERN = /[\s\\]/
const EMPTY_NORMALIZED_LOCAL_PATH_PATTERN = /^\.(\/+\.)*$/
const SCHEME_AUTHORITY_SEPARATOR = '://'

export interface RelativeStoragePathOptions {
  enforceLeadingSlashLength?: boolean
  maxLength?: number
}

export const QUOTA_UNIT_MULTIPLIERS: Record<QuotaUnit, number> = {
  B: 1,
  KB: BYTES_PER_UNIT,
  MB: BYTES_PER_UNIT ** 2,
  GB: BYTES_PER_UNIT ** 3,
  TB: BYTES_PER_UNIT ** 4
}

export const QUOTA_UNIT_OPTIONS: QuotaUnitOption[] = [
  {label: 'B', value: 'B'},
  {label: 'KB', value: 'KB'},
  {label: 'MB', value: 'MB'},
  {label: 'GB', value: 'GB'},
  {label: 'TB', value: 'TB'}
]

const QUOTA_UNITS_DESC: QuotaUnit[] = ['TB', 'GB', 'MB', 'KB', 'B']

export const STORAGE_TYPE_OPTIONS: StorageTypeOption[] = [
  {
    value: 'LOCAL',
    label: '本地磁盘目录 (LOCAL)',
    shortLabel: '本地磁盘',
    description: '直连宿主机或容器挂载目录，自动采集磁盘容量水位。'
  },
  {
    value: 'S3',
    label: 'S3 / MinIO 对象存储 (S3)',
    shortLabel: 'S3 / MinIO',
    description: '兼容标准 S3 API 对象存储，支持逻辑配额与 Path-Style 模式。'
  },
  {
    value: 'WEBDAV',
    label: 'WebDAV / OpenList 桥接 (WEBDAV)',
    shortLabel: 'WebDAV',
    description: '接入标准 WebDAV 服务或 OpenList 聚合网盘网关。'
  }
]

export const HEALTH_STATUS_META: Record<HealthStatus, HealthStatusMeta> = {
  ONLINE: {label: '在线', tagType: 'success', symbol: '●'},
  DEGRADED: {label: '降级', tagType: 'warning', symbol: '▲'},
  OFFLINE: {label: '离线', tagType: 'danger', symbol: '■'},
  UNVERIFIED: {label: '待探活', tagType: 'info', symbol: '○'},
  DISABLED: {label: '已停用', tagType: 'info', symbol: '—'}
}

const UNKNOWN_HEALTH_STATUS_META: HealthStatusMeta = {label: '未知', tagType: 'info', symbol: '?'}

/**
 * 安全获取存储源健康状态徽章元信息，缺失或未知枚举回退至「未知」
 */
export function getHealthStatusMeta(status: string | null | undefined): HealthStatusMeta {
  if (!status || !Object.prototype.hasOwnProperty.call(HEALTH_STATUS_META, status)) {
    return UNKNOWN_HEALTH_STATUS_META
  }
  return HEALTH_STATUS_META[status as HealthStatus]
}

export const CONFLICT_STRATEGY_OPTIONS: ConflictStrategyOption[] = [
  {
    value: 'AUTO_RENAME',
    label: '自动重命名',
    description: '遇到同名有效文件或目录冲突时自动追加递增序号。'
  },
  {
    value: 'SKIP',
    label: '跳过冲突项',
    description: '保持现有虚拟节点不变，跳过冲突条目并在告警摘要中记录。'
  }
]

/**
 * 格式化字节容量为可读字符串
 */
export function formatBytes(bytes: number | null | undefined): string {
  if (bytes == null || !Number.isFinite(bytes) || bytes < 0) {
    return '--'
  }
  if (bytes === 0) {
    return '0 B'
  }
  const units: QuotaUnit[] = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let unitIndex = 0
  while (value >= BYTES_PER_UNIT && unitIndex < units.length - 1) {
    value /= BYTES_PER_UNIT
    unitIndex++
  }
  const formatted = unitIndex === 0 ? String(Math.round(value)) : value.toFixed(2).replace(/\.?0+$/, '')
  return `${formatted} ${units[unitIndex]}`
}

/**
 * 计算容量使用率百分比，无有效总容量时返回 null
 */
export function calcUsagePercent(
  usedBytes: number | null | undefined,
  totalBytes: number | null | undefined
): number | null {
  if (
    totalBytes == null ||
    !Number.isFinite(totalBytes) ||
    totalBytes <= 0 ||
    usedBytes == null ||
    !Number.isFinite(usedBytes) ||
    usedBytes < 0
  ) {
    return null
  }
  const raw = (usedBytes / totalBytes) * 100
  const clamped = Math.min(100, Math.max(0, raw))
  return Math.round(clamped * 10) / 10
}

/**
 * 格式化探活响应延迟（毫秒）
 */
export function formatLatency(latencyMs: number | null | undefined): string {
  if (latencyMs == null || !Number.isFinite(latencyMs) || latencyMs < 0) {
    return '--'
  }
  return `${Math.round(latencyMs)} ms`
}

/**
 * 格式化 ISO 时间戳为本地 24 小时制日期时间
 */
export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) {
    return '--'
  }
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return '--'
  }
  return date.toLocaleString('zh-CN', {
    hour12: false,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit'
  })
}

/**
 * 将字节配额无损反推为最大整除单位的输入值，避免编辑态回显因浮点舍入意外改写配额
 */
export function bytesToQuotaInput(quotaBytes: number | null | undefined): {
  value: number | null
  unit: QuotaUnit
} {
  if (quotaBytes == null || !Number.isFinite(quotaBytes) || quotaBytes < 0) {
    return {value: null, unit: 'GB'}
  }
  if (quotaBytes === 0) {
    return {value: 0, unit: 'GB'}
  }
  for (const unit of QUOTA_UNITS_DESC) {
    const multiplier = QUOTA_UNIT_MULTIPLIERS[unit]
    if (quotaBytes % multiplier === 0) {
      return {value: quotaBytes / multiplier, unit}
    }
  }
  return {value: quotaBytes, unit: 'B'}
}

/**
 * 将配额输入值与单位换算为字节整数
 */
export function quotaInputToBytes(
  value: number | null | undefined,
  unit: QuotaUnit
): number | null {
  if (value == null || !Number.isFinite(value)) {
    return null
  }
  return Math.round(value * QUOTA_UNIT_MULTIPLIERS[unit])
}

/**
 * 获取存储源类型的简短中文标签
 */
export function getStorageTypeShortLabel(sourceType: StorageType): string {
  const matched = STORAGE_TYPE_OPTIONS.find((item) => item.value === sourceType)
  return matched ? matched.shortLabel : sourceType
}

/**
 * 拼接脱敏后的存储源定位摘要
 */
export function summarizeSourceLocation(source: StorageSourceResponse): string {
  const basePath = source.basePath || '/'
  if (source.sourceType === 'LOCAL') {
    return basePath
  }
  const endpoint = source.endpoint?.trim() || '--'
  if (source.sourceType === 'S3') {
    const bucket = source.bucket?.trim() || '--'
    const prefix = basePath === '/' ? '' : basePath
    return `${endpoint} · ${bucket}${prefix}`
  }
  return basePath === '/' ? endpoint : `${endpoint} (${basePath})`
}

/**
 * 创建新增存储源默认表单状态
 */
export function createDefaultSourceForm(sourceType: StorageType = 'LOCAL'): StorageSourceFormState {
  return {
    name: '',
    sourceType,
    basePath: sourceType === 'LOCAL' ? '' : '/',
    priorityWeight: DEFAULT_PRIORITY_WEIGHT,
    quotaValue: null,
    quotaUnit: 'GB',
    endpoint: '',
    region: '',
    bucket: '',
    accessKey: '',
    secretKey: '',
    pathStyleAccess: true,
    username: '',
    password: ''
  }
}

/**
 * 将后端脱敏响应回填为编辑表单状态
 * 严格禁止将 maskedAccessKey 填入真实 accessKey 输入框
 */
export function sourceToFormState(source: StorageSourceResponse): StorageSourceFormState {
  const quota = bytesToQuotaInput(source.quotaBytes)
  return {
    name: source.name,
    sourceType: source.sourceType,
    basePath: source.basePath || (source.sourceType === 'LOCAL' ? '' : '/'),
    priorityWeight: source.priorityWeight,
    quotaValue: quota.value,
    quotaUnit: quota.unit,
    endpoint: source.endpoint ?? '',
    region: source.region ?? '',
    bucket: source.bucket ?? '',
    accessKey: '',
    secretKey: '',
    pathStyleAccess: source.pathStyleAccess ?? true,
    username: source.username ?? '',
    password: ''
  }
}

/**
 * 校验本地磁盘基准目录路径
 */
export function validateLocalBasePath(rawBasePath: string): string | null {
  if (!rawBasePath || rawBasePath.trim().length === 0) {
    return '本地存储源基准目录不能为空'
  }
  if (CONTROL_CHAR_PATTERN.test(rawBasePath)) {
    return '本地存储源基准目录包含非法控制字符'
  }
  const trimmed = rawBasePath.trim()
  if (trimmed.length > MAX_BASE_PATH_LENGTH) {
    return `基准路径长度不能超过 ${MAX_BASE_PATH_LENGTH} 个字符`
  }
  const slashNormalized = trimmed.replace(/\\/g, '/').replace(/\/+$/, '')
  if (EMPTY_NORMALIZED_LOCAL_PATH_PATTERN.test(slashNormalized)) {
    return '本地存储源基准目录不能归一化为空路径，请填写具体目录路径'
  }
  return null
}

/**
 * 校验远端相对存储路径（S3/WebDAV basePath 或扫描前缀），与后端 StoragePathUtils 对齐
 */
export function validateRelativeStoragePath(
  rawPath: string,
  fieldLabel: string,
  options: RelativeStoragePathOptions = {}
): string | null {
  if (!rawPath || rawPath.trim().length === 0) {
    return null
  }
  const trimmed = rawPath.trim()
  const maxLength = options.maxLength ?? MAX_BASE_PATH_LENGTH
  if (!options.enforceLeadingSlashLength && trimmed.length > maxLength) {
    return `${fieldLabel}长度不能超过 ${maxLength} 个字符`
  }
  if (trimmed === '/') {
    return null
  }
  if (CONTROL_CHAR_PATTERN.test(trimmed)) {
    return `${fieldLabel}包含非法控制字符`
  }
  if (DRIVE_PREFIX_PATTERN.test(trimmed)) {
    return `${fieldLabel}不允许包含盘符前缀`
  }
  const converted = trimmed.replace(/\\/g, '/')
  if (converted.startsWith('//')) {
    return `${fieldLabel}不允许使用 UNC 或双斜杠开头路径`
  }
  let stripped = converted
  if (stripped.startsWith('/')) {
    stripped = stripped.slice(1)
  }
  if (stripped.endsWith('/')) {
    stripped = stripped.slice(0, -1)
  }
  if (stripped.length > 0) {
    for (const segment of stripped.split('/')) {
      if (segment.length === 0) {
        return `${fieldLabel}不允许包含空路径段`
      }
      if (segment === '.' || segment === '..') {
        return `${fieldLabel}不允许包含相对目录穿越段`
      }
      if (DRIVE_PREFIX_PATTERN.test(segment)) {
        return `${fieldLabel}不允许包含盘符前缀`
      }
    }
  }
  if (options.enforceLeadingSlashLength) {
    const normalizedLength = stripped.length === 0 ? 1 : stripped.length + 1
    if (normalizedLength > maxLength) {
      return `${fieldLabel}长度不能超过 ${maxLength} 个字符`
    }
  }
  return null
}

/**
 * 按存储源类型校验远端 HTTP/HTTPS 端点 URL
 */
export function validateEndpointUrl(rawEndpoint: string, sourceType: 'S3' | 'WEBDAV'): string | null {
  const label = sourceType === 'S3' ? 'S3' : 'WebDAV'
  if (!rawEndpoint || rawEndpoint.trim().length === 0) {
    return `${label} 端点地址不能为空`
  }
  const trimmed = rawEndpoint.trim()
  if (CONTROL_CHAR_PATTERN.test(trimmed) || ENDPOINT_FORBIDDEN_CHAR_PATTERN.test(trimmed)) {
    return `${label} 端点地址格式非法`
  }
  const schemeSepIndex = trimmed.indexOf(SCHEME_AUTHORITY_SEPARATOR)
  if (schemeSepIndex < 0) {
    return `${label} 端点地址必须为合法的 HTTP 或 HTTPS URL`
  }
  const scheme = trimmed.slice(0, schemeSepIndex).toLowerCase()
  if (scheme !== 'http' && scheme !== 'https') {
    return `${label} 端点地址必须为合法的 HTTP 或 HTTPS URL`
  }

  const authorityStart = schemeSepIndex + SCHEME_AUTHORITY_SEPARATOR.length
  const rest = trimmed.slice(authorityStart)
  const delimiterIndex = rest.search(/[/?#]/)
  const authority = delimiterIndex >= 0 ? rest.slice(0, delimiterIndex) : rest
  if (!authority) {
    return `${label} 端点地址必须为合法的 HTTP 或 HTTPS URL`
  }
  if (authority.includes('@')) {
    return `${label} 端点地址不允许内嵌认证信息，请通过专用凭据字段配置`
  }
  if (trimmed.includes('?') || trimmed.includes('#')) {
    return `${label} 端点地址不允许包含查询参数或锚点`
  }

  const portMatch = authority.match(/:(\d+)$/)
  if (portMatch) {
    const rawPort = Number(portMatch[1])
    if (!Number.isInteger(rawPort) || rawPort < MIN_PORT || rawPort > MAX_PORT) {
      return `${label} 端点端口必须在 ${MIN_PORT} 到 ${MAX_PORT} 之间`
    }
  }

  let parsed: URL
  try {
    parsed = new URL(trimmed)
  } catch {
    return `${label} 端点地址格式非法`
  }

  if (!parsed.hostname) {
    return `${label} 端点地址必须为合法的 HTTP 或 HTTPS URL`
  }
  if (parsed.port) {
    const portNum = Number(parsed.port)
    if (!Number.isInteger(portNum) || portNum < MIN_PORT || portNum > MAX_PORT) {
      return `${label} 端点端口必须在 ${MIN_PORT} 到 ${MAX_PORT} 之间`
    }
  }
  if (sourceType === 'S3' && parsed.pathname && parsed.pathname !== '/') {
    return 'S3 端点地址不能包含子路径，对象前缀请配置在 basePath 中'
  }
  return null
}

/**
 * 校验存储源表单
 */
export function validateSourceForm(
  form: StorageSourceFormState,
  mode: 'create' | 'edit',
  editCtx?: EditCredentialContext,
  scope: 'save' | 'probe' = 'save'
): Record<string, string> {
  const errors: Record<string, string> = {}

  if (scope === 'save') {
    const trimmedName = form.name.trim()
    if (!trimmedName) {
      errors.name = '存储源名称不能为空'
    } else if (trimmedName.length > MAX_NAME_LENGTH) {
      errors.name = `存储源名称长度不能超过 ${MAX_NAME_LENGTH} 个字符`
    }

    if (
      !Number.isInteger(form.priorityWeight) ||
      form.priorityWeight < MIN_PRIORITY_WEIGHT ||
      form.priorityWeight > MAX_PRIORITY_WEIGHT
    ) {
      errors.priorityWeight = `优先级权重必须在 ${MIN_PRIORITY_WEIGHT} 到 ${MAX_PRIORITY_WEIGHT} 之间`
    }
  }

  if (form.quotaValue !== null && form.quotaValue !== undefined) {
    if (!Number.isFinite(form.quotaValue) || form.quotaValue < 0) {
      errors.quotaValue = '逻辑配额不能小于 0'
    } else {
      const converted = quotaInputToBytes(form.quotaValue, form.quotaUnit)
      if (converted === null || converted > Number.MAX_SAFE_INTEGER) {
        errors.quotaValue = '逻辑配额超出安全整数范围，请调小数值或更换单位'
      }
    }
  }

  if (form.sourceType === 'LOCAL') {
    const localPathError = validateLocalBasePath(form.basePath)
    if (localPathError) {
      errors.basePath = localPathError
    }
    return errors
  }

  const endpointError = validateEndpointUrl(form.endpoint, form.sourceType)
  if (endpointError) {
    errors.endpoint = endpointError
  }

  const remotePathError = validateRelativeStoragePath(form.basePath, '基准路径', {
    enforceLeadingSlashLength: true
  })
  if (remotePathError) {
    errors.basePath = remotePathError
  }

  if (form.sourceType === 'S3') {
    if (!form.bucket.trim()) {
      errors.bucket = 'S3 存储桶名称不能为空'
    }
    const hasAccessKey = form.accessKey.trim().length > 0
    const hasSecretKey = form.secretKey.trim().length > 0
    if (mode === 'create') {
      if (!hasAccessKey) {
        errors.accessKey = 'S3 AccessKey 不能为空'
      }
      if (!hasSecretKey) {
        errors.secretKey = 'S3 SecretKey 不能为空'
      }
    } else if (hasAccessKey && !hasSecretKey) {
      errors.secretKey = '更换 S3 AccessKey 时请同时提供对应的 SecretKey'
    }
    return errors
  }

  const nextUsername = form.username.trim() || null
  const prevUsername = editCtx?.originalUsername?.trim() || null
  if (mode === 'edit' && nextUsername !== null && nextUsername !== prevUsername && form.password.length === 0) {
    errors.password =
      prevUsername === null
        ? '启用 WebDAV 认证用户名时请同时提供对应密码'
        : '更换 WebDAV 用户名时请同时提供对应密码'
  }

  return errors
}

function buildConnectionFields(form: StorageSourceFormState): Omit<ConnectionTestRequest, 'sourceId'> {
  const quotaBytes = quotaInputToBytes(form.quotaValue, form.quotaUnit)
  const basePath = form.basePath.trim()

  if (form.sourceType === 'LOCAL') {
    return {
      sourceType: 'LOCAL',
      basePath,
      quotaBytes
    }
  }

  if (form.sourceType === 'S3') {
    const payload: Omit<ConnectionTestRequest, 'sourceId'> = {
      sourceType: 'S3',
      basePath: basePath || undefined,
      quotaBytes,
      endpoint: form.endpoint.trim(),
      region: form.region.trim() || undefined,
      bucket: form.bucket.trim(),
      pathStyleAccess: form.pathStyleAccess
    }
    if (form.accessKey.trim().length > 0) {
      payload.accessKey = form.accessKey
    }
    if (form.secretKey.trim().length > 0) {
      payload.secretKey = form.secretKey
    }
    return payload
  }

  const payload: Omit<ConnectionTestRequest, 'sourceId'> = {
    sourceType: 'WEBDAV',
    basePath: basePath || undefined,
    quotaBytes,
    endpoint: form.endpoint.trim()
  }
  const trimmedUsername = form.username.trim()
  if (trimmedUsername.length > 0) {
    payload.username = trimmedUsername
    if (form.password.length > 0) {
      payload.password = form.password
    }
  }
  return payload
}

/**
 * 构建保存前连通性预检请求体（编辑态自动附带 sourceId 复用已存凭据）
 */
export function buildConnectionTestPayload(
  form: StorageSourceFormState,
  editSourceId?: number
): ConnectionTestRequest {
  const fields = buildConnectionFields(form)
  if (editSourceId !== undefined) {
    return {sourceId: editSourceId, ...fields}
  }
  return fields
}

/**
 * 构建新增/更新存储源保存请求体
 */
export function buildSavePayload(form: StorageSourceFormState): StorageSourceSaveRequest {
  return {
    name: form.name.trim(),
    priorityWeight: form.priorityWeight,
    ...buildConnectionFields(form)
  }
}
