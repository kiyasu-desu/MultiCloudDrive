import {describe, expect, it} from 'vitest'
import type {DedupGroupItemResponse, DedupGroupResponse, DedupTaskResponse} from '@/api/dedup'
import {
  DEDUP_GROUP_SORT_OPTIONS,
  DEDUP_GROUP_STATUS_FILTER_OPTIONS,
  DEDUP_POLL_INTERVAL_MS,
  computeDedupFunnelMetrics,
  formatDedupCleanMessage,
  formatDedupDuration,
  formatDedupTaskScopeLabel,
  formatShortFingerprint,
  getDedupGroupStatusMeta,
  getDedupItemActionStatusMeta,
  getDedupItemPreviewGuard,
  getDedupItemSelectionGuard,
  getDedupMatchTypeMeta,
  getDedupTaskStatusMeta,
  pruneDedupSelection,
  selectRecommendedCleanItemIds,
  summarizeDedupSelection,
  toPreviewVfsNode
} from '../dedup'

function makeItem(overrides: Partial<DedupGroupItemResponse> = {}): DedupGroupItemResponse {
  return {
    itemId: 101,
    groupId: 1,
    virtualNodeId: 1001,
    parentId: 0,
    fileName: 'report.pdf',
    logicalPath: '/report.pdf',
    fileSize: 1024,
    mimeType: 'application/pdf',
    nodeStatus: 'ACTIVE',
    storageSourceId: 1,
    storageSourceName: '本地主盘',
    storageSourceType: 'LOCAL',
    storageHealthStatus: 'ONLINE',
    recommended: false,
    actionStatus: 'PENDING',
    createdAt: '2026-12-30T00:00:00Z',
    updatedAt: '2026-12-30T00:00:00Z',
    ...overrides
  }
}

function makeGroup(overrides: Partial<DedupGroupResponse> = {}): DedupGroupResponse {
  const items = overrides.items ?? [
    makeItem({itemId: 1, groupId: 1, virtualNodeId: 11, recommended: true}),
    makeItem({itemId: 2, groupId: 1, virtualNodeId: 12, logicalPath: '/bak/report.pdf'})
  ]
  return {
    id: 1,
    taskId: 9,
    matchType: 'EXACT_SHA256',
    fingerprint: '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef',
    fileSize: 1024,
    fileCount: items.length,
    activeFileCount: items.filter((item) => item.nodeStatus === 'ACTIVE').length,
    reclaimableBytes: 1024,
    remainingReclaimableBytes: 1024,
    groupStatus: 'PENDING',
    ...overrides,
    items
  }
}

function makeTask(overrides: Partial<DedupTaskResponse> = {}): DedupTaskResponse {
  return {
    id: 9,
    scopeSourceId: null,
    scopeSourceName: null,
    status: 'COMPLETED',
    scannedFiles: 100,
    l1Candidates: 40,
    l2Candidates: 15,
    duplicateGroups: 4,
    reclaimableBytes: 4096,
    errorMessage: null,
    startedAt: '2026-12-30T00:00:00Z',
    finishedAt: '2026-12-30T00:00:01.500Z',
    durationMs: 1500,
    ...overrides
  }
}

