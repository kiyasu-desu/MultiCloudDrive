import {buildVfsDownloadUrl, type VfsDirectoryItem, type VfsNodeResponse} from '@/api/vfs'

/**
 * VFS 节点前端分类
 */
export type VfsFileCategory =
  | 'folder'
  | 'image'
  | 'pdf'
  | 'video'
  | 'audio'
  | 'code'
  | 'document'
  | 'archive'
  | 'other'

/**
 * 供目录树选择器组件消费的树节点结构
 */
export interface VfsDirectoryTreeNode {
  id: number
  parentId: number | null
  name: string
  logicalPath: string
  disabled: boolean
  disabledReason: string | null
  children: VfsDirectoryTreeNode[]
}

/**
 * 逻辑根目录 ID 常量
 */
export const ROOT_PARENT_ID = 0

/**
 * 逻辑根目录路径常量
 */
export const ROOT_PATH = '/'

/**
 * 虚拟节点名称最大字符长度（与后端 VfsPathSupport 对齐）
 */
export const MAX_VFS_NODE_NAME_LENGTH = 255

/**
 * 单次批量移动允许的最大节点数量（与后端 VfsMoveRequest 对齐）
 */
export const MAX_BATCH_MOVE_SIZE = 200

const CONTROL_CHAR_PATTERN = /[\u0000-\u001F\u007F-\u009F]/
const DEFAULT_OCTET_STREAM = 'application/octet-stream'

const FILE_CATEGORY_LABELS: Record<VfsFileCategory, string> = {
  folder: '文件夹',
  image: '图片',
  pdf: 'PDF 文档',
  video: '视频',
  audio: '音频',
  code: '文本 / 代码',
  document: '办公文档',
  archive: '压缩包',
  other: '文件'
}

const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'ico', 'svg', 'avif'])
const VIDEO_EXTENSIONS = new Set(['mp4', 'webm', 'mov', 'mkv', 'avi', 'm4v'])
const AUDIO_EXTENSIONS = new Set(['mp3', 'wav', 'ogg', 'flac', 'm4a', 'aac'])
const CODE_EXTENSIONS = new Set([
  'txt', 'log', 'md', 'csv', 'json', 'xml', 'html', 'htm', 'css', 'scss',
  'js', 'mjs', 'cjs', 'ts', 'tsx', 'jsx', 'vue', 'java', 'py', 'go', 'rs',
  'c', 'cpp', 'h', 'sql', 'yml', 'yaml', 'toml', 'ini', 'sh', 'ps1', 'properties'
])
const DOCUMENT_EXTENSIONS = new Set(['doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx', 'odt', 'ods', 'odp', 'rtf'])
const ARCHIVE_EXTENSIONS = new Set(['zip', 'gz', 'tgz', 'tar', '7z', 'rar', 'bz2', 'xz'])

/**
 * 校验虚拟节点名称（与后端 VfsPathSupport 保持一致：先检控制字符，再 trim 校验）
 */
export function validateVfsNodeName(rawName: string): string | null {
  if (CONTROL_CHAR_PATTERN.test(rawName)) {
    return '名称不能包含换行或控制字符'
  }
  const trimmed = rawName.trim()
  if (trimmed.length === 0) {
    return '名称不能为空'
  }
  if (trimmed === '.' || trimmed === '..') {
    return '名称不能为 "." 或 ".."'
  }
  if (trimmed.includes('/') || trimmed.includes('\\')) {
    return '名称不能包含斜杠或反斜杠'
  }
  if (trimmed.length > MAX_VFS_NODE_NAME_LENGTH) {
    return `名称长度不能超过 ${MAX_VFS_NODE_NAME_LENGTH} 个字符`
  }
  return null
}

/**
 * 提取小写文件扩展名（不含前导点号，忽略 .gitignore 等隐藏文件）
 */
export function extractFileExtension(fileName: string): string {
  const trimmed = fileName.trim()
  const lastDot = trimmed.lastIndexOf('.')
  if (lastDot <= 0 || lastDot === trimmed.length - 1) {
    return ''
  }
  return trimmed.slice(lastDot + 1).toLowerCase()
}

/**
 * 根据节点类型、MIME 类型与文件扩展名归类展示类别（优先依据有效 MIME）
 */
export function classifyVfsNode(
  node: Pick<VfsNodeResponse, 'nodeType' | 'name' | 'mimeType'>
): VfsFileCategory {
  if (node.nodeType === 'DIR') {
    return 'folder'
  }
  const mime = (node.mimeType ?? '').split(';')[0].trim().toLowerCase()
  if (mime && mime !== DEFAULT_OCTET_STREAM) {
    if (mime === 'application/pdf') return 'pdf'
    if (mime.startsWith('image/')) return 'image'
    if (mime.startsWith('video/')) return 'video'
    if (mime.startsWith('audio/')) return 'audio'
    if (
      mime.startsWith('text/') ||
      mime === 'application/json' ||
      mime === 'application/xml' ||
      mime === 'application/yaml' ||
      mime === 'application/sql' ||
      mime === 'application/javascript'
    ) {
      return 'code'
    }
    if (
      mime.includes('zip') ||
      mime.includes('gzip') ||
      mime.includes('tar') ||
      mime.includes('compressed') ||
      mime.includes('rar')
    ) {
      return 'archive'
    }
    if (
      mime.includes('word') ||
      mime.includes('excel') ||
      mime.includes('powerpoint') ||
      mime.includes('officedocument') ||
      mime.includes('opendocument')
    ) {
      return 'document'
    }
  }

  const ext = extractFileExtension(node.name)
  if (!ext) return 'other'
  if (ext === 'pdf') return 'pdf'
  if (IMAGE_EXTENSIONS.has(ext)) return 'image'
  if (VIDEO_EXTENSIONS.has(ext)) return 'video'
  if (AUDIO_EXTENSIONS.has(ext)) return 'audio'
  if (CODE_EXTENSIONS.has(ext)) return 'code'
  if (DOCUMENT_EXTENSIONS.has(ext)) return 'document'
  if (ARCHIVE_EXTENSIONS.has(ext)) return 'archive'
  return 'other'
}

