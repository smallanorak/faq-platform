<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { request } from '@/utils/request'
import { appSourceLabel, appStatusLabel } from '@/utils/labels'
import { useMediaQuery } from '@/composables/useMediaQuery'

interface AppItem {
  appId: string
  name: string
  status: string
  secretMasked: string
  source: string
  maxQps: number
  expiresAt?: string
  createdAt?: string
  lastUsedAt?: string
  remark?: string
  ipPolicyMode?: string
}

interface IpRule {
  id?: number
  cidr: string
  remark: string
  enabled: boolean
  expiresAt?: string | Date | null
}

interface IpPolicy {
  appId: string
  mode: string
  source: string
  rules: IpRule[]
}

const apps = ref<AppItem[]>([])
const loading = ref(false)
const isMobile = useMediaQuery('(max-width: 768px)')
const createVisible = ref(false)
interface CreateIpRule {
  cidr: string
  remark: string
}
const createForm = reactive({
  name: '',
  remark: '',
  ipPolicyMode: 'ENFORCE',
  ipRules: [{ cidr: '', remark: '' }] as CreateIpRule[]
})
const createFormRef = ref<FormInstance>()
const createProbe = ref<string[]>([])
const createRules: FormRules = {
  name: [
    { required: true, message: '请填写应用名称', trigger: 'blur' },
    { min: 2, max: 64, message: '名称 2-64 个字符', trigger: 'blur' }
  ]
}

function addCreateRule() {
  createForm.ipRules.push({ cidr: '', remark: '' })
}

function removeCreateRule(index: number) {
  if (createForm.ipRules.length <= 1) return
  createForm.ipRules.splice(index, 1)
}
const secretVisible = ref(false)
const issued = reactive({ appId: '', secret: '' })
const policyVisible = ref(false)
const policyLoading = ref(false)
const policyApp = ref<AppItem | null>(null)
const policy = reactive<IpPolicy>({ appId: '', mode: 'OFF', source: 'DB', rules: [] })

async function load() {
  loading.value = true
  try {
    apps.value = await request<AppItem[]>({ url: '/apps', method: 'get' })
  } finally {
    loading.value = false
  }
}

function openCreate() {
  createForm.name = ''
  createForm.remark = ''
  createForm.ipPolicyMode = 'ENFORCE'
  createForm.ipRules = [{ cidr: '', remark: '' }]
  createProbe.value = []
  createVisible.value = true
  createFormRef.value?.clearValidate()
}

async function createApp() {
  const valid = await createFormRef.value?.validate().catch(() => false)
  if (!valid) return
  const ipRules = createForm.ipRules
    .filter((rule) => rule.cidr.trim())
    .map((rule) => ({ cidr: rule.cidr.trim(), remark: rule.remark.trim() || null, enabled: true, expiresAt: null }))
  if (!ipRules.length) {
    ElMessage.warning('请至少填写一条 IP 白名单（CIDR 或单个 IP）')
    return
  }
  if (new Set(ipRules.map((rule) => rule.cidr)).size !== ipRules.length) {
    ElMessage.warning('存在重复的 CIDR')
    return
  }
  if (ipRules.some((rule) => rule.cidr === '0.0.0.0/0' || rule.cidr === '::/0')) {
    ElMessage.warning('/0 表示放行全部地址，不能作为白名单规则')
    return
  }
  const result = await request<{ app: AppItem; secret: string }>({
    url: '/apps',
    method: 'post',
    data: {
      name: createForm.name,
      remark: createForm.remark,
      ipPolicyMode: createForm.ipPolicyMode,
      ipRules
    }
  })
  createVisible.value = false
  createForm.name = ''
  createForm.remark = ''
  createForm.ipRules = [{ cidr: '', remark: '' }]
  issued.appId = result.app.appId
  issued.secret = result.secret
  secretVisible.value = true
  await load()
}

