import {beforeEach, describe, expect, it, vi} from 'vitest'

const httpMocks = vi.hoisted(() => ({
  getJson: vi.fn()
}))

vi.mock('../http', () => httpMocks)

import {
  DEFAULT_HEALTH_TREND_LIMIT_PER_SOURCE,
  DEFAULT_HEALTH_TREND_WINDOW,
  HEALTH_TREND_WINDOWS,
  MAX_HEALTH_TREND_LIMIT_PER_SOURCE,
  MIN_HEALTH_TREND_LIMIT_PER_SOURCE,
  getDashboardHealthTrend,
  getDashboardOverview,
  getDashboardTypeDistribution
} from '../dashboard'

describe('dashboard API client', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('requests overview from the aligned endpoint', async () => {
    const overview = {generatedAt: '2026-12-30T00:00:00Z', sources: []}
    httpMocks.getJson.mockResolvedValue(overview)

    const result = await getDashboardOverview()

    expect(httpMocks.getJson).toHaveBeenCalledWith('/dashboard/overview')
    expect(result).toBe(overview)
  })

  it('omits nullish storageSourceId on type distribution and passes valid source id', async () => {
    httpMocks.getJson.mockResolvedValue({
      storageSourceId: null,
      storageSourceName: null,
      totalFiles: 0,
      totalBytes: 0,
      categories: [],
      topExtensions: []
    })

    await getDashboardTypeDistribution()
    await getDashboardTypeDistribution(null)
    await getDashboardTypeDistribution(3)

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/dashboard/type-distribution', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/dashboard/type-distribution', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(3, '/dashboard/type-distribution', {
      params: {storageSourceId: 3}
    })
  })

  it('omits empty query fields on health trend and passes full query params', async () => {
    httpMocks.getJson.mockResolvedValue({
      window: '24h',
      from: '2026-12-29T00:00:00Z',
      to: '2026-12-30T00:00:00Z',
      limitPerSource: 60,
      degradedLatencyThresholdMs: 1500,
      series: []
    })

    await getDashboardHealthTrend()
    await getDashboardHealthTrend({storageSourceId: null})
    await getDashboardHealthTrend({
      window: '7d',
      storageSourceId: 2,
      limitPerSource: 30
    })

    expect(httpMocks.getJson).toHaveBeenNthCalledWith(1, '/dashboard/health-trend', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(2, '/dashboard/health-trend', {params: undefined})
    expect(httpMocks.getJson).toHaveBeenNthCalledWith(3, '/dashboard/health-trend', {
      params: {window: '7d', storageSourceId: 2, limitPerSource: 30}
    })
  })

  it('exposes aligned health trend constants', () => {
    expect(HEALTH_TREND_WINDOWS).toEqual(['1h', '6h', '24h', '7d', '30d'])
    expect(DEFAULT_HEALTH_TREND_WINDOW).toBe('24h')
    expect(DEFAULT_HEALTH_TREND_LIMIT_PER_SOURCE).toBe(60)
    expect(MIN_HEALTH_TREND_LIMIT_PER_SOURCE).toBe(1)
    expect(MAX_HEALTH_TREND_LIMIT_PER_SOURCE).toBe(200)
  })
})
