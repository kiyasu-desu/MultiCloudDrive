import {AxiosError, type AxiosAdapter, type InternalAxiosRequestConfig} from 'axios'
import {afterEach, describe, expect, it} from 'vitest'
import {ApiError, deleteJson, getJson, http, patchJson, postJson, putJson} from '../http'

const originalAdapter = http.defaults.adapter

function useMockAdapter(handler: (config: InternalAxiosRequestConfig) => Promise<unknown>) {
  http.defaults.adapter = handler as AxiosAdapter
}

function buildOkResponse(config: InternalAxiosRequestConfig, data: unknown, status = 200) {
  return {
    data,
    status,
    statusText: 'OK',
    headers: {},
    config
  }
}

describe('http client interceptors and json helpers', () => {
  afterEach(() => {
    http.defaults.adapter = originalAdapter
  })

  it('unwraps data when ApiResponse code is 200', async () => {
    useMockAdapter(async (config) =>
      buildOkResponse(config, {
        code: 200,
        message: 'ok',
        data: {id: 10, name: 'Local'},
        timestamp: '2026-12-28T06:00:00Z'
      })
    )

    const result = await getJson<{id: number; name: string}>('/sources/10')
    expect(result).toEqual({id: 10, name: 'Local'})
  })

  it('returns raw payload when response does not contain ApiResponse code field', async () => {
    useMockAdapter(async (config) => buildOkResponse(config, {status: 'UP'}))

    const result = await getJson<{status: string}>('/health')
    expect(result).toEqual({status: 'UP'})
  })

  it('rejects with ApiError when ApiResponse code is not 200', async () => {
    useMockAdapter(async (config) =>
      buildOkResponse(config, {
        code: 400,
        message: '参数校验失败',
        data: null,
        timestamp: '2026-12-28T06:01:00Z'
      })
    )

    await expect(getJson('/sources')).rejects.toMatchObject({
      name: 'ApiError',
      code: 400,
      message: '参数校验失败',
      timestamp: '2026-12-28T06:01:00Z'
    })
  })

  it('maps HTTP error responses carrying ApiResponse body to ApiError', async () => {
    useMockAdapter(async (config) => {
      throw new AxiosError('Request failed with status code 409', 'ERR_BAD_REQUEST', config, undefined, {
        data: {
          code: 409,
          message: '存储源名称已存在',
          data: null,
          timestamp: '2026-12-28T06:02:00Z'
        },
        status: 409,
        statusText: 'Conflict',
        headers: {},
        config
      })
    })

    await expect(postJson('/sources', {name: 'dup'})).rejects.toMatchObject({
      name: 'ApiError',
      code: 409,
      message: '存储源名称已存在',
      timestamp: '2026-12-28T06:02:00Z'
    })
  })

  it('falls back to HTTP status when error response has no ApiResponse body', async () => {
    useMockAdapter(async (config) => {
      throw new AxiosError('Bad Gateway', 'ERR_BAD_RESPONSE', config, undefined, {
        data: 'upstream error',
        status: 502,
        statusText: 'Bad Gateway',
        headers: {},
        config
      })
    })

    await expect(getJson('/sources')).rejects.toMatchObject({
      name: 'ApiError',
      code: 502,
      message: 'Bad Gateway'
    })
  })

  it('maps timeout errors (ECONNABORTED and status 0 timeout message) to Chinese message', async () => {
    useMockAdapter(async (config) => {
      throw new AxiosError('timeout of 120000ms exceeded', 'ECONNABORTED', config)
    })

    await expect(postJson('/sources/1/scan')).rejects.toMatchObject({
      name: 'ApiError',
      code: 0,
      message: '请求超时，请检查后端服务状态或稍后重试'
    })

    useMockAdapter(async (config) => {
      throw new AxiosError('request timeout', undefined, config)
    })

    const caught = await getJson('/sources').catch((err: unknown) => err)
    expect(caught).toBeInstanceOf(ApiError)
    expect((caught as ApiError).code).toBe(0)
    expect((caught as ApiError).message).toBe('请求超时，请检查后端服务状态或稍后重试')
  })

  it('maps ERR_NETWORK errors to Chinese message', async () => {
    useMockAdapter(async (config) => {
      throw new AxiosError('Network Error', 'ERR_NETWORK', config)
    })

    await expect(getJson('/sources')).rejects.toMatchObject({
      name: 'ApiError',
      code: 0,
      message: '网络连接失败，请确认后端服务已启动'
    })
  })

  it('forwards HTTP methods, payloads, and custom config across json helpers', async () => {
    const captured: Array<{method?: string; url?: string; data?: unknown; timeout?: number}> = []
    useMockAdapter(async (config) => {
      captured.push({
        method: config.method,
        url: config.url,
        data: config.data,
        timeout: config.timeout
      })
      return buildOkResponse(config, {code: 200, message: 'ok', data: 'ok', timestamp: ''})
    })

    await getJson('/sources', {timeout: 12_000})
    await postJson('/sources', {name: 'a'}, {timeout: 30_000})
    await putJson('/sources/1', {name: 'b'}, {timeout: 20_000})
    await patchJson('/sources/1/status', {enabled: false}, {timeout: 10_000})
    await deleteJson('/sources/1', {timeout: 5_000})

    expect(captured).toEqual([
      {method: 'get', url: '/sources', data: undefined, timeout: 12_000},
      {method: 'post', url: '/sources', data: JSON.stringify({name: 'a'}), timeout: 30_000},
      {method: 'put', url: '/sources/1', data: JSON.stringify({name: 'b'}), timeout: 20_000},
      {method: 'patch', url: '/sources/1/status', data: JSON.stringify({enabled: false}), timeout: 10_000},
      {method: 'delete', url: '/sources/1', data: undefined, timeout: 5_000}
    ])
  })
})