async function rotate(app: AppItem) {
  await ElMessageBox.confirm(`轮换后旧密钥立即失效，确认轮换「${app.name}」？`, '轮换密钥', { type: 'warning' })
  const result = await request<{ app: AppItem; secret: string }>({
    url: `/apps/${app.appId}/rotate`,
    method: 'post'
  })
  issued.appId = result.app.appId
  issued.secret = result.secret
  secretVisible.value = true
  await load()
}

async function toggle(app: AppItem) {
  const enabled = app.status !== 'ENABLED'
  await request({ url: `/apps/${app.appId}`, method: 'put', data: { enabled } })
  ElMessage.success(enabled ? '已启用' : '已停用')
  await load()
}

async function remove(app: AppItem) {
  await ElMessageBox.confirm(`删除「${app.name}」后不可恢复，历史调用日志仍保留。`, '删除凭据', { type: 'warning' })
  await request({ url: `/apps/${app.appId}`, method: 'delete' })
  ElMessage.success('已删除')
  await load()
}

async function openPolicy(app: AppItem) {
  policyApp.value = app
  policyVisible.value = true
  policyLoading.value = true
  try {
    const result = await request<IpPolicy>({ url: `/apps/${app.appId}/ip-policy`, method: 'get' })
    policy.appId = result.appId
    policy.mode = result.mode || 'OFF'
    policy.source = result.source || 'DB'
    policy.rules = (result.rules || []).map((rule) => ({
      ...rule,
      remark: rule.remark || '',
      enabled: rule.enabled !== false,
      expiresAt: rule.expiresAt ? new Date(rule.expiresAt) : null
    }))
  } finally {
    policyLoading.value = false
  }
}

function addRule() {
  policy.rules.push({ cidr: '', remark: '', enabled: true })
}

function removeRule(index: number) {
  policy.rules.splice(index, 1)
}

function isExpired(rule: IpRule) {
  return !!rule.expiresAt && new Date(rule.expiresAt).getTime() <= Date.now()
}

function hasEffectiveRule() {
  return policy.rules.some((rule) => rule.cidr.trim() && rule.enabled && !isExpired(rule))
}

function isBroadIpv6(cidr: string) {
  const [address, prefix] = cidr.trim().split('/')
  return address.includes(':') && Number(prefix) > 0 && Number(prefix) < 64
}

function savePolicy() {
  const rules = policy.rules
    .filter((rule) => rule.cidr.trim())
    .map((rule) => ({
      cidr: rule.cidr.trim(),
      remark: rule.remark?.trim() || null,
      enabled: rule.enabled,
      expiresAt: rule.expiresAt || null
    }))
  if (rules.length > 50) {
    ElMessage.warning('单个应用最多 50 条 CIDR 规则')
    return
  }
  const cidrs = rules.map((rule) => rule.cidr)
  if (new Set(cidrs).size !== cidrs.length) {
    ElMessage.warning('存在重复的 CIDR')
    return
  }
  if (rules.some((rule) => rule.cidr === '0.0.0.0/0' || rule.cidr === '::/0')) {
    ElMessage.warning('/0 表示放行全部地址，不能作为白名单规则')
    return
  }
  if (policy.mode !== 'OFF' && !hasEffectiveRule()) {
    ElMessage.warning('启用 IP 策略时至少需要一条已启用且未过期的 CIDR')
    return
  }
  return request({
    url: `/apps/${policy.appId}/ip-policy`,
    method: 'put',
    data: { mode: policy.mode, rules }
  }).then(async () => {
    ElMessage.success('IP 策略已保存')
    policyVisible.value = false
    await load()
  })
}

function policyTag(mode?: string) {
  if (mode === 'ENFORCE') return { type: 'success' as const, label: '强制拦截' }
  if (mode === 'OBSERVE') return { type: 'warning' as const, label: '观察' }
  return { type: 'info' as const, label: '关闭' }
}

