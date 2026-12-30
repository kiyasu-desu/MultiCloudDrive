import {describe, expect, it} from 'vitest'
import type {StorageSourceResponse} from '@/api/sources'
import {
  buildConnectionTestPayload,
  buildSavePayload,
  bytesToQuotaInput,
  calcUsagePercent,
  createDefaultSourceForm,
  formatBytes,
  formatDateTime,
  formatLatency,
  getHealthStatusMeta,
  quotaInputToBytes,
  sourceToFormState,
  summarizeSourceLocation,
  validateEndpointUrl,
  validateLocalBasePath,
  validateRelativeStoragePath,
  validateSourceForm
} from '../storageSource'

function createSampleS3Source(overrides: Partial<StorageSourceResponse> = {}): StorageSourceResponse {
  return {
    id: 7,
    name: 'MinIO 主存储',
    sourceType: 'S3',
    basePath: '/media',
    totalBytes: 10 * 1024 ** 3,
    usedBytes: 2 * 1024 ** 3,
    quotaBytes: 10 * 1024 ** 3,
    priorityWeight: 80,
    healthStatus: 'ONLINE',
    lastLatencyMs: 24,
    lastProbedAt: '2026-12-28T04:00:00Z',
    createdAt: '2026-12-27T04:00:00Z',
    updatedAt: '2026-12-28T04:00:00Z',
    endpoint: 'http://127.0.0.1:9000',
    region: 'us-east-1',
    bucket: 'mcd-bucket',
    maskedAccessKey: 'mi****in',
    pathStyleAccess: true,
    username: null,
    secretKeyConfigured: true,
    passwordConfigured: false,
    ...overrides
  }
}

describe('storageSource formatting & capacity helpers', () => {
  it('formats byte values cleanly across units and invalid inputs', () => {
    expect(formatBytes(null)).toBe('--')
    expect(formatBytes(undefined)).toBe('--')
    expect(formatBytes(-5)).toBe('--')
    expect(formatBytes(0)).toBe('0 B')
    expect(formatBytes(512)).toBe('512 B')
    expect(formatBytes(1536)).toBe('1.5 KB')
    expect(formatBytes(10 * 1024 ** 3)).toBe('10 GB')
  })

  it('calculates usage percentage safely and rejects zero/invalid totals', () => {
    expect(calcUsagePercent(0, 0)).toBeNull()
    expect(calcUsagePercent(100, 0)).toBeNull()
    expect(calcUsagePercent(null, 1024)).toBeNull()
    expect(calcUsagePercent(-1, 1024)).toBeNull()
    expect(calcUsagePercent(256, 1024)).toBe(25)
    expect(calcUsagePercent(2048, 1024)).toBe(100)
  })

  it('formats latency and timestamps', () => {
    expect(formatLatency(null)).toBe('--')
    expect(formatLatency(18.6)).toBe('19 ms')
    expect(formatDateTime(null)).toBe('--')
    expect(formatDateTime('not-a-date')).toBe('--')
    expect(formatDateTime('2026-12-28T04:00:00Z')).not.toBe('--')
  })

  it('summarizes masked location per storage type', () => {
    expect(
      summarizeSourceLocation(createSampleS3Source({sourceType: 'LOCAL', basePath: '/data/mcd'}))
    ).toBe('/data/mcd')
    expect(summarizeSourceLocation(createSampleS3Source())).toBe(
      'http://127.0.0.1:9000 · mcd-bucket/media'
    )
    expect(
      summarizeSourceLocation(
        createSampleS3Source({
          sourceType: 'WEBDAV',
          endpoint: 'http://127.0.0.1:5244/dav',
          basePath: '/LocalTest'
        })
      )
    ).toBe('http://127.0.0.1:5244/dav (/LocalTest)')
  })
})

