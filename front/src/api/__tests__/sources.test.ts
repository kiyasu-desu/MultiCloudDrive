import {beforeEach, describe, expect, it, vi} from 'vitest'

const httpMocks = vi.hoisted(() => ({
  getJson: vi.fn(),
  postJson: vi.fn(),
  putJson: vi.fn(),
  patchJson: vi.fn(),
  deleteJson: vi.fn()
}))

vi.mock('../http', () => httpMocks)

import {
  PROBE_REQUEST_TIMEOUT_MS,
  SCAN_REQUEST_TIMEOUT_MS,
  createSource,
  deleteSource,
  getSource,
  listSources,
  probeSource,
  scanSource,
  testSourceConnection,
  updateSource,
  updateSourceStatus
} from '../sources'

describe('sources API client', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('calls listSources and getSource with expected paths', async () => {
    httpMocks.getJson.mockResolvedValueOnce([]).mockResolvedValueOnce({id: 3})

    await listSources()
    await getSource(3)

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/sources')
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/sources/3')
  })

  it('calls createSource and updateSource with payloads', async () => {
    const createPayload = {name: 'Local', sourceType: 'LOCAL' as const, basePath: '/data'}
    const updatePayload = {name: 'Local-Renamed', basePath: '/data', priorityWeight: 70}
    httpMocks.postJson.mockResolvedValueOnce({id: 1})
    httpMocks.putJson.mockResolvedValueOnce({id: 1})

    await createSource(createPayload)
    await updateSource(1, updatePayload)

    expect(httpMocks.postJson).toHaveBeenCalledWith('/sources', createPayload)
    expect(httpMocks.putJson).toHaveBeenCalledWith('/sources/1', updatePayload)
  })

  it('calls updateSourceStatus and deleteSource', async () => {
    httpMocks.patchJson.mockResolvedValueOnce({id: 2, healthStatus: 'DISABLED'})
    httpMocks.deleteJson.mockResolvedValueOnce(undefined)

    await updateSourceStatus(2, false)
    await deleteSource(2)

    expect(httpMocks.patchJson).toHaveBeenCalledWith('/sources/2/status', {enabled: false})
    expect(httpMocks.deleteJson).toHaveBeenCalledWith('/sources/2')
  })

  it('applies probe timeout for testSourceConnection and probeSource', async () => {
    const probePayload = {sourceId: 5, sourceType: 'LOCAL' as const, basePath: '/data'}
    httpMocks.postJson.mockResolvedValue({reachable: true})

    await testSourceConnection(probePayload)
    await probeSource(5)

    expect(httpMocks.postJson).toHaveBeenNthCalledWith(
      1,
      '/sources/test-connection',
      probePayload,
      {timeout: PROBE_REQUEST_TIMEOUT_MS}
    )
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(
      2,
      '/sources/5/test',
      undefined,
      {timeout: PROBE_REQUEST_TIMEOUT_MS}
    )
  })

  it('applies scan timeout for scanSource with optional payload', async () => {
    const scanPayload = {prefix: 'docs/', targetParentId: 0, conflictStrategy: 'SKIP' as const}
    httpMocks.postJson.mockResolvedValue({sourceId: 8})

    await scanSource(8, scanPayload)
    await scanSource(8)

    expect(httpMocks.postJson).toHaveBeenNthCalledWith(
      1,
      '/sources/8/scan',
      scanPayload,
      {timeout: SCAN_REQUEST_TIMEOUT_MS}
    )
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(
      2,
      '/sources/8/scan',
      undefined,
      {timeout: SCAN_REQUEST_TIMEOUT_MS}
    )
  })
})
