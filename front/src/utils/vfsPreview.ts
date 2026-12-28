import {buildVfsPreviewUrl, type VfsNodeResponse} from '@/api/vfs'
import {classifyVfsNode, extractFileExtension} from './vfs'

/**
 * 在线预览渲染模式
 */
export type VfsPreviewKind = 'image' | 'pdf' | 'video' | 'audio' | 'text' | 'unsupported'

/**
 * 解析后的 HTTP Content-Range 响应头信息
 */
export interface ParsedContentRange {
  start: number
  end: number
  total: number | null
}

/**
 * 分段文本预览加载结果
 */
export interface TextPreviewPayload {
  content: string
  loadedBytes: number
  totalBytes: number | null
  truncated: boolean
  httpStatus: number
}

/**
 * 文本/代码在线预览单次最大拉取字节数（512 KB）
 */
export const TEXT_PREVIEW_MAX_BYTES = 512 * 1024

/**
 * 文本/代码分段预览 Range 请求头
 */
export const TEXT_PREVIEW_RANGE_HEADER = `bytes=0-${TEXT_PREVIEW_MAX_BYTES - 1}`

/**
 * 与后端 VfsStreamServiceImpl 保持一致的高危 XSS 内联降级 MIME 集合
 */
const BACKEND_DOWNGRADED_MIME_TYPES = new Set([
  'text/html',
  'application/xhtml+xml',
  'image/svg+xml',
  'text/xml',
  'application/xml'
])

/**
 * 对应后端内联 XSS 降级集合的文件扩展名
 */
const BACKEND_DOWNGRADED_EXTENSIONS = new Set(['html', 'htm', 'xhtml', 'svg', 'xml'])

const CONTENT_RANGE_PATTERN = /^bytes\s+(\d+)-(\d+)\/(\d+|\*)$/i

/**
 * 判断文件是否命中后端内联预览 XSS 安全降级（强制 text/plain + nosniff）
 */
export function isSafeSourceDowngradedType(
  node: Pick<VfsNodeResponse, 'nodeType' | 'name' | 'mimeType'>
): boolean {
  if (node.nodeType !== 'FILE') {
    return false
  }
  const mime = (node.mimeType ?? '').split(';')[0].trim().toLowerCase()
  if (mime && BACKEND_DOWNGRADED_MIME_TYPES.has(mime)) {
    return true
  }
  const ext = extractFileExtension(node.name)
  return BACKEND_DOWNGRADED_EXTENSIONS.has(ext)
}

/**
 * 解析节点对应的在线预览渲染策略
 * 注：.svg / image/svg+xml 与 HTML/XML 一律按纯文本源码预览，与后端 XSS 降级策略保持一致
 */
export function resolvePreviewKind(
  node: Pick<VfsNodeResponse, 'nodeType' | 'name' | 'mimeType'>
): VfsPreviewKind {
  if (node.nodeType !== 'FILE') {
    return 'unsupported'
  }
  if (isSafeSourceDowngradedType(node)) {
    return 'text'
  }
  const category = classifyVfsNode(node)
  switch (category) {
    case 'image':
      return 'image'
    case 'pdf':
      return 'pdf'
    case 'video':
      return 'video'
    case 'audio':
      return 'audio'
    case 'code':
      return 'text'
    default:
      return 'unsupported'
  }
}

/**
 * 判断虚拟节点是否支持弹窗在线预览
 */
export function isPreviewableNode(
  node: Pick<VfsNodeResponse, 'nodeType' | 'name' | 'mimeType'>
): boolean {
  return resolvePreviewKind(node) !== 'unsupported'
}

/**
 * 解析 HTTP Content-Range 响应头（如 bytes 0-524287/1048576）
 */
export function parseContentRangeHeader(header: string | null | undefined): ParsedContentRange | null {
  if (!header || !header.trim()) {
    return null
  }
  const match = header.trim().match(CONTENT_RANGE_PATTERN)
  if (!match) {
    return null
  }
  const start = Number(match[1])
  const end = Number(match[2])
  const total = match[3] === '*' ? null : Number(match[3])
  if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || end < start) {
    return null
  }
  if (total !== null && !Number.isSafeInteger(total)) {
    return null
  }
  return {start, end, total}
}

/**
 * 使用原生 fetch 分段拉取文本/代码原始预览内容（绕开 http.ts 的 ApiResponse JSON 解包拦截器）
 * - 对 0 字节文件不携带 Range 头，避免命中后端 RFC 9110 416；
 * - 其余文件携带 Range: bytes=0-524287。
 */
export async function fetchTextPreview(
  nodeId: number,
  fileSize: number | null | undefined,
  signal?: AbortSignal,
  fetchImpl: typeof fetch = fetch
): Promise<TextPreviewPayload> {
  const headers: Record<string, string> = {}
  const isKnownZero = fileSize === 0
  if (!isKnownZero) {
    headers.Range = TEXT_PREVIEW_RANGE_HEADER
  }

  const response = await fetchImpl(buildVfsPreviewUrl(nodeId), {
    method: 'GET',
    headers,
    signal,
    credentials: 'same-origin'
  })

  if (!response.ok) {
    const errorMessage = await extractErrorMessage(response)
    throw new Error(errorMessage)
  }

  const content = await response.text()
  const contentRange = parseContentRangeHeader(response.headers.get('content-range'))
  const contentLengthHeader = response.headers.get('content-length')
  const parsedLength =
    contentLengthHeader && /^\d+$/.test(contentLengthHeader.trim())
      ? Number(contentLengthHeader.trim())
      : null

  const loadedBytes = contentRange
    ? contentRange.end - contentRange.start + 1
    : parsedLength ?? new TextEncoder().encode(content).byteLength
  const totalBytes = contentRange?.total ?? (fileSize != null && fileSize >= 0 ? fileSize : null)
  const truncated =
    totalBytes !== null
      ? totalBytes > loadedBytes
      : response.status === 206 && loadedBytes >= TEXT_PREVIEW_MAX_BYTES

  return {
    content,
    loadedBytes,
    totalBytes,
    truncated,
    httpStatus: response.status
  }
}

async function extractErrorMessage(response: Response): Promise<string> {
  const fallback = `预览加载失败（HTTP ${response.status}）`
  try {
    const text = await response.text()
    if (!text) return fallback
    const parsed = JSON.parse(text) as { message?: unknown }
    if (parsed && typeof parsed.message === 'string' && parsed.message.trim()) {
      return parsed.message.trim()
    }
  } catch {
    // 非 JSON 响应体回退至通用状态文案
  }
  return fallback
}
