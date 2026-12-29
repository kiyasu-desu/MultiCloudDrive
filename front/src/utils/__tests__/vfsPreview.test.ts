import {describe, expect, it, vi} from 'vitest'
import {
  TEXT_PREVIEW_RANGE_HEADER,
  fetchTextPreview,
  isPreviewableNode,
  isSafeSourceDowngradedType,
  parseContentRangeHeader,
  resolvePreviewKind
} from '../vfsPreview'

describe('vfsPreview utils', () => {
  it('resolves all preview kinds and routes XSS-downgraded types including SVG to text', () => {
    expect(resolvePreviewKind({nodeType: 'DIR', name: 'docs', mimeType: null})).toBe('unsupported')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'photo.png', mimeType: 'image/png'})).toBe('image')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'spec.pdf', mimeType: 'application/pdf'})).toBe('pdf')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'demo.mp4', mimeType: 'video/mp4'})).toBe('video')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'song.mp3', mimeType: 'audio/mpeg'})).toBe('audio')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'main.java', mimeType: 'text/x-java-source'})).toBe('text')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'archive.zip', mimeType: 'application/zip'})).toBe('unsupported')

    // 高危 XSS 内容必须走纯文本源码预览，与后端 text/plain + nosniff 对齐
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'vector.svg', mimeType: 'image/svg+xml'})).toBe('text')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'index.html', mimeType: 'text/html'})).toBe('text')
    expect(resolvePreviewKind({nodeType: 'FILE', name: 'config.xml', mimeType: 'application/octet-stream'})).toBe('text')
    expect(isSafeSourceDowngradedType({nodeType: 'FILE', name: 'vector.svg', mimeType: 'image/svg+xml'})).toBe(true)
    expect(isSafeSourceDowngradedType({nodeType: 'FILE', name: 'photo.png', mimeType: 'image/png'})).toBe(false)
    expect(isPreviewableNode({nodeType: 'FILE', name: 'archive.zip', mimeType: 'application/zip'})).toBe(false)
  })

  it('parses valid and invalid Content-Range headers', () => {
    expect(parseContentRangeHeader('bytes 0-524287/1048576')).toEqual({
      start: 0,
      end: 524287,
      total: 1048576
    })
    expect(parseContentRangeHeader('BYTES 10-19/*')).toEqual({
      start: 10,
      end: 19,
      total: null
    })
    expect(parseContentRangeHeader('invalid')).toBeNull()
    expect(parseContentRangeHeader('bytes 20-10/100')).toBeNull()
    expect(parseContentRangeHeader(null)).toBeNull()
  })

  it('fetches raw JSON containing code field without ApiResponse misinterpretation', async () => {
    const rawJson = JSON.stringify({code: 500, message: 'just user data'})
    const mockFetch = vi.fn().mockResolvedValue(
      new Response(rawJson, {
        status: 206,
        headers: {
          'content-type': 'application/json',
          'content-range': `bytes 0-${rawJson.length - 1}/1048576`
        }
      })
    )

    const result = await fetchTextPreview(7, 1048576, undefined, mockFetch as unknown as typeof fetch)

    expect(mockFetch).toHaveBeenCalledWith(
      '/api/v1/vfs/preview/7',
      expect.objectContaining({
        method: 'GET',
        headers: {Range: TEXT_PREVIEW_RANGE_HEADER}
      })
    )
    expect(result.content).toBe(rawJson)
    expect(result.totalBytes).toBe(1048576)
    expect(result.truncated).toBe(true)
    expect(result.httpStatus).toBe(206)
  })

  it('omits Range header for zero-byte files and surfaces backend error messages', async () => {
    const okZeroFetch = vi.fn().mockResolvedValue(
      new Response('', {status: 200, headers: {'content-length': '0'}})
    )
    const zeroResult = await fetchTextPreview(8, 0, undefined, okZeroFetch as unknown as typeof fetch)
    expect(okZeroFetch).toHaveBeenCalledWith(
      '/api/v1/vfs/preview/8',
      expect.objectContaining({headers: {}})
    )
    expect(zeroResult.content).toBe('')
    expect(zeroResult.truncated).toBe(false)

    const errorFetch = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({code: 404, message: '目标文件不存在'}), {
        status: 404,
        headers: {'content-type': 'application/json'}
      })
    )
    await expect(
      fetchTextPreview(9, 100, undefined, errorFetch as unknown as typeof fetch)
    ).rejects.toThrow('目标文件不存在')
  })
})