function probeSample(appId: string) {
  return `# 在业务服务器上执行，拿到真实出口 IP
curl 'https://your-host/openapi/v1/ip-probe' \\
  -H 'X-App-Id: ${appId}' \\
  -H 'X-Timestamp: $(date +%s)' \\
  -H 'X-Nonce: $(uuidgen)' \\
  -H 'X-Signature: <HMAC-SHA256>'`
}

async function copy(text: string) {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      fallbackCopy(text)
    }
    ElMessage.success('已复制')
  } catch {
    try {
      fallbackCopy(text)
      ElMessage.success('已复制')
    } catch {
      ElMessage.error('复制失败，请手动选中文本复制')
    }
  }
}

function fallbackCopy(text: string) {
  const area = document.createElement('textarea')
  area.value = text
  area.setAttribute('readonly', '')
  area.style.position = 'fixed'
  area.style.opacity = '0'
  document.body.appendChild(area)
  area.select()
  const ok = document.execCommand('copy')
  document.body.removeChild(area)
  if (!ok) throw new Error('copy failed')
}

function curlSample(appId: string) {
  return `curl -X POST https://your-host/openapi/v1/qa/ask \\
  -H 'Content-Type: application/json' \\
  -H 'X-App-Id: ${appId}' \\
  -H 'X-Timestamp: $(date +%s)' \\
  -H 'X-Nonce: $(uuidgen)' \\
  -H 'X-Signature: <HMAC-SHA256>' \\
  -d '{"question":"怎么退款？"}'`
}

onMounted(load)
</script>

