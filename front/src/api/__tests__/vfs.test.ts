import {beforeEach, describe, expect, it, vi} from 'vitest'

const httpMocks = vi.hoisted(() => ({
  getJson: vi.fn(),
  postJson: vi.fn(),
  patchJson: vi.fn(),
  http: {
    post: vi.fn()
  }
}))

vi.mock('../http', () => httpMocks)

import {
  UPLOAD_REQUEST_TIMEOUT_MS,
  buildVfsDownloadUrl,
  buildVfsPreviewUrl,
  createVfsDirectory,
  getVfsNodeDetail,
  listVfsChildren,
  listVfsDirectories,
  moveVfsNodes,
  renameVfsNode,
  uploadVfsFile
} from '../vfs'

describe('vfs API client', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('omits blank keyword and undefined fields when calling listVfsChildren', async () => {
    httpMocks.getJson.mockResolvedValue({parentId: 0, currentPath: '/', breadcrumbs: [], items: []})

    await listVfsChildren({parentId: 0, keyword: '   '})
    await listVfsChildren({
      parentId: 3,
      keyword: ' report ',
      nodeType: 'FILE',
      sortBy: 'size',
      sortOrder: 'desc'
    })

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/vfs/children', {
      params: {parentId: 0}
    })
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/vfs/children', {
      params: {
        parentId: 3,
        keyword: 'report',
        nodeType: 'FILE',
        sortBy: 'size',
        sortOrder: 'desc'
      }
    })
  })

  it('calls directories, node detail, mkdir, rename and move endpoints', async () => {
    httpMocks.getJson.mockResolvedValueOnce([]).mockResolvedValueOnce({id: 12})
    httpMocks.postJson.mockResolvedValueOnce({id: 20})
    httpMocks.patchJson.mockResolvedValueOnce({batchId: 'b1'}).mockResolvedValueOnce({batchId: 'b2'})

    await listVfsDirectories()
    await getVfsNodeDetail(12)
    await createVfsDirectory({parentId: 0, name: 'docs'})
    await renameVfsNode({nodeId: 20, newName: 'archive'})
    await moveVfsNodes({nodeIds: [20, 21], targetParentId: 5})

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/vfs/directories')
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/vfs/nodes/12')
    expect(httpMocks.postJson).toHaveBeenCalledWith('/vfs/mkdir', {parentId: 0, name: 'docs'})
    expect(httpMocks.patchJson).toHaveBeenNthCalledWith(1, '/vfs/rename', {
      nodeId: 20,
      newName: 'archive'
    })
    expect(httpMocks.patchJson).toHaveBeenNthCalledWith(2, '/vfs/move', {
      nodeIds: [20, 21],
      targetParentId: 5
    })
  })

  it('sends multipart FormData with timeout, signal and progress callback on uploadVfsFile', async () => {
    const file = new File(['hello'], 'hello.txt', {type: 'text/plain'})
    const controller = new AbortController()
    const onUploadProgress = vi.fn()
    httpMocks.http.post.mockResolvedValueOnce({
      node: {id: 1},
      routeScore: 0.75,
      autoRouted: false
    })

    const result = await uploadVfsFile(file, {
      parentId: 4,
      storageSourceId: 9,
      signal: controller.signal,
      onUploadProgress
    })

    expect(result.autoRouted).toBe(false)
    const [url, body, config] = httpMocks.http.post.mock.calls[0]
    expect(url).toBe('/vfs/upload')
    expect(body).toBeInstanceOf(FormData)
    expect((body as FormData).get('file')).toBe(file)
    expect((body as FormData).get('parentId')).toBe('4')
    expect((body as FormData).get('storageSourceId')).toBe('9')
    expect(config).toEqual({
      timeout: UPLOAD_REQUEST_TIMEOUT_MS,
      signal: controller.signal,
      onUploadProgress
    })
  })

  it('builds relative download and preview URLs', () => {
    expect(buildVfsDownloadUrl(42)).toBe('/api/v1/vfs/download/42')
    expect(buildVfsPreviewUrl(42)).toBe('/api/v1/vfs/preview/42')
  })
})
