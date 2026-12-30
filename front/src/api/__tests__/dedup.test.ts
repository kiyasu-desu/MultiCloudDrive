import {beforeEach, describe, expect, it, vi} from 'vitest'

const httpMocks = vi.hoisted(() => ({
  getJson: vi.fn(),
  postJson: vi.fn()
}))

vi.mock('../http', () => httpMocks)

import {
  DEFAULT_DEDUP_GROUP_PAGE_SIZE,
  DEFAULT_DEDUP_TASK_LIST_LIMIT,
  MAX_DEDUP_CLEAN_BATCH_SIZE,
  MAX_DEDUP_GROUP_PAGE_SIZE,
  MAX_DEDUP_TASK_LIST_LIMIT,
  cleanDedupItems,
  getDedupTask,
  listDedupGroups,
  listDedupTasks,
  triggerDedupScan
} from '../dedup'

describe('dedup API client', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('omits empty or null scopeSourceId on triggerDedupScan and passes valid source id', async () => {
    httpMocks.postJson.mockResolvedValue({id: 1, status: 'RUNNING'})

    await triggerDedupScan()
    await triggerDedupScan({scopeSourceId: undefined})
    await triggerDedupScan({scopeSourceId: null})
    await triggerDedupScan({scopeSourceId: 3})

    expect(httpMocks.postJson).toHaveBeenNthCalledWith(1, '/dedup/scan', undefined)
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(2, '/dedup/scan', undefined)
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(3, '/dedup/scan', undefined)
    expect(httpMocks.postJson).toHaveBeenNthCalledWith(4, '/dedup/scan', {scopeSourceId: 3})
  })

  it('passes optional limit query param on listDedupTasks', async () => {
    httpMocks.getJson.mockResolvedValue([])

    await listDedupTasks()
    await listDedupTasks(20)

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/dedup/tasks', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/dedup/tasks', {params: {limit: 20}})
  })

  it('encodes taskId path segment on getDedupTask', async () => {
    httpMocks.getJson.mockResolvedValue({id: 42, status: 'COMPLETED'})

    await getDedupTask(42)

    expect(httpMocks.getJson).toHaveBeenCalledWith('/dedup/tasks/42')
  })

  it('filters blank keyword and nullish fields on listDedupGroups', async () => {
    httpMocks.getJson.mockResolvedValue({
      task: null,
      summary: {
        totalGroups: 0,
        pendingGroups: 0,
        resolvedGroups: 0,
        initialReclaimableBytes: 0,
        remainingReclaimableBytes: 0
      },
      page: 1,
      pageSize: 10,
      total: 0,
      items: []
    })

    await listDedupGroups()
    await listDedupGroups({
      taskId: null,
      keyword: '   ',
      storageSourceId: undefined
    })
    await listDedupGroups({
      taskId: 9,
      keyword: ' report.pdf ',
      storageSourceId: 2,
      status: 'PENDING',
      sortBy: 'reclaimableBytes',
      sortOrder: 'desc',
      page: 2,
      pageSize: 20
    })

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/dedup/groups', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/dedup/groups', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(3, '/dedup/groups', {
      params: {
        taskId: 9,
        keyword: 'report.pdf',
        storageSourceId: 2,
        status: 'PENDING',
        sortBy: 'reclaimableBytes',
        sortOrder: 'desc',
        page: 2,
        pageSize: 20
      }
    })
  })

  it('calls cleanDedupItems with default timeout and exposes aligned batch constants', async () => {
    httpMocks.postJson.mockResolvedValue({
      taskId: 9,
      batchId: 'batch-1',
      cleanedCount: 2,
      affectedGroupCount: 1,
      estimatedReclaimableBytes: 2048
    })

    await cleanDedupItems({itemIds: [11, 12]})

    expect(httpMocks.postJson).toHaveBeenCalledTimes(1)
    expect(httpMocks.postJson).toHaveBeenCalledWith('/dedup/clean', {itemIds: [11, 12]})
    expect(httpMocks.postJson.mock.calls[0]).toHaveLength(2)

    expect(MAX_DEDUP_CLEAN_BATCH_SIZE).toBe(200)
    expect(DEFAULT_DEDUP_TASK_LIST_LIMIT).toBe(10)
    expect(MAX_DEDUP_TASK_LIST_LIMIT).toBe(50)
    expect(DEFAULT_DEDUP_GROUP_PAGE_SIZE).toBe(10)
    expect(MAX_DEDUP_GROUP_PAGE_SIZE).toBe(50)
  })
})
