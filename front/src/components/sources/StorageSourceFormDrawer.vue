<script setup lang="ts">
import {computed, reactive, ref, watch} from 'vue'
import {
  createSource,
  testSourceConnection,
  updateSource,
  type StorageProbeResponse,
  type StorageSourceResponse,
  type StorageType
} from '@/api/sources'
import {
  DEFAULT_PRIORITY_WEIGHT,
  HEALTH_STATUS_META,
  MAX_BASE_PATH_LENGTH,
  MAX_NAME_LENGTH,
  MAX_PRIORITY_WEIGHT,
  MIN_PRIORITY_WEIGHT,
  QUOTA_UNIT_OPTIONS,
  STORAGE_TYPE_OPTIONS,
  buildConnectionTestPayload,
  buildSavePayload,
  createDefaultSourceForm,
  formatBytes,
  formatLatency,
  sourceToFormState,
  validateSourceForm,
  type EditCredentialContext,
  type StorageSourceFormState
} from '@/utils/storageSource'

const props = defineProps<{
  modelValue: boolean
  mode: 'create' | 'edit'
  source: StorageSourceResponse | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: [source: StorageSourceResponse]
}>()

const form = reactive<StorageSourceFormState>(createDefaultSourceForm('LOCAL'))
const fieldErrors = ref<Record<string, string>>({})
const submitError = ref('')
const saving = ref(false)
const probing = ref(false)
const probeResult = ref<StorageProbeResponse | null>(null)
const probeError = ref('')

let probeSeq = 0

const drawerTitle = computed(() =>
  props.mode === 'create' ? '新增异构存储源' : '编辑异构存储源'
)

const currentTypeOption = computed(() =>
  STORAGE_TYPE_OPTIONS.find((item) => item.value === form.sourceType)
)

const basePathLabel = computed(() => {
  if (form.sourceType === 'LOCAL') return '本地基准目录'
  if (form.sourceType === 'S3') return '对象前缀'
  return '挂载子路径'
})

const basePathPlaceholder = computed(() => {
  if (form.sourceType === 'LOCAL') return '例如：/data/multicloud 或 D:\\storage'
  if (form.sourceType === 'S3') return '默认 /（桶根目录），例如：/media'
  return '默认 /，例如：/LocalTest'
})

const editCtx = computed<EditCredentialContext | undefined>(() => {
  if (props.mode !== 'edit' || !props.source) {
    return undefined
  }
  return {
    sourceId: props.source.id,
    originalUsername: props.source.username,
    maskedAccessKey: props.source.maskedAccessKey,
    secretKeyConfigured: props.source.secretKeyConfigured,
    passwordConfigured: props.source.passwordConfigured
  }
})

const isWebDavAnonymous = computed(
  () => form.sourceType === 'WEBDAV' && form.username.trim().length === 0
)

const webDavPasswordHint = computed(() => {
  if (isWebDavAnonymous.value) {
    return '当前为匿名访问模式，无需填写密码。'
  }
  if (props.mode === 'edit' && props.source?.passwordConfigured) {
    return '当前已加密保存密码，留空保持不变；若启用或更换用户名须同步填写密码。'
  }
  if (props.mode === 'edit') {
    return '启用或更换 WebDAV 认证用户名时，须同步提供对应密码。'
  }
  return '认证密码将采用 AES-256-GCM 加密后持久化。'
})

const probeAlertType = computed<'success' | 'warning' | 'error'>(() => {
  if (!probeResult.value || !probeResult.value.reachable) {
    return 'error'
  }
  if (probeResult.value.probeStatus === 'DEGRADED') {
    return 'warning'
  }
  return 'success'
})

const probeAlertTitle = computed(() => {
  if (!probeResult.value) return ''
  const statusMeta = HEALTH_STATUS_META[probeResult.value.probeStatus]
  const prefix = probeResult.value.reachable ? '预检通过' : '预检失败'
  return `${prefix} · ${statusMeta.symbol} ${statusMeta.label} · 耗时 ${formatLatency(probeResult.value.latencyMs)}`
})