describe('dedup metadata constants and safe lookups', () => {
  it('exposes poll interval, filter options, and sort options', () => {
    expect(DEDUP_POLL_INTERVAL_MS).toBe(1500)
    expect(DEDUP_GROUP_STATUS_FILTER_OPTIONS.map((opt) => opt.value)).toEqual([
      'ALL',
      'PENDING',
      'RESOLVED'
    ])
    expect(DEDUP_GROUP_SORT_OPTIONS).toHaveLength(6)
  })

  it('returns localized badge metadata and falls back to 未知 for unknown or nullish values', () => {
    expect(getDedupTaskStatusMeta('RUNNING').tagType).toBe('primary')
    expect(getDedupTaskStatusMeta('COMPLETED').tagType).toBe('success')
    expect(getDedupTaskStatusMeta('FAILED').tagType).toBe('danger')
    expect(getDedupTaskStatusMeta('UNKNOWN_STATUS')).toEqual({label: '未知', tagType: 'info'})
    expect(getDedupTaskStatusMeta(null)).toEqual({label: '未知', tagType: 'info'})
    expect(getDedupTaskStatusMeta('toString')).toEqual({label: '未知', tagType: 'info'})

    expect(getDedupMatchTypeMeta('EXACT_SHA256').tagType).toBe('primary')
    expect(getDedupMatchTypeMeta('SIMHASH').tagType).toBe('info')
    expect(getDedupMatchTypeMeta('PHASH').tagType).toBe('info')
    expect(getDedupMatchTypeMeta(undefined)).toEqual({label: '未知', tagType: 'info'})

    expect(getDedupGroupStatusMeta('PENDING').tagType).toBe('warning')
    expect(getDedupGroupStatusMeta('RESOLVED').tagType).toBe('success')
    expect(getDedupGroupStatusMeta('OTHER')).toEqual({label: '未知', tagType: 'info'})

    expect(getDedupItemActionStatusMeta('PENDING').tagType).toBe('warning')
    expect(getDedupItemActionStatusMeta('KEPT').tagType).toBe('success')
    expect(getDedupItemActionStatusMeta('CLEANED').tagType).toBe('info')
    expect(getDedupItemActionStatusMeta(null)).toEqual({label: '未知', tagType: 'info'})
  })
})

describe('computeDedupFunnelMetrics', () => {
  it('returns zeros without NaN or Infinity when task is null or scannedFiles is zero', () => {
    expect(computeDedupFunnelMetrics(null)).toEqual({
      scannedFiles: 0,
      l1Candidates: 0,
      l2Candidates: 0,
      duplicateGroups: 0,
      reclaimableBytes: 0,
      l1FilteredCount: 0,
      l1FilterRate: 0,
      l1RetentionPercent: 0,
      l2FilteredCount: 0,
      l2FilterRate: 0,
      l2RetentionPercent: 0,
      overallPreL3FilterRate: 0
    })

    expect(computeDedupFunnelMetrics(undefined).overallPreL3FilterRate).toBe(0)
    expect(computeDedupFunnelMetrics(makeTask({scannedFiles: 0, l1Candidates: 0, l2Candidates: 0}))).toEqual({
      scannedFiles: 0,
      l1Candidates: 0,
      l2Candidates: 0,
      duplicateGroups: 4,
      reclaimableBytes: 4096,
      l1FilteredCount: 0,
      l1FilterRate: 0,
      l1RetentionPercent: 0,
      l2FilteredCount: 0,
      l2FilterRate: 0,
      l2RetentionPercent: 0,
      overallPreL3FilterRate: 0
    })
  })

  it('computes funnel filtered counts and rates accurately', () => {
    const metrics = computeDedupFunnelMetrics(makeTask())
    expect(metrics).toEqual({
      scannedFiles: 100,
      l1Candidates: 40,
      l2Candidates: 15,
      duplicateGroups: 4,
      reclaimableBytes: 4096,
      l1FilteredCount: 60,
      l1FilterRate: 60,
      l1RetentionPercent: 40,
      l2FilteredCount: 25,
      l2FilterRate: 62.5,
      l2RetentionPercent: 15,
      overallPreL3FilterRate: 85
    })
  })

  it('clamps out-of-range or negative metrics safely', () => {
    const metrics = computeDedupFunnelMetrics(
      makeTask({
        scannedFiles: 10,
        l1Candidates: 20,
        l2Candidates: -5,
        duplicateGroups: -1,
        reclaimableBytes: -100
      })
    )
    expect(metrics.l1FilteredCount).toBe(0)
    expect(metrics.l1FilterRate).toBe(0)
    expect(metrics.l1RetentionPercent).toBe(100)
    expect(metrics.l2Candidates).toBe(0)
    expect(metrics.l2FilteredCount).toBe(20)
    expect(metrics.l2FilterRate).toBe(100)
    expect(metrics.l2RetentionPercent).toBe(0)
    expect(metrics.overallPreL3FilterRate).toBe(100)
    expect(metrics.duplicateGroups).toBe(0)
    expect(metrics.reclaimableBytes).toBe(0)
  })
})

