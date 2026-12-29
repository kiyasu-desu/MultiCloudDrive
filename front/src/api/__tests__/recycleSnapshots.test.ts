import {beforeEach, describe, expect, it, vi} from 'vitest'

const httpMocks = vi.hoisted(() => ({
  getJson: vi.fn(),
  postJson: vi.fn()
}))

vi.mock('../http', () => httpMocks)

import {
  RECYCLE_PURGE_TIMEOUT_MS,
  emptyRecycleBin,
  listRecycleItems,
  purgeRecycleNodes,
  restoreRecycleNodes,
  softDeleteNodes
} from '../recycle'
import {
  getSnapshotBatchDetail,
  listSnapshotBatches,
  rollbackSnapshotBatch
} from '../snapshots'

describe('recycle API client', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('omits blank keyword and undefined fields on listRecycleItems', async () => {
    httpMocks.getJson.mockResolvedValue({
      totalCount: 0,
      dirCount: 0,
      fileCount: 0,
      totalBytes: 0,
      filteredCount: 0,
      items: []
    })

    await listRecycleItems({keyword: '   '})
    await listRecycleItems({
      keyword: ' docs ',
      nodeType: 'DIR',
      sortBy: 'size',
      sortOrder: 'asc'
    })

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/recycle', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/recycle', {
      params: {
        keyword: 'docs',
        nodeType: 'DIR',
        sortBy: 'size',
        sortOrder: 'asc'
      }
    })
  })

  it('calls softDeleteNodes and restoreRecycleNodes preserving targetParentId zero', async () => {
    httpMocks.postJson
      .mockResolvedValueOnce({batchId: 'b-del', affectedCount: 2, cascadedDescendantCount: 1})
      .mockResolvedValueOnce({batchId: 'b-rst-1', restoredCount: 1, cascadedDescendantCount: 0, fallbackToRootCount: 0, items: []})
      .mockResolvedValueOnce({batchId: 'b-rst-2', restoredCount: 1, cascadedDescendantCount: 0, fallbackToRootCount: 0, items: []})
      .mockResolvedValueOnce({batchId: 'b-rst-3', restoredCount: 1, cascadedDescendantCount: 0, fallbackToRootCount: 0, items: []})

    await softDeleteNodes({nodeIds: [10, 20]})
    await restoreRecycleNodes({nodeIds: [10], targetParentId: undefined})
    await restoreRecycleNodes({nodeIds: [10], targetParentId: null})
    await restoreRecycleNodes({nodeIds: [10], targetParentId: 0})

    expect(httpMocks.postJson).toHaveBeenNthCalledWith(1, '/recycle/soft-delete', {nodeIds: [10, 20]})
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(2, '/recycle/restore', {nodeIds: [10]})
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(3, '/recycle/restore', {nodeIds: [10]})
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(4, '/recycle/restore', {nodeIds: [10], targetParentId: 0})
  })

  it('overrides request timeout to 60s for purgeRecycleNodes and emptyRecycleBin', async () => {
    httpMocks.postJson.mockResolvedValue({
      purgedNodeCount: 2,
      deletedPhysicalFileCount: 1,
      reclaimedBytes: 1024,
      deferredPhysicalDeleteCount: 0
    })

    await purgeRecycleNodes({nodeIds: [5]})
    await emptyRecycleBin()

    expect(RECYCLE_PURGE_TIMEOUT_MS).toBe(60_000)
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(
      1,
      '/recycle/purge',
      {nodeIds: [5]},
      {timeout: 60_000}
    )
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(
      2,
      '/recycle/empty',
      undefined,
      {timeout: 60_000}
    )
  })
})

describe('snapshots API client', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('filters blank query fields when calling listSnapshotBatches', async () => {
    httpMocks.getJson.mockResolvedValue({page: 1, pageSize: 20, total: 0, items: []})

    await listSnapshotBatches({keyword: '  '})
    await listSnapshotBatches({
      opType: 'MOVE',
      status: 'COMMITTED',
      keyword: ' report%1 ',
      page: 2,
      pageSize: 50
    })

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/snapshots', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/snapshots', {
      params: {
        opType: 'MOVE',
        status: 'COMMITTED',
        keyword: 'report%1',
        page: 2,
        pageSize: 50
      }
    })
  })

  it('trims and URL-encodes batchId on detail and rollback requests', async () => {
    httpMocks.getJson.mockResolvedValueOnce({batchId: 'batch/1'})
    httpMocks.postJson.mockResolvedValueOnce({batchId: 'batch/1', opType: 'MOVE'})

    await getSnapshotBatchDetail('  batch/1  ')
    await rollbackSnapshotBatch('  batch/1  ')

    expect(httpMocks.getJson).toHaveBeenCalledWith('/snapshots/batch%2F1')
    expect(httpMocks.postJson).toHaveBeenCalledWith('/snapshots/batch%2F1/rollback')
  })
})