describe('quota unit lossless conversion', () => {
  it('converts bytes to the largest exact unit without precision loss', () => {
    expect(bytesToQuotaInput(null)).toEqual({value: null, unit: 'GB'})
    expect(bytesToQuotaInput(undefined)).toEqual({value: null, unit: 'GB'})
    expect(bytesToQuotaInput(0)).toEqual({value: 0, unit: 'GB'})
    expect(bytesToQuotaInput(10 * 1024 ** 3)).toEqual({value: 10, unit: 'GB'})
    expect(bytesToQuotaInput(1536 * 1024 ** 2)).toEqual({value: 1536, unit: 'MB'})
    expect(bytesToQuotaInput(12345)).toEqual({value: 12345, unit: 'B'})
  })

  it('round-trips arbitrary byte values cleanly', () => {
    for (const raw of [0, 12345, 512 * 1024, 1536 * 1024 ** 2, 10 * 1024 ** 3, 2 * 1024 ** 4]) {
      const input = bytesToQuotaInput(raw)
      expect(quotaInputToBytes(input.value, input.unit)).toBe(raw)
    }
    expect(quotaInputToBytes(null, 'GB')).toBeNull()
    expect(quotaInputToBytes(undefined, 'GB')).toBeNull()
    expect(quotaInputToBytes(0, 'TB')).toBe(0)
    expect(quotaInputToBytes(1.5, 'KB')).toBe(1536)
    expect(quotaInputToBytes(1.2, 'B')).toBe(1)
  })
})

describe('sourceToFormState credential safety', () => {
  it('never populates maskedAccessKey, secretKey, or password into edit form inputs', () => {
    const form = sourceToFormState(
      createSampleS3Source({
        maskedAccessKey: 'mi****in',
        secretKeyConfigured: true,
        passwordConfigured: true,
        username: 'admin'
      })
    )
    expect(form.accessKey).toBe('')
    expect(form.secretKey).toBe('')
    expect(form.password).toBe('')
    expect(form.username).toBe('admin')
    expect(form.quotaValue).toBe(10)
    expect(form.quotaUnit).toBe('GB')
  })
})

describe('validateEndpointUrl', () => {
  it('accepts valid S3 root endpoints and WebDAV endpoints with subpaths', () => {
    expect(validateEndpointUrl('http://127.0.0.1:9000', 'S3')).toBeNull()
    expect(validateEndpointUrl('https://s3.example.com/', 'S3')).toBeNull()
    expect(validateEndpointUrl('http://127.0.0.1:5244/dav/LocalTest', 'WEBDAV')).toBeNull()
    expect(validateEndpointUrl('http://[::1]:9000', 'S3')).toBeNull()
    expect(validateEndpointUrl('https://[2001:db8::1]/dav', 'WEBDAV')).toBeNull()
  })

  it('rejects S3 subpaths, embedded credentials, query/fragment, unsupported schemes, and invalid ports', () => {
    expect(validateEndpointUrl('http://127.0.0.1:9000/bucket', 'S3')).toContain('子路径')
    expect(validateEndpointUrl('http://user:pass@127.0.0.1:9000', 'S3')).toContain('内嵌认证信息')
    expect(validateEndpointUrl('http://127.0.0.1:5244/dav?foo=1', 'WEBDAV')).toContain('查询参数')
    expect(validateEndpointUrl('http://127.0.0.1:5244/dav#hash', 'WEBDAV')).toContain('锚点')
    expect(validateEndpointUrl('http://127.0.0.1:5244/dav?', 'WEBDAV')).toContain('查询参数')
    expect(validateEndpointUrl('ftp://127.0.0.1:21', 'WEBDAV')).toContain('HTTP 或 HTTPS')
    expect(validateEndpointUrl('http://127.0.0.1:0', 'S3')).toContain('端口')
    expect(validateEndpointUrl('http://127.0.0.1:70000', 'WEBDAV')).toContain('端口')
    expect(validateEndpointUrl('http://[::1]:70000', 'S3')).toContain('端口')
    expect(validateEndpointUrl('http://127.0.0.1:9000/my path', 'WEBDAV')).toContain('格式非法')
    expect(validateEndpointUrl('http://127.0.0.1:9000\t/dav', 'WEBDAV')).toContain('格式非法')
    expect(validateEndpointUrl('http://127.0.0.1:9000\\dav', 'WEBDAV')).toContain('格式非法')
  })
})