describe('dedup formatters', () => {
  it('formats execution durations across ms, seconds, and minutes', () => {
    expect(formatDedupDuration(null)).toBe('--')
    expect(formatDedupDuration(undefined)).toBe('--')
    expect(formatDedupDuration(-10)).toBe('--')
    expect(formatDedupDuration(0)).toBe('0 ms')
    expect(formatDedupDuration(420)).toBe('420 ms')
    expect(formatDedupDuration(1500)).toBe('1.5 s')
    expect(formatDedupDuration(65000)).toBe('1 分 5 秒')
    expect(formatDedupDuration(120000)).toBe('2 分 0 秒')
  })

  it('formats task scope labels', () => {
    expect(formatDedupTaskScopeLabel(null)).toBe('全库跨源')
    expect(formatDedupTaskScopeLabel({scopeSourceId: null, scopeSourceName: null})).toBe('全库跨源')
    expect(formatDedupTaskScopeLabel({scopeSourceId: 5, scopeSourceName: ' MinIO 主桶 '})).toBe('MinIO 主桶')
    expect(formatDedupTaskScopeLabel({scopeSourceId: 5, scopeSourceName: '  '})).toBe('存储源 #5')
    expect(formatDedupTaskScopeLabel({scopeSourceId: 5, scopeSourceName: null})).toBe('存储源 #5')
  })

  it('formats short fingerprints and clean confirmation messages', () => {
    expect(formatShortFingerprint(null)).toBe('--')
    expect(formatShortFingerprint('   ')).toBe('--')
    expect(formatShortFingerprint('abcdef123456')).toBe('abcdef123456')
    expect(
      formatShortFingerprint('0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef')
    ).toBe('0123456789ab...abcdef')

    const msg = formatDedupCleanMessage({
      taskId: 9,
      batchId: 'b-1',
      cleanedCount: 3,
      affectedGroupCount: 2,
      estimatedReclaimableBytes: 2048
    })
    expect(msg).toContain('3')
    expect(msg).toContain('2')
    expect(msg).toContain('2 KB')

    const zeroMsg = formatDedupCleanMessage({
      taskId: 9,
      batchId: 'b-2',
      cleanedCount: 1,
      affectedGroupCount: 1,
      estimatedReclaimableBytes: 0
    })
    expect(zeroMsg).toContain('0 B')
  })
})

