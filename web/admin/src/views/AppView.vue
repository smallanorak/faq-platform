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
              <el-button link type="primary" @click="openIp(row)">IP 白名单</el-button>
              <el-button v-if="row.ipPolicyMode !== 'OFF'" link type="danger" @click="forceOffIp(row)">强制关闭 IP</el-button>
              <el-button link type="danger" @click="remove(row)">删除</el-button>
            </template>
            <el-button link @click="invalidate(row)">失效缓存</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="createVisible" title="签发接入凭据" width="560px" destroy-on-close class="create-dialog">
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
        <el-form-item label="签名密钥" required>
          <div class="secret-row">
            <el-input v-model="createForm.secret" />
            <el-button @click="createForm.secret = randomSecret()">换一个</el-button>
          </div>
          <div class="field-tip">至少 16 位，建议直接用生成的随机串。</div>
        </el-form-item>
        <el-divider content-position="left">IP 白名单（必填）</el-divider>
        <el-form-item label="访问策略">
          <el-radio-group v-model="createForm.ipMode">
            <el-radio-button label="ENFORCE">强制拦截</el-radio-button>
            <el-radio-button label="OBSERVE">仅观察</el-radio-button>
          </el-radio-group>
          <div class="field-tip">
            强制拦截：只有白名单内的来源能调用；仅观察：先只记录不拦截，便于灰度。创建后可在「IP 白名单」里随时修改。
          </div>
        </el-form-item>
        <el-form-item label="允许的来源" required>
          <div class="create-ip">
            <div v-for="(rule, index) in createForm.ipRules" :key="index" class="create-ip-row">
              <el-input v-model="rule.cidr" placeholder="203.0.113.0/24 或单个 IP" />
              <el-input v-model="rule.remark" placeholder="办公出口" />
              <el-button link type="danger" :disabled="createForm.ipRules.length <= 1" @click="removeCreateRule(index)">
                删
              </el-button>
            </div>
            <el-button link type="primary" @click="addCreateRule">+ 加一条</el-button>
            <div class="field-tip">
              至少填一条。不知道出口 IP 时，让业务方在服务器上执行 <span class="mono">GET /openapi/v1/ip-probe</span> 取 clientIp。
            </div>
          </div>
        </el-form-item>
        <el-collapse v-model="createAdvanced" class="advanced">
          <el-collapse-item title="高级设置（应用级 QPS / 到期时间 / 启用状态）" name="advanced">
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
            <el-form-item label="状态">
              <el-switch v-model="createForm.enabled" active-text="立即启用" />
            </el-form-item>
          </el-collapse-item>
        </el-collapse>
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

    <el-drawer v-model="ipVisible" :title="`IP 白名单 · ${ipTarget?.appId || ''}`" size="720px" destroy-on-close>
      <div v-loading="ipLoading">
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="给新租户签发凭据时顺手配好白名单，租户侧就不用再摸一遍；规则按应用生效，只影响服务端到服务端调用。"
        />
        <el-form label-position="top" style="margin-top: 16px">
          <el-form-item label="策略模式">
            <el-radio-group v-model="ipForm.mode">
              <el-radio-button value="OFF">关闭</el-radio-button>
              <el-radio-button value="OBSERVE">观察</el-radio-button>
              <el-radio-button value="ENFORCE">强制拦截</el-radio-button>
            </el-radio-group>
            <div class="field-tip">
              观察只记录本应拒绝的请求，不拦截；没有生效规则时不能开观察或强制拦截，避免把应用一刀切死。
            </div>
          </el-form-item>
        </el-form>
        <div class="ip-head">
          <b>允许的 CIDR</b>
          <el-button size="small" @click="addIpRule">添加规则</el-button>
        </div>
        <el-table :data="ipForm.rules" size="small" empty-text="还没有规则" style="margin-top: 10px">
          <el-table-column label="CIDR" min-width="170">
            <template #default="{ row }">
              <el-input v-model="row.cidr" placeholder="203.0.113.0/24 或单个 IP" />
            </template>
          </el-table-column>
          <el-table-column label="备注" min-width="130">
            <template #default="{ row }">
              <el-input v-model="row.remark" placeholder="办公出口" />
            </template>
          </el-table-column>
          <el-table-column label="到期时间" width="185">
            <template #default="{ row }">
              <el-date-picker
                v-model="row.expiresAt"
                type="datetime"
                placeholder="长期有效"
                clearable
                style="width: 100%"
              />
            </template>
          </el-table-column>
          <el-table-column label="启用" width="64">
            <template #default="{ row }"><el-switch v-model="row.enabled" /></template>
          </el-table-column>
          <el-table-column label="" width="46">
            <template #default="{ $index }">
              <el-button link type="danger" @click="ipForm.rules.splice($index, 1)">删</el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="field-tip" style="margin-top: 10px">
          不知道业务出口 IP 时，让租户在业务服务器上执行 <span class="mono">GET /openapi/v1/ip-probe</span>，
          响应里的 clientIp 就是实际来源。
        </p>
      </div>
      <template #footer>
        <el-button @click="ipVisible = false">关闭</el-button>
        <el-button type="primary" :loading="saving" @click="saveIp">保存</el-button>
      </template>
    </el-drawer>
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
const createAdvanced = ref<string[]>([])
interface CreateIpRule {
  cidr: string
  remark: string
}
const createForm = reactive({
  appId: '',
  tenantId: '',
  name: '',
  maxQps: 0,
  expiresAt: '' as string,
  secret: randomSecret(),
  enabled: true,
  ipMode: 'ENFORCE' as IpMode,
  ipRules: [{ cidr: '', remark: '' }] as CreateIpRule[]
})