describe('validateLocalBasePath and validateRelativeStoragePath', () => {
  it('validates local basePath boundaries and C1 control characters', () => {
    expect(validateLocalBasePath('./data')).toBeNull()
    expect(validateLocalBasePath('D:\\storage')).toBeNull()
    expect(validateLocalBasePath('/data/\u0085bad')).toContain('控制字符')
    expect(validateLocalBasePath('/' + 'a'.repeat(512))).toContain('512')
    expect(validateLocalBasePath('.')).toContain('不能归一化为空路径')
    expect(validateLocalBasePath('./')).toContain('不能归一化为空路径')
    expect(validateLocalBasePath('.\\')).toContain('不能归一化为空路径')
    expect(validateLocalBasePath('./.')).toContain('不能归一化为空路径')
  })

  it('validates remote basePath and scan prefix segments consistently with backend', () => {
    expect(validateRelativeStoragePath('', '扫描前缀')).toBeNull()
    expect(validateRelativeStoragePath('/', '扫描前缀')).toBeNull()
    expect(validateRelativeStoragePath('docs/', '扫描前缀')).toBeNull()
    expect(validateRelativeStoragePath('/docs/sub', '基准路径', {enforceLeadingSlashLength: true})).toBeNull()
    expect(
      validateRelativeStoragePath('/' + 'a'.repeat(511), '基准路径', {enforceLeadingSlashLength: true})
    ).toBeNull()

    expect(validateRelativeStoragePath('docs/\u0085bad', '扫描前缀')).toContain('控制字符')
    expect(validateRelativeStoragePath('C:/docs', '扫描前缀')).toContain('盘符前缀')
    expect(validateRelativeStoragePath('docs/C:/sub', '扫描前缀')).toContain('盘符前缀')
    expect(validateRelativeStoragePath('//share/docs', '扫描前缀')).toContain('双斜杠')
    expect(validateRelativeStoragePath('docs//a', '扫描前缀')).toContain('空路径段')
    expect(validateRelativeStoragePath('docs//', '扫描前缀')).toContain('空路径段')
    expect(validateRelativeStoragePath('./docs', '扫描前缀')).toContain('穿越段')
    expect(validateRelativeStoragePath('docs/../secret', '扫描前缀')).toContain('穿越段')
    expect(
      validateRelativeStoragePath('a'.repeat(512), '基准路径', {enforceLeadingSlashLength: true})
    ).toContain('512')
    expect(validateRelativeStoragePath('a'.repeat(512), '扫描前缀')).toBeNull()
    expect(validateRelativeStoragePath('a'.repeat(513), '扫描前缀')).toContain('512')
  })
})

describe('validateSourceForm', () => {
  it('skips name and priorityWeight in probe scope', () => {
    const form = createDefaultSourceForm('LOCAL')
    form.basePath = '/tmp/mcd'
    form.name = ''
    form.priorityWeight = 0

    expect(validateSourceForm(form, 'create', undefined, 'probe')).toEqual({})
    const saveErrors = validateSourceForm(form, 'create', undefined, 'save')
    expect(saveErrors.name).toBeTruthy()
    expect(saveErrors.priorityWeight).toBeTruthy()
  })

  it('rejects negative and overflowing quota values while allowing null and zero', () => {
    const form = createDefaultSourceForm('LOCAL')
    form.name = '配额边界'
    form.basePath = '/data/mcd'

    form.quotaValue = null
    expect(validateSourceForm(form, 'create')).toEqual({})

    form.quotaValue = 0
    expect(validateSourceForm(form, 'create')).toEqual({})

    form.quotaValue = -1
    expect(validateSourceForm(form, 'create').quotaValue).toContain('不能小于 0')

    form.quotaValue = 10000
    form.quotaUnit = 'TB'
    expect(validateSourceForm(form, 'create').quotaValue).toContain('安全整数')
  })

  it('rejects control characters in LOCAL basePath', () => {
    const form = createDefaultSourceForm('LOCAL')
    form.name = '本地测试'
    form.basePath = '/data/\u0000bad'
    expect(validateSourceForm(form, 'create').basePath).toContain('控制字符')
  })

  it('enforces S3 credential requirements on create and paired change on edit', () => {
    const createForm = createDefaultSourceForm('S3')
    createForm.name = 'S3 新建'
    createForm.endpoint = 'http://127.0.0.1:9000'
    createForm.bucket = 'mcd-bucket'
    const createErrors = validateSourceForm(createForm, 'create')
    expect(createErrors.accessKey).toBeTruthy()
    expect(createErrors.secretKey).toBeTruthy()

    const editForm = sourceToFormState(createSampleS3Source())
    const editCtx = {
      sourceId: 7,
      originalUsername: null,
      maskedAccessKey: 'mi****in',
      secretKeyConfigured: true,
      passwordConfigured: false
    }
    expect(validateSourceForm(editForm, 'edit', editCtx)).toEqual({})

    editForm.accessKey = 'new-access-key'
    expect(validateSourceForm(editForm, 'edit', editCtx).secretKey).toBe(
      '更换 S3 AccessKey 时请同时提供对应的 SecretKey'
    )
  })

  it('enforces WebDAV paired username/password change rules and allows switching to anonymous', () => {
    const editCtx = {
      sourceId: 9,
      originalUsername: 'admin',
      maskedAccessKey: null,
      secretKeyConfigured: false,
      passwordConfigured: true
    }

    const form = createDefaultSourceForm('WEBDAV')
    form.name = 'WebDAV'
    form.endpoint = 'http://127.0.0.1:5244/dav'
    form.username = 'admin'
    expect(validateSourceForm(form, 'edit', editCtx)).toEqual({})

    form.username = 'other-user'
    expect(validateSourceForm(form, 'edit', editCtx).password).toBe(
      '更换 WebDAV 用户名时请同时提供对应密码'
    )

    form.username = ''
    form.password = ''
    expect(validateSourceForm(form, 'edit', editCtx)).toEqual({})

    const anonCtx = {...editCtx, originalUsername: null, passwordConfigured: false}
    form.username = 'enabled-user'
    expect(validateSourceForm(form, 'edit', anonCtx).password).toBe(
      '启用 WebDAV 认证用户名时请同时提供对应密码'
    )
  })

  it('validates remote basePath traversal segments and normalized leading-slash length in form', () => {
    const form = createDefaultSourceForm('WEBDAV')
    form.name = 'WebDAV 路径校验'
    form.endpoint = 'http://127.0.0.1:5244/dav'
    form.basePath = 'docs/../escape'
    expect(validateSourceForm(form, 'create').basePath).toContain('穿越段')

    form.basePath = 'a'.repeat(512)
    expect(validateSourceForm(form, 'create').basePath).toContain('512')
  })
})