describe('dedup selection guards and smart recommendation', () => {
  it('blocks non-active items and single remaining active item', () => {
    const recycled = makeItem({itemId: 1, nodeStatus: 'RECYCLED'})
    const purged = makeItem({itemId: 2, nodeStatus: 'PURGED'})
    const soleActive = makeItem({itemId: 3, nodeStatus: 'ACTIVE'})
    const group = makeGroup({items: [recycled, purged, soleActive], activeFileCount: 1})

    expect(getDedupItemSelectionGuard(group, recycled, [])).toEqual({
      selectable: false,
      disabled: true,
      reason: '该副本已在回收站中，无需重复清理'
    })
    expect(getDedupItemSelectionGuard(group, purged, [])).toEqual({
      selectable: false,
      disabled: true,
      reason: '该副本已被彻底销毁，无法清理'
    })
    expect(getDedupItemSelectionGuard(group, soleActive, [])).toEqual({
      selectable: false,
      disabled: true,
      reason: '该冗余簇仅剩 1 份活跃副本，禁止整组全删'
    })
  })

  it('prevents selecting the last remaining active copy in 2-copy and 3-copy groups', () => {
    const g2a = makeItem({itemId: 1, virtualNodeId: 11, recommended: true})
    const g2b = makeItem({itemId: 2, virtualNodeId: 12})
    const g2 = makeGroup({items: [g2a, g2b]})

    expect(getDedupItemSelectionGuard(g2, g2a, []).disabled).toBe(false)
    expect(getDedupItemSelectionGuard(g2, g2b, []).disabled).toBe(false)
    expect(getDedupItemSelectionGuard(g2, g2b, [2])).toEqual({
      selectable: true,
      disabled: false,
      reason: null
    })
    const lockedG2a = getDedupItemSelectionGuard(g2, g2a, [2])
    expect(lockedG2a.selectable).toBe(true)
    expect(lockedG2a.disabled).toBe(true)
    expect(lockedG2a.reason).toContain('至少保留 1 份')

    const g3a = makeItem({itemId: 11, virtualNodeId: 21, recommended: true})
    const g3b = makeItem({itemId: 12, virtualNodeId: 22})
    const g3c = makeItem({itemId: 13, virtualNodeId: 23})
    const g3 = makeGroup({id: 2, items: [g3a, g3b, g3c]})

    expect(getDedupItemSelectionGuard(g3, g3c, [12]).disabled).toBe(false)
    expect(getDedupItemSelectionGuard(g3, g3a, [12, 13]).disabled).toBe(true)
    expect(getDedupItemSelectionGuard(g3, g3b, [12, 13]).disabled).toBe(false)
    expect(getDedupItemSelectionGuard(g3, g3c, [12, 13]).disabled).toBe(false)
  })

  it('selects non-recommended active copies and keeps a fallback active copy when recommended is gone', () => {
    const g1 = makeGroup({
      id: 1,
      items: [
        makeItem({itemId: 1, groupId: 1, virtualNodeId: 11, recommended: true}),
        makeItem({itemId: 2, groupId: 1, virtualNodeId: 12, recommended: false}),
        makeItem({itemId: 3, groupId: 1, virtualNodeId: 13, nodeStatus: 'RECYCLED'})
      ]
    })
    const g2 = makeGroup({
      id: 2,
      items: [
        makeItem({itemId: 4, groupId: 2, virtualNodeId: 14, recommended: true, nodeStatus: 'PURGED'}),
        makeItem({itemId: 5, groupId: 2, virtualNodeId: 15, recommended: false}),
        makeItem({itemId: 6, groupId: 2, virtualNodeId: 16, recommended: false})
      ]
    })
    const resolved = makeGroup({
      id: 3,
      groupStatus: 'RESOLVED',
      items: [
        makeItem({itemId: 7, groupId: 3, virtualNodeId: 17, recommended: true}),
        makeItem({itemId: 8, groupId: 3, virtualNodeId: 18, nodeStatus: 'RECYCLED'})
      ]
    })

    const result = selectRecommendedCleanItemIds([g1, g2, resolved])
    expect(result).toEqual({
      itemIds: [2, 6],
      truncatedByLimit: false,
      skippedByLimitCount: 0
    })
  })

  it('truncates smart selection when exceeding maxBatchSize', () => {
    const g = makeGroup({
      id: 1,
      items: [
        makeItem({itemId: 1, virtualNodeId: 11, recommended: true}),
        makeItem({itemId: 2, virtualNodeId: 12}),
        makeItem({itemId: 3, virtualNodeId: 13}),
        makeItem({itemId: 4, virtualNodeId: 14})
      ]
    })

    const result = selectRecommendedCleanItemIds([g], 2)
    expect(result).toEqual({
      itemIds: [2, 3],
      truncatedByLimit: true,
      skippedByLimitCount: 1
    })
  })

  it('prunes stale, duplicate, and all-active selections while preserving at least one copy', () => {
    const g1 = makeGroup({
      id: 1,
      items: [
        makeItem({itemId: 1, groupId: 1, virtualNodeId: 11, recommended: true}),
        makeItem({itemId: 2, groupId: 1, virtualNodeId: 12, recommended: false})
      ]
    })
    const g2 = makeGroup({
      id: 2,
      items: [
        makeItem({itemId: 3, groupId: 2, virtualNodeId: 13, recommended: false}),
        makeItem({itemId: 4, groupId: 2, virtualNodeId: 14, recommended: false}),
        makeItem({itemId: 5, groupId: 2, virtualNodeId: 15, nodeStatus: 'RECYCLED'})
      ]
    })

    expect(pruneDedupSelection([999, 5, 1, 2, 2, 3, 4], [g1, g2])).toEqual([2, 4])
  })

  it('summarizes selections with shared-object byte clamping, violation detection, and batch limit checks', () => {
    const gShared = makeGroup({
      id: 1,
      fileSize: 2048,
      remainingReclaimableBytes: 0,
      items: [
        makeItem({itemId: 1, groupId: 1, virtualNodeId: 11, recommended: true}),
        makeItem({itemId: 2, groupId: 1, virtualNodeId: 12})
      ]
    })
    const gNormal = makeGroup({
      id: 2,
      fileSize: 1024,
      remainingReclaimableBytes: 1024,
      items: [
        makeItem({itemId: 3, groupId: 2, virtualNodeId: 13, recommended: true}),
        makeItem({itemId: 4, groupId: 2, virtualNodeId: 14}),
        makeItem({itemId: 5, groupId: 2, virtualNodeId: 15})
      ]
    })

    expect(summarizeDedupSelection([], [gShared, gNormal])).toEqual({
      selectedCount: 0,
      affectedGroupCount: 0,
      estimatedReclaimableBytes: 0,
      violatedGroupIds: [],
      exceedsBatchLimit: false,
      canSubmit: false,
      blockingReason: '请先勾选待清理的冗余副本'
    })

    // 共享 file_object 时 remainingReclaimableBytes = 0，估算不虚增；3 副本组选 2 份被钳制到 1024
    expect(summarizeDedupSelection([2, 4, 5], [gShared, gNormal])).toEqual({
      selectedCount: 3,
      affectedGroupCount: 2,
      estimatedReclaimableBytes: 1024,
      violatedGroupIds: [],
      exceedsBatchLimit: false,
      canSubmit: true,
      blockingReason: null
    })

    const violated = summarizeDedupSelection([1, 2], [gShared, gNormal])
    expect(violated.violatedGroupIds).toEqual([1])
    expect(violated.canSubmit).toBe(false)
    expect(violated.blockingReason).toContain('至少保留 1 份')

    const exceeded = summarizeDedupSelection([2, 4, 5], [gShared, gNormal], 2)
    expect(exceeded.exceedsBatchLimit).toBe(true)
    expect(exceeded.canSubmit).toBe(false)
    expect(exceeded.blockingReason).toContain('2')
  })
})