const probeCapacitySummary = computed(() => {
  if (!probeResult.value || !probeResult.value.reachable) {
    return ''
  }
  const hasTotal = probeResult.value.totalBytes !== null
  const hasUsed = probeResult.value.usedBytes !== null
  if (!hasTotal && !hasUsed) {
    return ''
  }
  return `探测容量：已用 ${formatBytes(probeResult.value.usedBytes)} / 总量 ${formatBytes(probeResult.value.totalBytes)}`
})

function resetProbeState() {
  probeSeq++
  probing.value = false
  probeResult.value = null
  probeError.value = ''
}

function applyFormState(next: StorageSourceFormState) {
  Object.assign(form, next)
}

function clearFieldError(field: string) {
  if (field in fieldErrors.value) {
    const next = {...fieldErrors.value}
    delete next[field]
    fieldErrors.value = next
  }
}

function validateSingleField(field: string) {
  const errors = validateSourceForm(form, props.mode, editCtx.value, 'save')
  const next = {...fieldErrors.value}
  if (errors[field]) {
    next[field] = errors[field]
  } else {
    delete next[field]
  }
  fieldErrors.value = next
}

function handleSourceTypeChange(nextType: StorageType | string | number | boolean | undefined) {
  if (nextType !== 'LOCAL' && nextType !== 'S3' && nextType !== 'WEBDAV') {
    return
  }
  if (form.basePath === '' || form.basePath === '/') {
    form.basePath = nextType === 'LOCAL' ? '' : '/'
  }
  fieldErrors.value = {}
  submitError.value = ''
  resetProbeState()
}

function handleQuotaValueChange(value: number | null | undefined) {
  form.quotaValue = value === undefined ? null : value
  clearFieldError('quotaValue')
}

function handlePriorityWeightChange(value: number | null | undefined) {
  form.priorityWeight = value ?? DEFAULT_PRIORITY_WEIGHT
  clearFieldError('priorityWeight')
}

function revalidateFieldIfHasError(field: string) {
  if (field in fieldErrors.value) {
    validateSingleField(field)
  }
}

function handleS3AccessKeyInput() {
  clearFieldError('accessKey')
  revalidateFieldIfHasError('secretKey')
}

function handleS3AccessKeyBlur() {
  validateSingleField('accessKey')
  revalidateFieldIfHasError('secretKey')
}

function handleWebDavUsernameInput() {
  clearFieldError('username')
  if (form.username.trim().length === 0 && form.password.length > 0) {
    form.password = ''
    clearFieldError('password')
  }
  revalidateFieldIfHasError('password')
}

function handleDrawerClosed() {
  if (!props.modelValue) {
    resetProbeState()
    fieldErrors.value = {}
    submitError.value = ''
    applyFormState(createDefaultSourceForm('LOCAL'))
  }
}

watch(
  [() => props.modelValue, () => props.mode, () => props.source],
  ([visible, mode, source]) => {
    resetProbeState()
    fieldErrors.value = {}
    submitError.value = ''
    if (!visible) {
      form.accessKey = ''
      form.secretKey = ''
      form.password = ''
      return
    }
    if (mode === 'edit' && source) {
      applyFormState(sourceToFormState(source))
    } else {
      applyFormState(createDefaultSourceForm('LOCAL'))
    }
  },
  {immediate: true}
)

watch(
  [
    () => form.sourceType,
    () => form.basePath,
    () => form.quotaValue,
    () => form.quotaUnit,
    () => form.endpoint,
    () => form.region,
    () => form.bucket,
    () => form.accessKey,
    () => form.secretKey,
    () => form.pathStyleAccess,
    () => form.username,
    () => form.password
  ],
  () => {
    if (probeResult.value || probeError.value || probing.value) {
      resetProbeState()
    }
  }
)

function handleVisibleChange(nextVisible: boolean) {
  if (!nextVisible && saving.value) {
    return
  }
  if (!nextVisible) {
    resetProbeState()
  }
  emit('update:modelValue', nextVisible)
}

function handleClose() {
  if (saving.value) {
    return
  }
  resetProbeState()
  emit('update:modelValue', false)
}

