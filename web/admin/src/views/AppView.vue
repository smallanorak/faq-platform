<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>接入凭据</h2>
        <p>应用级 appId / secret、QPS、到期时间与 IP 访问策略。密钥只在签发或轮换时显示一次，服务端之后只返回掩码。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openCreate">签发接入凭据</el-button>
      </div>
    </div>

    <div class="card">
      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="还没有接入应用，点右上角签发"
      >
        <el-table-column prop="appId" label="appId" width="210" class-name="mono" />
        <el-table-column prop="tenantId" label="租户" width="190" class-name="mono" />
        <el-table-column prop="name" label="名称" min-width="130">
          <template #default="{ row }">{{ row.name || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'" effect="light">
              {{ row.status === 'ENABLED' ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="网络访问" width="96">
          <template #default="{ row }">
            <el-tag :type="ipType(row.ipPolicyMode)" effect="light">{{ ipLabel(row.ipPolicyMode) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="配额" width="100">
          <template #default="{ row }">{{ row.maxQps > 0 ? `${row.maxQps}/s` : '跟随租户' }}</template>
        </el-table-column>
        <el-table-column label="到期" width="180">
          <template #default="{ row }">
            {{ row.expiresAt ? `${formatTime(row.expiresAt)}${expired(row.expiresAt) ? '（已过期）' : ''}` : '永久' }}
          </template>
        </el-table-column>
        <el-table-column prop="secretMasked" label="密钥" width="130" class-name="mono">
          <template #default="{ row }">{{ row.secretMasked || '—' }}</template>
        </el-table-column>
        <el-table-column label="来源" width="88">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ row.source }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最近轮换" width="170">
          <template #default="{ row }">{{ formatTime(row.secretRotatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="360" fixed="right">
          <template #default="{ row }">
            <el-button link :type="row.status === 'ENABLED' ? 'warning' : 'success'" @click="toggle(row)">
              {{ row.status === 'ENABLED' ? '停用' : '启用' }}
            </el-button>
            <el-button link type="primary" @click="openRotate(row)">轮换密钥</el-button>
            <template v-if="row.source === 'DB'">
              <el-button link @click="openLimits(row)">配额/到期</el-button>
              <el-button v-if="row.ipPolicyMode !== 'OFF'" link type="danger" @click="forceOffIp(row)">强制关闭 IP</el-button>
              <el-button link type="danger" @click="remove(row)">删除</el-button>
            </template>
            <el-button link @click="invalidate(row)">失效缓存</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="createVisible" title="签发接入凭据" width="560px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="appId" required>
          <el-input v-model="createForm.appId" placeholder="crm-portal" />
          <div class="field-tip">小写字母、数字、中划线，2–64 位，创建后不可改。</div>
        </el-form-item>
        <el-form-item label="租户 ID" required>
          <el-input v-model="createForm.tenantId" placeholder="19 位租户 ID，按字符串填写" />
        </el-form-item>
        <el-form-item label="应用名称">
          <el-input v-model="createForm.name" placeholder="CRM 门户，可留空" />
        </el-form-item>
        <div class="form-grid">
          <el-form-item label="应用级 QPS">
            <el-input-number v-model="createForm.maxQps" :min="0" controls-position="right" />
            <div class="field-tip">0 表示跟随租户配额。</div>
          </el-form-item>
          <el-form-item label="凭据到期时间">
            <el-date-picker
              v-model="createForm.expiresAt"
              type="datetime"
              placeholder="留空永不过期"
              value-format="YYYY-MM-DDTHH:mm:ss.SSSZ"
            />
          </el-form-item>
        </div>
        <el-form-item label="签名密钥" required>
          <div class="secret-row">
            <el-input v-model="createForm.secret" />
            <el-button @click="createForm.secret = randomSecret()">换一个</el-button>
          </div>
          <div class="field-tip">至少 16 位，建议直接用生成的随机串。</div>
        </el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="createForm.enabled" active-text="立即启用" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="create">签发</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="limitsVisible" :title="`配额与到期 · ${limitsTarget?.appId || ''}`" width="520px">
      <el-form label-position="top">
        <el-form-item label="应用级 QPS">
          <el-input-number v-model="limitsForm.maxQps" :min="0" controls-position="right" />
          <div class="field-tip">0 表示跟随租户配额；正数只对该应用生效。</div>
        </el-form-item>
        <el-form-item label="到期时间">
          <el-date-picker
            v-model="limitsForm.expiresAt"
            type="datetime"
            placeholder="留空表示不修改"
            value-format="YYYY-MM-DDTHH:mm:ss.SSSZ"
          />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="limitsForm.clearExpiresAt">清空到期时间（永不过期）</el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="limitsVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveLimits">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rotateVisible" :title="`轮换密钥 · ${rotateTarget?.appId || ''}`" width="540px">
      <el-alert type="warning" :closable="false" show-icon>
        旧密钥在下一次缓存过期（或点「失效缓存」）后失效，建议先与接入方约好切换时间。
      </el-alert>
      <div class="secret-row" style="margin-top: 14px">
        <el-input v-model="rotateSecret" />
        <el-button @click="rotateSecret = randomSecret()">换一个</el-button>
      </div>
      <template #footer>
        <el-button @click="rotateVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="confirmRotate">确认轮换</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="secretVisible" title="密钥已签发" width="520px">
      <p>应用 <span class="mono">{{ issued.appId }}</span> 的密钥如下：</p>
      <div class="secret-box">
        <code>{{ issued.secret }}</code>
        <el-button size="small" @click="copy(issued.secret)">复制</el-button>
      </div>
      <el-alert type="warning" :closable="false" show-icon>
        这只显示这一次。服务端按 AES-256-GCM 加密入库，之后只能拿到掩码，丢失只能轮换。
      </el-alert>
      <template #footer>
        <el-button type="primary" @click="secretVisible = false">我已妥善保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { platformApi } from '@/api/platform'
import type { AppCredential, IpMode } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)

const rows = ref<AppCredential[]>([])
const loading = ref(false)
const createVisible = ref(false)
const creating = ref(false)
const createForm = reactive({
  appId: '',
  tenantId: '',
  name: '',
  maxQps: 0,
  expiresAt: '' as string,
  secret: randomSecret(),
  enabled: true
})

const limitsVisible = ref(false)
const limitsTarget = ref<AppCredential | null>(null)
const limitsForm = reactive({ maxQps: 0, expiresAt: '' as string, clearExpiresAt: false })
const saving = ref(false)

const rotateVisible = ref(false)
const rotateTarget = ref<AppCredential | null>(null)
const rotateSecret = ref('')

const secretVisible = ref(false)
const issued = reactive({ appId: '', secret: '' })

function randomSecret() {
  const bytes = new Uint8Array(24)
  crypto.getRandomValues(bytes)
  return Array.from(bytes)
    .map((byte) => byte.toString(16).padStart(2, '0'))
    .join('')
}

function formatTime(value?: string | null) {
  if (!value) return '—'
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function expired(value: string) {
  return new Date(value).getTime() <= Date.now()
}

function ipLabel(mode: IpMode) {
  if (mode === 'ENFORCE') return '强制'
  if (mode === 'OBSERVE') return '观察'
  return '关闭'
}

function ipType(mode: IpMode) {
  if (mode === 'ENFORCE') return 'danger'
  if (mode === 'OBSERVE') return 'warning'
  return 'info'
}

async function load() {
  loading.value = true
  try {
    rows.value = (await platformApi.apps()) || []
  } catch (error) {
    notifyError(error, '加载接入凭据失败：')
  } finally {
    loading.value = false
  }
}

function openCreate() {
  Object.assign(createForm, {
    appId: '',
    tenantId: '',
    name: '',
    maxQps: 0,
    expiresAt: '',
    secret: randomSecret(),
    enabled: true
  })
  createVisible.value = true
}

async function create() {
  const appId = createForm.appId.trim()
  if (!appId) return ElMessage.warning('appId 不能为空')
  if (!/^[a-z0-9][a-z0-9-]{1,63}$/.test(appId)) {
    return ElMessage.warning('appId 只能用小写字母、数字、中划线，2–64 位')
  }
  if (!createForm.tenantId.trim()) return ElMessage.warning('租户 ID 不能为空')
  if (createForm.secret.trim().length < 16) return ElMessage.warning('密钥至少 16 位')
  creating.value = true
  try {
    await platformApi.createApp({
      appId,
      tenantId: createForm.tenantId.trim(),
      name: createForm.name.trim() || null,
      secret: createForm.secret.trim(),
      enabled: createForm.enabled,
      maxQps: createForm.maxQps || null,
      expiresAt: createForm.expiresAt || null
    })
    createVisible.value = false
    issued.appId = appId
    issued.secret = createForm.secret.trim()
    secretVisible.value = true
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    creating.value = false
  }
}

async function toggle(row: AppCredential) {
  const target = row.status === 'ENABLED' ? '停用' : '启用'
  try {
    await ElMessageBox.confirm(
      `${target} ${row.appId} 后，该应用的签名请求会立即被拒绝（最多有缓存 TTL 的延迟）。`,
      `${target}应用`,
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await platformApi.updateApp(row.appId, { enabled: row.status !== 'ENABLED' })
    await platformApi.invalidateApp(row.appId)
    ElMessage.success(`${target}成功`)
    await load()
  } catch (error) {
    notifyError(error)
  }
}

function openLimits(row: AppCredential) {
  limitsTarget.value = row
  limitsForm.maxQps = row.maxQps || 0
  limitsForm.expiresAt = row.expiresAt || ''
  limitsForm.clearExpiresAt = false
  limitsVisible.value = true
}

async function saveLimits() {
  if (!limitsTarget.value) return
  const body: Record<string, unknown> = { maxQps: limitsForm.maxQps || 0 }
  if (limitsForm.clearExpiresAt) {
    body.clearExpiresAt = true
  } else if (limitsForm.expiresAt) {
    body.expiresAt = new Date(limitsForm.expiresAt).toISOString()
  }
  saving.value = true
  try {
    await platformApi.updateApp(limitsTarget.value.appId, body)
    await platformApi.invalidateApp(limitsTarget.value.appId)
    limitsVisible.value = false
    ElMessage.success('已更新')
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

function openRotate(row: AppCredential) {
  rotateTarget.value = row
  rotateSecret.value = randomSecret()
  rotateVisible.value = true
}

async function confirmRotate() {
  if (!rotateTarget.value) return
  if (rotateSecret.value.trim().length < 16) return ElMessage.warning('密钥至少 16 位')
  saving.value = true
  try {
    await platformApi.updateApp(rotateTarget.value.appId, { secret: rotateSecret.value.trim() })
    await platformApi.invalidateApp(rotateTarget.value.appId)
    const target = rotateTarget.value
    rotateVisible.value = false
    issued.appId = target.appId
    issued.secret = rotateSecret.value.trim()
    secretVisible.value = true
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function forceOffIp(row: AppCredential) {
  try {
    await ElMessageBox.confirm(
      `将 ${row.appId} 的 IP 策略改为 OFF，保留已配置的 CIDR 规则。租户管理员失联或策略误配导致调用失败时使用。`,
      '强制关闭 IP 策略',
      { type: 'warning', confirmButtonText: '强制关闭' }
    )
  } catch {
    return
  }
  try {
    await platformApi.forceOffIp(row.appId)
    ElMessage.success('已强制关闭 IP 策略')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function remove(row: AppCredential) {
  try {
    await ElMessageBox.confirm(`将软删 ${row.appId}。删除后该应用无法再调用接口，历史调用日志仍可按 appId 追溯。`, '删除接入应用', {
      type: 'warning',
      confirmButtonText: '删除'
    })
  } catch {
    return
  }
  try {
    await platformApi.deleteApp(row.appId)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function invalidate(row: AppCredential) {
  try {
    await platformApi.invalidateApp(row.appId)
    ElMessage.success('本实例缓存已失效')
  } catch (error) {
    notifyError(error)
  }
}

async function copy(value: string) {
  try {
    await navigator.clipboard.writeText(value)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请手动选中')
  }
}

onMounted(load)
</script>

<style scoped>
.secret-row {
  display: flex;
  gap: 8px;
  width: 100%;
}
</style>