describe('dedup preview guard and VFS node mapping', () => {
  it('checks preview eligibility against node and storage health status', () => {
    expect(getDedupItemPreviewGuard(makeItem({storageHealthStatus: 'ONLINE'}))).toEqual({
      previewable: true,
      reason: null
    })
    expect(getDedupItemPreviewGuard(makeItem({storageHealthStatus: 'DEGRADED'}))).toEqual({
      previewable: true,
      reason: null
    })
    expect(getDedupItemPreviewGuard(makeItem({storageHealthStatus: 'UNVERIFIED'}))).toEqual({
      previewable: true,
      reason: null
    })

    expect(getDedupItemPreviewGuard(makeItem({nodeStatus: 'RECYCLED'})).previewable).toBe(false)
    expect(getDedupItemPreviewGuard(makeItem({nodeStatus: 'PURGED'})).previewable).toBe(false)
    expect(getDedupItemPreviewGuard(makeItem({storageHealthStatus: 'DISABLED'})).previewable).toBe(false)
    expect(getDedupItemPreviewGuard(makeItem({storageHealthStatus: 'OFFLINE'})).previewable).toBe(false)
  })

  it('maps DedupGroupItemResponse to VfsNodeResponse with fallback file size', () => {
    const item = makeItem({
      virtualNodeId: 88,
      parentId: 7,
      fileName: 'photo.png',
      logicalPath: '/album/photo.png',
      fileSize: null,
      mimeType: 'image/png',
      storageSourceId: 3,
      storageSourceName: 'S3 备份桶',
      storageSourceType: 'S3',
      storageHealthStatus: 'DEGRADED'
    })

    expect(toPreviewVfsNode(item, 4096)).toEqual({
      id: 88,
      parentId: 7,
      nodeType: 'FILE',
      name: 'photo.png',
      logicalPath: '/album/photo.png',
      fileSize: 4096,
      mimeType: 'image/png',
      storageSourceId: 3,
      storageSourceName: 'S3 备份桶',
      storageSourceType: 'S3',
      storageHealthStatus: 'DEGRADED',
      createdAt: item.createdAt,
      updatedAt: item.updatedAt
    })

    expect(toPreviewVfsNode(item).fileSize).toBeNull()
    expect(toPreviewVfsNode({...item, fileSize: 2048}, 4096).fileSize).toBe(2048)
  })
})