function addCreateRule() {
  createForm.ipRules.push({ cidr: '', remark: '' })
}

function removeCreateRule(index: number) {
  createForm.ipRules.splice(index, 1)
}

const limitsVisible = ref(false)
const limitsTarget = ref<AppCredential | null>(null)
const limitsForm = reactive({ maxQps: 0, expiresAt: '' as string, clearExpiresAt: false })
const saving = ref(false)

const rotateVisible = ref(false)
const rotateTarget = ref<AppCredential | null>(null)
const rotateSecret = ref('')

const secretVisible = ref(false)
const issued = reactive({ appId: '', secret: '' })

interface IpRuleForm {
  cidr: string
  remark: string
  enabled: boolean
  expiresAt: string | null
}

const ipVisible = ref(false)
const ipLoading = ref(false)
const ipTarget = ref<AppCredential | null>(null)
const ipForm = reactive<{ mode: string; rules: IpRuleForm[] }>({ mode: 'OFF', rules: [] })

async function openIp(row: AppCredential) {
  ipTarget.value = row
  ipVisible.value = true
  ipLoading.value = true
  try {
    const policy = await platformApi.getIpPolicy(row.appId)
    ipForm.mode = policy.mode || 'OFF'
    ipForm.rules = (policy.rules || []).map((rule) => ({
      cidr: String(rule.cidr || ''),
      remark: String(rule.remark || ''),
      enabled: rule.enabled !== false,
      expiresAt: rule.expiresAt ? String(rule.expiresAt) : null
    }))
  } catch (error) {
    notifyError(error, '加载 IP 白名单失败：')
  } finally {
    ipLoading.value = false
  }
}

function addIpRule() {
  ipForm.rules.push({ cidr: '', remark: '', enabled: true, expiresAt: null })
}

function ipRuleEffective(rule: IpRuleForm) {
  if (!rule.cidr.trim() || !rule.enabled) return false
  return !rule.expiresAt || new Date(rule.expiresAt).getTime() > Date.now()
}

async function saveIp() {
  const rules = ipForm.rules
    .filter((rule) => rule.cidr.trim())
    .map((rule) => ({
      cidr: rule.cidr.trim(),
      remark: rule.remark.trim() || null,
      enabled: rule.enabled,
      expiresAt: rule.expiresAt || null
    }))
  if (new Set(rules.map((rule) => rule.cidr)).size !== rules.length) {
    ElMessage.warning('存在重复的 CIDR')
    return
  }
  if (ipForm.mode !== 'OFF' && !ipForm.rules.some(ipRuleEffective)) {
    ElMessage.warning('开启 IP 策略时至少需要一条已启用且未过期的 CIDR')
    return
  }
  saving.value = true
  try {
    await platformApi.saveIpPolicy(ipTarget.value?.appId || '', { mode: ipForm.mode, rules })
    ElMessage.success('IP 白名单已保存')
    ipVisible.value = false
    await load()
  } catch (error) {
    notifyError(error, '保存 IP 白名单失败：')
  } finally {
    saving.value = false
  }
}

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
    enabled: true,
    ipMode: 'ENFORCE' as IpMode,
    ipRules: [{ cidr: '', remark: '' }]
  })
  createAdvanced.value = []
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
  // 白名单必填：至少一条有效 CIDR，且不允许重复
  const ipRules = createForm.ipRules
    .filter((rule) => rule.cidr.trim())
    .map((rule) => ({ cidr: rule.cidr.trim(), remark: rule.remark.trim() || null, enabled: true, expiresAt: null }))
  if (!ipRules.length) return ElMessage.warning('请至少填写一条 IP 白名单（CIDR 或单个 IP）')
  if (new Set(ipRules.map((rule) => rule.cidr)).size !== ipRules.length) {
    return ElMessage.warning('存在重复的 CIDR')
  }
  creating.value = true
  try {
    await platformApi.createApp({
      appId,
      tenantId: createForm.tenantId.trim(),
      name: createForm.name.trim() || null,
      secret: createForm.secret.trim(),
      enabled: createForm.enabled,
      maxQps: createForm.maxQps || null,
      expiresAt: createForm.expiresAt || null,
      ipPolicyMode: createForm.ipMode,
      ipRules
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

<style>
/* 弹窗内容变长后把高度锁在视口内，正文滚动、底部按钮始终可见 */
.create-dialog {
  display: flex;
  flex-direction: column;
  max-height: calc(100vh - 48px);
  margin: 24px auto;
}
.create-dialog .el-dialog__body {
  overflow-y: auto;
  min-height: 0;
}
</style>

<style scoped>
.secret-row {
  display: flex;
  gap: 8px;
  width: 100%;
}
.ip-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.create-ip {
  width: 100%;
}
.create-ip-row {
  display: grid;
  grid-template-columns: 1.4fr 1fr auto;
  gap: 8px;
  margin-bottom: 8px;
}
.advanced {
  margin-top: 4px;
  border-top: none;
}
@media (max-width: 640px) {
  .create-ip-row {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .create-ip-row > :last-child {
    align-self: flex-end;
  }
}
</style>

