import {describe, expect, it} from 'vitest'
import type {SnapshotItemDetail} from '@/api/snapshots'
import {
  OPERATION_TYPE_OPTIONS,
  SNAPSHOT_STATUS_OPTIONS,
  describeSnapshotItemTransition,
  formatPurgeMessage,
  formatRecycleDirectoryStats,
  formatRestoreMessage,
  formatRollbackMessage,
  formatShortBatchId,
  formatSnapshotBatchHeadline,
  formatSoftDeleteMessage,
  getNodeStatusMeta,
  getOperationTypeMeta,
  getSnapshotStatusMeta,
  parseRecycleSnapshotTab
} from '../recycleSnapshot'

describe('recycleSnapshot tab and badge metadata', () => {
  it('parses route tab query safely and defaults invalid inputs to recycle', () => {
    expect(parseRecycleSnapshotTab('snapshots')).toBe('snapshots')
    expect(parseRecycleSnapshotTab(['snapshots', 'recycle'])).toBe('snapshots')
    expect(parseRecycleSnapshotTab('recycle')).toBe('recycle')
    expect(parseRecycleSnapshotTab('unknown')).toBe('recycle')
    expect(parseRecycleSnapshotTab(undefined)).toBe('recycle')
    expect(parseRecycleSnapshotTab(null)).toBe('recycle')
  })

  it('exposes complete metadata for all operation, snapshot, and node statuses', () => {
    expect(OPERATION_TYPE_OPTIONS).toHaveLength(5)
    expect(SNAPSHOT_STATUS_OPTIONS).toHaveLength(2)

    for (const op of ['MOVE', 'RENAME', 'SOFT_DELETE', 'RESTORE', 'DEDUP_CLEAN'] as const) {
      expect(getOperationTypeMeta(op).label.length).toBeGreaterThan(0)
    }
    expect(getSnapshotStatusMeta('COMMITTED').label).toBeTruthy()
    expect(getSnapshotStatusMeta('ROLLED_BACK').label).toBeTruthy()
    expect(getNodeStatusMeta('ACTIVE').tagType).toBe('success')
    expect(getNodeStatusMeta('RECYCLED').tagType).toBe('warning')
    expect(getNodeStatusMeta('PURGED').tagType).toBe('danger')
  })
})

describe('recycleSnapshot formatters', () => {
  it('formats short batch ids and recycle directory stats', () => {
    expect(formatShortBatchId('  12345678-abcd-ef00  ')).toBe('12345678')
    expect(formatShortBatchId('short', 8)).toBe('short')
    expect(formatShortBatchId('   ')).toBe('--')

    expect(formatRecycleDirectoryStats({nodeType: 'FILE', childCount: 0, fileCount: 1})).toBe('单个文件')
    expect(formatRecycleDirectoryStats({nodeType: 'DIR', childCount: 0, fileCount: 0})).toBe('空目录')
    expect(formatRecycleDirectoryStats({nodeType: 'DIR', childCount: 5, fileCount: 3})).toBe('含 5 项后代（3 个文件）')
  })

  it('formats soft-delete, restore, purge, and rollback result messages', () => {
    expect(formatSoftDeleteMessage({batchId: 'b1', affectedCount: 2, cascadedDescendantCount: 0}))
      .toContain('2 项')
    expect(formatSoftDeleteMessage({batchId: 'b2', affectedCount: 1, cascadedDescendantCount: 4}))
      .toContain('4 项后代')

    expect(formatRestoreMessage({
      batchId: 'b3', restoredCount: 2, cascadedDescendantCount: 3, fallbackToRootCount: 1, items: []
    })).toContain('回退至根目录')

    expect(formatPurgeMessage({
      purgedNodeCount: 0, deletedPhysicalFileCount: 0, reclaimedBytes: 0, deferredPhysicalDeleteCount: 0
    })).toEqual({message: '回收站已为空，无需清理', hasDeferredWarning: false})

    const purgeWarn = formatPurgeMessage({
      purgedNodeCount: 4, deletedPhysicalFileCount: 2, reclaimedBytes: 2048, deferredPhysicalDeleteCount: 1
    })
    expect(purgeWarn.hasDeferredWarning).toBe(true)
    expect(purgeWarn.message).toContain('2 KB')
    expect(purgeWarn.message).toContain('1 个')

    expect(formatRollbackMessage({
      batchId: 'b4', opType: 'MOVE', restoredCount: 1, cascadedDescendantCount: 2,
      fallbackToRootCount: 1, rolledBackAt: '2026-12-30T00:00:00Z'
    })).toContain('回退至根目录')
  })

  it('builds headline fallback and ignores logicalPath-only drift when comparing states', () => {
    expect(formatSnapshotBatchHeadline({opType: 'RENAME', targetCount: 1, summary: ' a → b '})).toBe('a → b')
    expect(formatSnapshotBatchHeadline({opType: 'SOFT_DELETE', targetCount: 3, summary: '  '})).toContain('3 项')

    const item: SnapshotItemDetail = {
      snapshotId: 10,
      targetNodeId: 5,
      beforeState: {
        nodeType: 'FILE', parentId: 1, name: 'old.txt', logicalPath: '/p/old.txt',
        status: 'ACTIVE', originalParentId: null, deletedAt: null
      },
      afterState: {
        nodeType: 'FILE', parentId: 1, name: 'new.txt', logicalPath: '/p/new.txt',
        status: 'ACTIVE', originalParentId: null, deletedAt: null
      },
      currentState: {
        exists: true, nodeType: 'FILE', parentId: 1, name: 'new.txt',
        logicalPath: '/p-renamed/new.txt', status: 'ACTIVE', originalParentId: null, deletedAt: null
      }
    }
    expect(describeSnapshotItemTransition(item)).toEqual({
      pathChanged: true,
      statusChanged: false,
      driftedFromAfter: false
    })

    const renamedAgain: SnapshotItemDetail = {
      ...item,
      currentState: {...item.currentState, name: 'v3.txt'}
    }
    expect(describeSnapshotItemTransition(renamedAgain).driftedFromAfter).toBe(true)

    const missingNode: SnapshotItemDetail = {
      ...item,
      currentState: {
        exists: false, nodeType: null, parentId: null, name: null,
        logicalPath: null, status: null, originalParentId: null, deletedAt: null
      }
    }
    expect(describeSnapshotItemTransition(missingNode).driftedFromAfter).toBe(true)
  })
})
