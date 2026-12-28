import {describe, expect, it} from 'vitest'
import type {VfsDirectoryItem} from '@/api/vfs'
import {
  MAX_VFS_NODE_NAME_LENGTH,
  buildDirectoryTree,
  classifyVfsNode,
  collectDescendantDirectoryIds,
  extractFileExtension,
  parseParentIdFromQuery,
  validateVfsNodeName
} from '../vfs'

describe('vfs utils', () => {
  it('validates node names consistently with backend rules', () => {
    expect(validateVfsNodeName('  报告-2026.pdf  ')).toBeNull()
    expect(validateVfsNodeName('a'.repeat(MAX_VFS_NODE_NAME_LENGTH))).toBeNull()

    expect(validateVfsNodeName('')).toBeTruthy()
    expect(validateVfsNodeName('   ')).toBeTruthy()
    expect(validateVfsNodeName('bad\nname')).toBeTruthy()
    expect(validateVfsNodeName('bad\tname')).toBeTruthy()
    expect(validateVfsNodeName('  leading\0ctrl')).toBeTruthy()
    expect(validateVfsNodeName('.')).toBeTruthy()
    expect(validateVfsNodeName('..')).toBeTruthy()
    expect(validateVfsNodeName('a/b')).toBeTruthy()
    expect(validateVfsNodeName('a\\b')).toBeTruthy()
    expect(validateVfsNodeName('a'.repeat(MAX_VFS_NODE_NAME_LENGTH + 1))).toBeTruthy()
  })

  it('extracts lowercase extensions and ignores dotfiles', () => {
    expect(extractFileExtension('Report.PDF')).toBe('pdf')
    expect(extractFileExtension('backup.tar.gz')).toBe('gz')
    expect(extractFileExtension('.gitignore')).toBe('')
    expect(extractFileExtension('README')).toBe('')
    expect(extractFileExtension('trailing.')).toBe('')
  })

  it('classifies folders, MIME types and extension fallbacks', () => {
    expect(classifyVfsNode({nodeType: 'DIR', name: 'docs', mimeType: null})).toBe('folder')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'x.bin', mimeType: 'application/pdf'})).toBe('pdf')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'photo.jpg', mimeType: 'image/jpeg'})).toBe('image')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'clip.mp4', mimeType: 'video/mp4'})).toBe('video')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'song.mp3', mimeType: 'audio/mpeg'})).toBe('audio')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'data.bin', mimeType: 'application/json; charset=utf-8'})).toBe('code')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'app.ts', mimeType: 'application/octet-stream'})).toBe('code')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'sheet.xlsx', mimeType: 'application/octet-stream'})).toBe('document')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'pack.7z', mimeType: null})).toBe('archive')
    expect(classifyVfsNode({nodeType: 'FILE', name: 'blob.xyz', mimeType: 'application/octet-stream'})).toBe('other')
  })

  it('collects descendants safely and marks anti-cycle disabled nodes in directory tree', () => {
    const dirs: VfsDirectoryItem[] = [
      {id: 1, parentId: 0, name: 'docs', logicalPath: '/docs'},
      {id: 2, parentId: 1, name: '2026', logicalPath: '/docs/2026'},
      {id: 3, parentId: 2, name: 'spec', logicalPath: '/docs/2026/spec'},
      {id: 4, parentId: 0, name: 'media', logicalPath: '/media'},
      {id: 99, parentId: 888, name: 'orphan', logicalPath: '/missing/orphan'}
    ]

    const excluded = collectDescendantDirectoryIds(dirs, [1])
    expect([...excluded].sort((a, b) => a - b)).toEqual([1, 2, 3])

    const [root] = buildDirectoryTree(dirs, excluded, 0)
    expect(root.id).toBe(0)
    expect(root.disabled).toBe(true)
    expect(root.disabledReason).toBe('当前所在目录')
    expect(root.children.map((n) => n.id)).toEqual([1, 4])

    const docsNode = root.children[0]
    expect(docsNode.disabled).toBe(true)
    expect(docsNode.disabledReason).toBe('源目录或其子目录')
    expect(docsNode.children[0].disabled).toBe(true)
    expect(docsNode.children[0].children[0].disabled).toBe(true)

    const mediaNode = root.children[1]
    expect(mediaNode.disabled).toBe(false)
    expect(mediaNode.disabledReason).toBeNull()
  })

  it('parses directory query parameter safely', () => {
    expect(parseParentIdFromQuery('12')).toBe(12)
    expect(parseParentIdFromQuery(['7', '8'])).toBe(7)
    expect(parseParentIdFromQuery('0')).toBe(0)
    expect(parseParentIdFromQuery(undefined)).toBe(0)
    expect(parseParentIdFromQuery('-3')).toBe(0)
    expect(parseParentIdFromQuery('abc')).toBe(0)
    expect(parseParentIdFromQuery('12.5')).toBe(0)
  })
})