async function handleTestConnection() {
  if (saving.value || probing.value) {
    return
  }
  submitError.value = ''
  const errors = validateSourceForm(form, props.mode, editCtx.value, 'probe')
  if (Object.keys(errors).length > 0) {
    fieldErrors.value = {...fieldErrors.value, ...errors}
    probeResult.value = null
    probeError.value = '请先修正连接参数后再执行预检。'
    return
  }
  const seq = ++probeSeq
  probing.value = true
  probeResult.value = null
  probeError.value = ''
  try {
    const payload = buildConnectionTestPayload(
      form,
      props.mode === 'edit' ? props.source?.id : undefined
    )
    const result = await testSourceConnection(payload)
    if (seq !== probeSeq) {
      return
    }
    probeResult.value = result
  } catch (err) {
    if (seq !== probeSeq) {
      return
    }
    probeError.value = err instanceof Error ? err.message : '连通性预检失败，请检查网络与后端服务'
  } finally {
    if (seq === probeSeq) {
      probing.value = false
    }
  }
}

async function handleSubmit() {
  if (saving.value || probing.value) {
    return
  }
  submitError.value = ''
  const errors = validateSourceForm(form, props.mode, editCtx.value, 'save')
  fieldErrors.value = errors
  if (Object.keys(errors).length > 0) {
    return
  }
  saving.value = true
  try {
    const payload = buildSavePayload(form)
    const saved =
      props.mode === 'edit' && props.source
        ? await updateSource(props.source.id, payload)
        : await createSource(payload)
    emit('saved', saved)
    emit('update:modelValue', false)
  } catch (err) {
    submitError.value = err instanceof Error ? err.message : '保存存储源失败，请稍后重试'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-drawer
    :model-value="modelValue"
    size="min(560px, 94vw)"
    destroy-on-close
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @update:model-value="handleVisibleChange"
    @closed="handleDrawerClosed"
  >
    <template #header>
      <h2 class="drawer-title">{{ drawerTitle }}</h2>
    </template>

    <el-form
      label-position="top"
      class="source-form"
      :disabled="saving"
      @submit.prevent="handleSubmit"
    >
      <el-form-item label="存储源类型" required>
        <el-radio-group
          v-model="form.sourceType"
          :disabled="mode === 'edit'"
          class="type-radio-group"
          @change="handleSourceTypeChange"
        >
          <el-radio
            v-for="item in STORAGE_TYPE_OPTIONS"
            :key="item.value"
            :value="item.value"
          >
            {{ item.shortLabel }}
          </el-radio>
        </el-radio-group>
        <p class="field-hint">
          {{ currentTypeOption?.description }}
          <span v-if="mode === 'edit'"> 编辑态不可变更存储源类型，如需更换请新建存储源。</span>
        </p>
      </el-form-item>

      <el-form-item label="存储源名称" required :error="fieldErrors.name">
        <el-input
          v-model="form.name"
          name="sourceName"
          :maxlength="MAX_NAME_LENGTH"
          show-word-limit
          placeholder="例如：主 MinIO 存储或本地归档盘"
          @input="clearFieldError('name')"
          @blur="validateSingleField('name')"
        />
      </el-form-item>

      <el-form-item
        :label="basePathLabel"
        :required="form.sourceType === 'LOCAL'"
        :error="fieldErrors.basePath"
      >
        <el-input
          v-model="form.basePath"
          name="basePath"
          :maxlength="MAX_BASE_PATH_LENGTH"
          :placeholder="basePathPlaceholder"
          autocorrect="off"
          autocapitalize="none"
          spellcheck="false"
          @input="clearFieldError('basePath')"
          @blur="validateSingleField('basePath')"
        />
        <p v-if="mode === 'edit'" class="field-hint">
          若该存储源下已有已纳管文件，后端将拒绝修改基准路径、存储桶或 WebDAV 挂载路径。
        </p>
      </el-form-item>

      <template v-if="form.sourceType === 'S3'">
        <el-form-item label="S3 服务端点 (Endpoint)" required :error="fieldErrors.endpoint">
          <el-input
            v-model="form.endpoint"
            name="s3Endpoint"
            placeholder="例如：http://127.0.0.1:9000"
            autocomplete="off"
            autocorrect="off"
            autocapitalize="none"
            spellcheck="false"
            @input="clearFieldError('endpoint')"
            @blur="validateSingleField('endpoint')"
          />
          <p class="field-hint">
            仅填写 HTTP/HTTPS 协议、主机与端口，不可携带子路径、查询参数或内嵌账号密码。
          </p>
        </el-form-item>

        <div class="two-col-row">
          <el-form-item label="存储桶 (Bucket)" required :error="fieldErrors.bucket">
            <el-input
              v-model="form.bucket"
              name="s3Bucket"
              placeholder="例如：multicloud"
              autocorrect="off"
              autocapitalize="none"
              spellcheck="false"
              @input="clearFieldError('bucket')"
              @blur="validateSingleField('bucket')"
            />
          </el-form-item>

          <el-form-item label="区域 (Region，可选)" :error="fieldErrors.region">
            <el-input
              v-model="form.region"
              name="s3Region"
              placeholder="例如：us-east-1"
              autocorrect="off"
              autocapitalize="none"
              spellcheck="false"
              @input="clearFieldError('region')"
            />
          </el-form-item>
        </div>

        <el-form-item
          label="AccessKey"
          :required="mode === 'create'"
          :error="fieldErrors.accessKey"
        >
          <el-input
            v-model="form.accessKey"
            name="s3AccessKey"
            :placeholder="mode === 'edit' ? '留空保持原 AccessKey 不变' : '输入 S3 AccessKey'"
            autocomplete="off"
            autocorrect="off"
            autocapitalize="none"
            spellcheck="false"
            @input="handleS3AccessKeyInput"
            @blur="handleS3AccessKeyBlur"
          />
          <p v-if="mode === 'edit'" class="field-hint">
            当前已配置：{{ source?.maskedAccessKey ?? '******' }}，留空保持不变。
          </p>
        </el-form-item>

        <el-form-item
          label="SecretKey"
          :required="mode === 'create'"
          :error="fieldErrors.secretKey"
        >
          <el-input
            v-model="form.secretKey"
            name="s3SecretKey"
            type="password"
            show-password
            :placeholder="mode === 'edit' ? '留空保持原 SecretKey 不变' : '输入 S3 SecretKey'"
            autocomplete="new-password"
            @input="clearFieldError('secretKey')"
            @blur="validateSingleField('secretKey')"
          />
          <p class="field-hint">
            {{
              mode === 'edit'
                ? '已加密存储，留空保持不变；若更换 AccessKey 须同步填写新 SecretKey。'
                : '敏感凭据将采用 AES-256-GCM 加密后持久化。'
            }}
          </p>
        </el-form-item>

        <el-form-item label="Path-Style 访问模式">
          <div class="switch-row">
            <el-switch v-model="form.pathStyleAccess"/>
            <span class="field-hint inline-hint">
              MinIO 及自建 S3 兼容服务通常需开启（默认开启）。
            </span>
          </div>
        </el-form-item>
      </template>

      <template v-else-if="form.sourceType === 'WEBDAV'">
        <el-form-item label="WebDAV 服务端点 (Endpoint)" required :error="fieldErrors.endpoint">
          <el-input
            v-model="form.endpoint"
            name="webdavEndpoint"
            placeholder="例如：http://127.0.0.1:5244/dav/LocalTest"
            autocomplete="off"
            autocorrect="off"
            autocapitalize="none"
            spellcheck="false"
            @input="clearFieldError('endpoint')"
            @blur="validateSingleField('endpoint')"
          />
          <p class="field-hint">
            支持包含挂载子路径，禁止内嵌凭据、查询参数或锚点。
          </p>
        </el-form-item>

        <el-form-item label="认证用户名（可选）" :error="fieldErrors.username">
          <el-input
            v-model="form.username"
            name="webdavUsername"
            placeholder="留空表示匿名访问"
            autocomplete="off"
            autocorrect="off"
            autocapitalize="none"
            spellcheck="false"
            @input="handleWebDavUsernameInput"
            @blur="validateSingleField('username')"
          />
        </el-form-item>

        <el-form-item label="认证密码" :error="fieldErrors.password">
          <el-input
            v-model="form.password"
            name="webdavPassword"
            type="password"
            show-password
            :disabled="isWebDavAnonymous"
            :placeholder="mode === 'edit' && source?.passwordConfigured ? '留空保持原密码不变' : '输入认证密码'"
            autocomplete="new-password"
            @input="clearFieldError('password')"
            @blur="validateSingleField('password')"
          />
          <p class="field-hint">{{ webDavPasswordHint }}</p>
        </el-form-item>
      </template>

      <div class="two-col-row">
        <el-form-item label="写入路由优先级权重" required :error="fieldErrors.priorityWeight">
          <el-input-number
            :model-value="form.priorityWeight"
            :min="MIN_PRIORITY_WEIGHT"
            :max="MAX_PRIORITY_WEIGHT"
            :step="1"
            :precision="0"
            class="full-width"
            @update:model-value="handlePriorityWeightChange"
            @blur="validateSingleField('priorityWeight')"
          />
          <p class="field-hint">1～100，数值越大越优先承接智能写入路由。</p>
        </el-form-item>

        <el-form-item label="逻辑配额上限（可选）" :error="fieldErrors.quotaValue">
          <div class="quota-row">
            <el-input-number
              :model-value="form.quotaValue ?? undefined"
              :min="0"
              :controls="false"
              placeholder="不限 / 自动探测"
              class="quota-input"
              @update:model-value="handleQuotaValueChange"
              @blur="validateSingleField('quotaValue')"
            />
            <el-select
              v-model="form.quotaUnit"
              class="quota-unit-select"
              aria-label="逻辑配额单位"
              @change="validateSingleField('quotaValue')"
            >
              <el-option
                v-for="unit in QUOTA_UNIT_OPTIONS"
                :key="unit.value"
                :label="unit.label"
                :value="unit.value"
              />
            </el-select>
          </div>
          <p class="field-hint">当 S3 或 WebDAV 未上报总容量时作为逻辑上限。</p>
        </el-form-item>
      </div>

      <div class="feedback-stack">
        <div v-if="probeResult" role="status" aria-live="polite">
          <el-alert
            :type="probeAlertType"
            :title="probeAlertTitle"
            :closable="false"
            show-icon
          >
            <p class="alert-detail">{{ probeResult.message || '连通性探测已完成。' }}</p>
            <p v-if="probeCapacitySummary" class="alert-detail alert-meta">
              {{ probeCapacitySummary }}
            </p>
          </el-alert>
        </div>

        <el-alert
          v-if="probeError"
          type="error"
          role="alert"
          :title="probeError"
          :closable="false"
          show-icon
        />

        <el-alert
          v-if="submitError"
          type="error"
          role="alert"
          :title="submitError"
          :closable="false"
          show-icon
        />
      </div>
    </el-form>

    <template #footer>
      <div class="drawer-footer">
        <el-button
          native-type="button"
          :loading="probing"
          :disabled="saving"
          @click="handleTestConnection"
        >
          测试连通性
        </el-button>
        <div class="footer-actions">
          <el-button native-type="button" :disabled="saving" @click="handleClose">
            取消
          </el-button>
          <el-button
            type="primary"
            native-type="button"
            :loading="saving"
            :disabled="probing"
            @click="handleSubmit"
          >
            {{ mode === 'create' ? '保存存储源' : '保存修改' }}
          </el-button>
        </div>
      </div>
    </template>
  </el-drawer>
</template>

<style scoped>
.drawer-title {
  margin: 0;
  font-size: 1.05rem;
  font-weight: 650;
  color: var(--mcd-text-primary);
}

.source-form {
  display: grid;
  gap: 2px;
}

.type-radio-group {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
}

.field-hint {
  margin: 4px 0 0;
  font-size: 0.78rem;
  line-height: 1.45;
  color: var(--mcd-text-muted);
}

.inline-hint {
  margin: 0;
}

.two-col-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.switch-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.quota-row {
  display: flex;
  inline-size: 100%;
  gap: 8px;
}

.quota-input {
  flex: 1;
  min-inline-size: 0;
}

.quota-unit-select {
  inline-size: 84px;
  flex-shrink: 0;
}

.full-width {
  inline-size: 100%;
}

.feedback-stack {
  display: grid;
  gap: 10px;
  margin-block-start: 4px;
}

.alert-detail {
  margin: 2px 0 0;
  font-size: 0.82rem;
  line-height: 1.45;
}

.alert-meta {
  color: var(--mcd-text-secondary);
}

.drawer-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.footer-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

@media (max-width: 560px) {
  .two-col-row {
    grid-template-columns: 1fr;
    gap: 0;
  }
}
</style>