/**
 * 获取文件分类中文标签
 */
export function getFileCategoryLabel(category: VfsFileCategory): string {
  return FILE_CATEGORY_LABELS[category]
}

/**
 * 从扁平目录清单收集指定根目录集合自身及其全部子孙目录 ID（含环防卫）
 */
export function collectDescendantDirectoryIds(
  directories: VfsDirectoryItem[],
  rootDirIds: Iterable<number>
): Set<number> {
  const childrenMap = new Map<number, number[]>()
  for (const dir of directories) {
    const siblings = childrenMap.get(dir.parentId)
    if (siblings) {
      siblings.push(dir.id)
    } else {
      childrenMap.set(dir.parentId, [dir.id])
    }
  }

  const collected = new Set<number>()
  const queue: number[] = []
  for (const id of rootDirIds) {
    if (!collected.has(id)) {
      collected.add(id)
      queue.push(id)
    }
  }

  while (queue.length > 0) {
    const currentId = queue.shift() as number
    const childIds = childrenMap.get(currentId)
    if (!childIds) {
      continue
    }
    for (const childId of childIds) {
      if (!collected.has(childId)) {
        collected.add(childId)
        queue.push(childId)
      }
    }
  }
  return collected
}

/**
 * 将扁平活跃目录列表组装为带根节点（id=0）的树形结构，并标记防成环禁选状态
 */
export function buildDirectoryTree(
  directories: VfsDirectoryItem[],
  excludedDirIds: ReadonlySet<number> = new Set(),
  currentCommonParentId: number | null = null
): VfsDirectoryTreeNode[] {
  const nodeMap = new Map<number, VfsDirectoryTreeNode>()
  for (const dir of directories) {
    const isExcluded = excludedDirIds.has(dir.id)
    const isCurrentParent = !isExcluded && currentCommonParentId !== null && dir.id === currentCommonParentId
    nodeMap.set(dir.id, {
      id: dir.id,
      parentId: dir.parentId,
      name: dir.name,
      logicalPath: dir.logicalPath,
      disabled: isExcluded || isCurrentParent,
      disabledReason: isExcluded
        ? '源目录或其子目录'
        : isCurrentParent
          ? '当前所在目录'
          : null,
      children: []
    })
  }

  const rootNode: VfsDirectoryTreeNode = {
    id: ROOT_PARENT_ID,
    parentId: null,
    name: '根目录',
    logicalPath: ROOT_PATH,
    disabled: currentCommonParentId === ROOT_PARENT_ID,
    disabledReason: currentCommonParentId === ROOT_PARENT_ID ? '当前所在目录' : null,
    children: []
  }

  for (const dir of directories) {
    const currentNode = nodeMap.get(dir.id)
    if (!currentNode) {
      continue
    }
    if (dir.parentId === ROOT_PARENT_ID) {
      rootNode.children.push(currentNode)
      continue
    }
    const parentNode = nodeMap.get(dir.parentId)
    if (parentNode && parentNode.id !== currentNode.id) {
      parentNode.children.push(currentNode)
    }
  }

  sortTreeChildren(rootNode)
  return [rootNode]
}

function sortTreeChildren(node: VfsDirectoryTreeNode, visited: Set<number> = new Set()) {
  if (visited.has(node.id)) {
    node.children = []
    return
  }
  visited.add(node.id)
  node.children.sort((a, b) => a.name.localeCompare(b.name, 'zh-CN') || a.id - b.id)
  for (const child of node.children) {
    sortTreeChildren(child, visited)
  }
  visited.delete(node.id)
}

/**
 * 安全解析 URL 查询参数中的目录 ID，非法值一律回退至根目录 0
 */
export function parseParentIdFromQuery(raw: unknown): number {
  const value = Array.isArray(raw) ? raw[0] : raw
  if (typeof value !== 'string' || !/^\d+$/.test(value.trim())) {
    return ROOT_PARENT_ID
  }
  const parsed = Number(value.trim())
  if (!Number.isSafeInteger(parsed) || parsed < ROOT_PARENT_ID) {
    return ROOT_PARENT_ID
  }
  return parsed
}

/**
 * 使用原生超链接触发浏览器流式下载，避免大文件缓存在前端内存 Blob 中
 */
export function triggerFileDownload(nodeId: number, fileName?: string): void {
  const link = document.createElement('a')
  link.href = buildVfsDownloadUrl(nodeId)
  if (fileName) {
    link.download = fileName
  }
  link.rel = 'noopener'
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
}