describe('payload builders', () => {
  it('omits cross-type fields and blank edit credentials and attaches sourceId for edit probes', () => {
    const s3Edit = sourceToFormState(createSampleS3Source())
    const probePayload = buildConnectionTestPayload(s3Edit, 7)
    expect(probePayload).toEqual({
      sourceId: 7,
      sourceType: 'S3',
      basePath: '/media',
      quotaBytes: 10 * 1024 ** 3,
      endpoint: 'http://127.0.0.1:9000',
      region: 'us-east-1',
      bucket: 'mcd-bucket',
      pathStyleAccess: true
    })
    expect('accessKey' in probePayload).toBe(false)
    expect('secretKey' in probePayload).toBe(false)
    expect('username' in probePayload).toBe(false)
    expect('password' in probePayload).toBe(false)

    const savePayload = buildSavePayload(s3Edit)
    expect(savePayload.name).toBe('MinIO 主存储')
    expect(savePayload.priorityWeight).toBe(80)
    expect('sourceId' in savePayload).toBe(false)
  })

  it('drops password when WebDAV username is cleared', () => {
    const form = createDefaultSourceForm('WEBDAV')
    form.name = '  匿名 WebDAV  '
    form.endpoint = 'http://127.0.0.1:5244/dav'
    form.username = '   '
    form.password = 'should-not-send'

    const payload = buildSavePayload(form)
    expect(payload.name).toBe('匿名 WebDAV')
    expect('username' in payload).toBe(false)
    expect('password' in payload).toBe(false)
    expect('bucket' in payload).toBe(false)
  })
})

describe('getHealthStatusMeta safe lookup', () => {
  it('returns exact metadata for known statuses and falls back safely for unknown or prototype keys', () => {
    expect(getHealthStatusMeta('ONLINE')).toEqual({label: '在线', tagType: 'success', symbol: '●'})
    expect(getHealthStatusMeta('DEGRADED').tagType).toBe('warning')
    expect(getHealthStatusMeta('OFFLINE').tagType).toBe('danger')
    expect(getHealthStatusMeta('UNVERIFIED').label).toBe('待探活')
    expect(getHealthStatusMeta('DISABLED').label).toBe('已停用')

    const fallback = {label: '未知', tagType: 'info', symbol: '?'}
    expect(getHealthStatusMeta(null)).toEqual(fallback)
    expect(getHealthStatusMeta(undefined)).toEqual(fallback)
    expect(getHealthStatusMeta('MAINTENANCE')).toEqual(fallback)
    expect(getHealthStatusMeta('toString')).toEqual(fallback)
  })
})