<template>
  <div>
    <h2 class="page-title">接入管理</h2>
    <p class="page-sub">凭据密钥只展示一次；签名规则见「接入文档」，密钥默认掩码。</p>

    <el-card>
      <template #header>
        <div class="card-head">
          <b>接入凭据</b>
          <el-button type="primary" @click="openCreate">申请凭据</el-button>
        </div>
      </template>
      <el-table v-if="!isMobile" v-loading="loading" :data="apps" empty-text="还没有凭据，先申请一个">
        <el-table-column prop="appId" label="App ID" min-width="180">
          <template #default="{ row }"><span class="mono">{{ row.appId }}</span></template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="120" />
        <el-table-column prop="secretMasked" label="密钥" min-width="140">
          <template #default="{ row }"><span class="mono">{{ row.secretMasked }}</span></template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'" size="small">
              {{ appStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="100">
          <template #default="{ row }">{{ appSourceLabel(row.source) }}</template>
        </el-table-column>
        <el-table-column label="网络访问" width="110">
          <template #default="{ row }">
            <el-tag :type="policyTag(row.ipPolicyMode).type" size="small">{{ policyTag(row.ipPolicyMode).label }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最近使用" min-width="150">
          <template #default="{ row }">{{ row.lastUsedAt ? new Date(row.lastUsedAt).toLocaleString() : '未使用' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="310" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openPolicy(row)">网络访问</el-button>
            <el-button link type="primary" @click="rotate(row)">轮换</el-button>
            <el-button link @click="toggle(row)">{{ row.status === 'ENABLED' ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="isMobile" v-loading="loading" class="mobile-cards">
        <div v-for="row in apps" :key="row.appId" class="mobile-card">
          <div class="mobile-card-top">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'" size="small">
              {{ appStatusLabel(row.status) }}
            </el-tag>
            <el-tag :type="policyTag(row.ipPolicyMode).type" size="small" effect="plain">
              {{ policyTag(row.ipPolicyMode).label }}
            </el-tag>
          </div>
          <div class="mobile-card-title">{{ row.name }}</div>
          <div class="mobile-card-meta mono">{{ row.appId }}</div>
          <div class="mobile-card-text mono">{{ row.secretMasked }}</div>
          <div class="mobile-card-meta">
            {{ appSourceLabel(row.source) }} · {{ row.lastUsedAt ? new Date(row.lastUsedAt).toLocaleString() : '未使用' }}
          </div>
          <div class="mobile-card-actions">
            <el-button link type="primary" @click="openPolicy(row)">网络访问</el-button>
            <el-button link type="primary" @click="rotate(row)">轮换</el-button>
            <el-button link @click="toggle(row)">{{ row.status === 'ENABLED' ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </div>
        </div>
        <el-empty v-if="!loading && !apps.length" description="还没有凭据，先申请一个" :image-size="60" />
      </div>
    </el-card>

    <el-card v-if="apps.length" style="margin-top: 18px">
      <template #header><b>调用示例</b></template>
      <pre class="code">{{ curlSample(apps[0].appId) }}</pre>
    </el-card>

    <el-drawer v-model="policyVisible" :title="`网络访问 · ${policyApp?.name || policy.appId}`" size="760px">
      <div v-loading="policyLoading">
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="白名单按应用生效，只影响服务端到服务端调用，不影响员工登录控制台。"
        />
        <el-alert
          v-if="policy.source === 'CONFIG'"
          type="warning"
          :closable="false"
          show-icon
          style="margin-top: 10px"
          title="该应用由配置文件管理，策略只读，请修改 faq.openapi.apps。"
        />
        <el-alert
          v-if="policy.mode === 'ENFORCE' && !hasEffectiveRule()"
          type="error"
          :closable="false"
          show-icon
          style="margin-top: 10px"
          title="强制拦截但没有已启用且未过期的规则时，该应用的所有开放接口调用都会被拒绝。"
        />
        <el-alert
          v-if="policy.mode === 'ENFORCE'"
          type="warning"
          :closable="false"
          show-icon
          style="margin-top: 10px"
          title="切换强制拦截前，建议先用观察模式运行至少 24 小时，确认没有漏配的业务出口 IP。"
        />
        <el-alert
          v-if="policy.rules.some((rule) => isBroadIpv6(rule.cidr))"
          type="warning"
          :closable="false"
          show-icon
          style="margin-top: 10px"
          title="存在前缀小于 /64 的 IPv6 规则，地址范围较大，请确认不是误配。"
        />
        <el-form label-position="top" style="margin-top: 16px">
          <el-form-item label="策略模式">
            <el-radio-group v-model="policy.mode" :disabled="policy.source === 'CONFIG'">
              <el-radio-button value="OFF">关闭</el-radio-button>
              <el-radio-button value="OBSERVE">观察</el-radio-button>
              <el-radio-button value="ENFORCE">强制拦截</el-radio-button>
            </el-radio-group>
            <div class="hint">观察模式只记录本应拒绝的请求，不拦截；确认日志无误后再切强制拦截。</div>
          </el-form-item>
        </el-form>

        <div class="card-head">
          <b>允许的 CIDR</b>
          <el-button v-if="policy.source !== 'CONFIG'" size="small" @click="addRule">添加规则</el-button>
        </div>
        <el-table :data="policy.rules" size="small" empty-text="还没有规则" style="margin-top: 10px">
          <el-table-column label="CIDR" min-width="160">
            <template #default="{ row }">
              <el-input v-model="row.cidr" :disabled="policy.source === 'CONFIG'" placeholder="203.0.113.0/24" />
            </template>
          </el-table-column>
          <el-table-column label="备注" min-width="130">
            <template #default="{ row }">
              <el-input v-model="row.remark" :disabled="policy.source === 'CONFIG'" placeholder="办公出口" />
            </template>
          </el-table-column>
          <el-table-column label="到期时间" width="190">
            <template #default="{ row }">
              <el-date-picker
                v-model="row.expiresAt"
                type="datetime"
                placeholder="长期有效"
                :disabled="policy.source === 'CONFIG'"
                clearable
                style="width: 100%"
              />
            </template>
          </el-table-column>
          <el-table-column label="启用" width="70">
            <template #default="{ row }">
              <el-switch v-model="row.enabled" :disabled="policy.source === 'CONFIG'" />
            </template>
          </el-table-column>
          <el-table-column v-if="policy.source !== 'CONFIG'" label="" width="50">
            <template #default="{ $index }">
              <el-button link type="danger" @click="removeRule($index)">删</el-button>
            </template>
          </el-table-column>
        </el-table>

        <el-alert
          type="info"
          :closable="false"
          style="margin-top: 16px"
          title="不知道业务服务器出口 IP？在业务服务器上执行探测命令，响应里的 clientIp 就是实际来源。"
        />
        <pre class="code">{{ probeSample(policy.appId) }}</pre>
      </div>
      <template #footer>
        <el-button @click="policyVisible = false">关闭</el-button>
        <el-button v-if="policy.source !== 'CONFIG'" type="primary" @click="savePolicy">保存</el-button>
      </template>
    </el-drawer>

    <el-dialog v-model="createVisible" title="申请接入凭据" width="520px" class="create-dialog">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-position="top">
        <el-form-item label="应用名称" prop="name">
          <el-input v-model="createForm.name" maxlength="64" placeholder="例如：官网客服" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="createForm.remark" maxlength="255" type="textarea" :rows="2" placeholder="用途、联系人" />
        </el-form-item>
        <el-form-item label="访问策略">
          <el-radio-group v-model="createForm.ipPolicyMode">
            <el-radio-button label="ENFORCE">强制拦截</el-radio-button>
            <el-radio-button label="OBSERVE">仅观察</el-radio-button>
          </el-radio-group>
          <div class="hint">强制拦截只放行白名单来源；仅观察先记录不拦截。创建后仍可在「网络访问」里修改。</div>
        </el-form-item>
        <el-form-item label="IP 白名单（必填）">
          <div class="create-ip">
            <div v-for="(rule, index) in createForm.ipRules" :key="index" class="create-ip-row">
              <el-input v-model="rule.cidr" placeholder="203.0.113.0/24 或单个 IP" />
              <el-input v-model="rule.remark" placeholder="办公出口" />
              <el-button link type="danger" :disabled="createForm.ipRules.length <= 1" @click="removeCreateRule(index)">
                删
              </el-button>
            </div>
            <el-button link type="primary" @click="addCreateRule">+ 加一条</el-button>
            <div class="hint">至少一条。不知道出口 IP 时，展开下面的探测命令在业务服务器上执行，响应里的 clientIp 就是实际来源。</div>
          </div>
        </el-form-item>
        <el-collapse v-model="createProbe" class="advanced">
          <el-collapse-item title="不知道业务服务器出口 IP？" name="probe">
            <pre class="code">{{ probeSample('创建后填入实际 appId') }}</pre>
          </el-collapse-item>
        </el-collapse>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" @click="createApp">申请</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="secretVisible" title="请立即保存密钥" width="560px">
      <el-alert type="warning" :closable="false" show-icon title="密钥只显示这一次，关闭后无法再次查看。" />
      <div class="secret-block">
        <div>
          <span class="label">App ID</span>
          <div class="mono">{{ issued.appId }}</div>
        </div>
        <div style="margin-top: 14px">
          <span class="label">Secret</span>
          <div class="mono secret">{{ issued.secret }}</div>
        </div>
      </div>
      <template #footer>
        <el-button @click="copy(issued.appId)">复制 App ID</el-button>
        <el-button type="primary" @click="copy(issued.secret)">复制 Secret</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style>
/* 表单带白名单后会超出小屏视口，锁高度让正文滚动、底部按钮常驻 */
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
.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.code {
  background: var(--faq-sidebar-bg);
  color: var(--faq-sidebar-text);
  padding: 16px;
  border-radius: 8px;
  overflow: auto;
  font-size: 12px;
}
.secret-block {
  margin-top: 16px;
}
.label {
  color: var(--faq-text-tertiary);
  font-size: 12px;
}
.hint {
  color: var(--faq-text-tertiary);
  font-size: 12px;
  line-height: 1.5;
  margin-top: 6px;
}
.secret {
  margin-top: 6px;
  padding: 10px 12px;
  background: var(--faq-bg-fill);
  border-radius: 8px;
  word-break: break-all;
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



