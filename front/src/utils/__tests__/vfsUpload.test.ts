import {describe, expect, it} from 'vitest'
import {ApiError} from '@/api/http'
import type {StorageSourceResponse} from '@/api/sources'
import {
  MAX_UPLOAD_FILE_SIZE_BYTES,
  computeUploadProgress,
  createUploadQueueItem,
  filterUploadableSources,
  formatSourceOptionHint,
  isUploadAbortError,
  summarizeUploadQueue,
  validateUploadCandidateFile
} from '../vfsUpload'

function mockSource(overrides: Partial<StorageSourceResponse>): StorageSourceResponse {
  return {
    id: 1,
    name: 'src',
    sourceType: 'LOCAL',
    basePath: '/data',
    totalBytes: 1024 * 1024,
    usedBytes: 256 * 1024,
    quotaBytes: null,
    priorityWeight: 50,
    healthStatus: 'ONLINE',
    lastLatencyMs: 80,
    lastProbedAt: null,
    createdAt: '2026-12-28T00:00:00Z',
    updatedAt: '2026-12-28T00:00:00Z',
    endpoint: null,
    region: null,
    bucket: null,
    maskedAccessKey: null,
    pathStyleAccess: null,
    username: null,
    secretKeyConfigured: false,
    passwordConfigured: false,
    ...overrides
  }
}

describe('vfsUpload utils', () => {
  it('filters uploadable sources differently for auto vs manual mode and sorts deterministically', () => {
    const sources: StorageSourceResponse[] = [
      mockSource({id: 1, healthStatus: 'ONLINE', priorityWeight: 40}),
      mockSource({id: 2, healthStatus: 'DEGRADED', priorityWeight: 95}),
      mockSource({id: 3, healthStatus: 'OFFLINE', priorityWeight: 100}),
      mockSource({id: 4, healthStatus: 'DISABLED', priorityWeight: 100}),
      mockSource({id: 5, healthStatus: 'UNVERIFIED', priorityWeight: 100}),
      mockSource({id: 6, healthStatus: 'ONLINE', priorityWeight: 80})
    ]

    expect(filterUploadableSources(sources, 'auto').map((s) => s.id)).toEqual([6, 1])
    expect(filterUploadableSources(sources, 'manual').map((s) => s.id)).toEqual([6, 1, 2])

    const hintWithQuota = formatSourceOptionHint(sources[0])
    expect(hintWithQuota).toContain('在线')
    expect(hintWithQuota).toContain('剩余')
    const hintNoQuota = formatSourceOptionHint(mockSource({totalBytes: 0}))
    expect(hintNoQuota).toContain('未配置配额')
  })

  it('validates candidate files while permitting valid zero-byte files', () => {
    expect(validateUploadCandidateFile({name: 'empty.txt', size: 0})).toBeNull()
    expect(validateUploadCandidateFile({name: 'exact.bin', size: MAX_UPLOAD_FILE_SIZE_BYTES})).toBeNull()
    expect(validateUploadCandidateFile({name: 'too-big.bin', size: MAX_UPLOAD_FILE_SIZE_BYTES + 1})).toBeTruthy()
    expect(validateUploadCandidateFile({name: '../bad.txt', size: 10})).toBeTruthy()
    expect(validateUploadCandidateFile({name: 'neg.bin', size: -1})).toBeTruthy()
  })

  it('creates queue items marking invalid files as error immediately', () => {
    const valid = createUploadQueueItem(new File(['ok'], 'ok.txt'), 'u1')
    expect(valid.status).toBe('pending')
    expect(valid.errorMessage).toBeNull()

    const invalid = createUploadQueueItem(new File(['x'], 'bad/name.txt'), 'u2')
    expect(invalid.status).toBe('error')
    expect(invalid.errorMessage).toBeTruthy()
  })

  it('computes upload progress and detects abort errors accurately', () => {
    expect(computeUploadProgress(0, 0, 0)).toBe(100)
    expect(computeUploadProgress(50, 200, 100)).toBe(25)
    expect(computeUploadProgress(150, undefined, 200)).toBe(75)
    expect(computeUploadProgress(500, 200, 200)).toBe(100)

    expect(isUploadAbortError({code: 'ERR_CANCELED'})).toBe(true)
    expect(isUploadAbortError({name: 'AbortError'})).toBe(true)
    expect(isUploadAbortError(new ApiError(0, 'canceled'))).toBe(true)
    expect(isUploadAbortError(new ApiError(500, 'server error'))).toBe(false)
    expect(isUploadAbortError(null)).toBe(false)
  })

  it('summarizes mixed queue states and all-zero-byte queues', () => {
    const mixed = [
      {...createUploadQueueItem(new File(['a'], 'a.txt'), '1'), fileSize: 100, status: 'success' as const},
      {...createUploadQueueItem(new File(['b'], 'b.txt'), '2'), fileSize: 100, status: 'uploading' as const, loadedBytes: 50},
      {...createUploadQueueItem(new File(['c'], 'c.txt'), '3'), fileSize: 100, status: 'error' as const},
      {...createUploadQueueItem(new File(['d'], 'd.txt'), '4'), fileSize: 100, status: 'canceled' as const}
    ]
    const summary = summarizeUploadQueue(mixed)
    expect(summary.total).toBe(4)
    expect(summary.success).toBe(1)
    expect(summary.uploading).toBe(1)
    expect(summary.error).toBe(1)
    expect(summary.canceled).toBe(1)
    expect(summary.hasActive).toBe(true)
    expect(summary.hasRetryable).toBe(true)
    expect(summary.overallProgress).toBe(38)

    const allZero = [
      {...createUploadQueueItem(new File([], 'e1.txt'), '1'), status: 'success' as const},
      {...createUploadQueueItem(new File([], 'e2.txt'), '2'), status: 'pending' as const}
    ]
    expect(summarizeUploadQueue(allZero).overallProgress).toBe(50)
    expect(summarizeUploadQueue([]).overallProgress).toBe(0)
  })
})
