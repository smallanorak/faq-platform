<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>租户管理</h2>
        <p>开通租户、调整配额、启停与只读查看 FAQ。平台端不提供代客户修改内容入口，查看会写 PLATFORM_VIEW_FAQ 审计。</p>
        <p class="muted">来源区分外部与内部账套：自助注册由门户短信验证码注册写入，演示账套只读，平台开通与邀请开通在这里手工建。</p>
      </div>
      <div class="toolbar">
        <el-select v-model="sourceFilter" placeholder="全部来源" clearable style="width: 150px" @change="load">
          <el-option label="全部来源" value="" />
          <el-option v-for="item in sourceOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openCreate">开通租户</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><div class="v">{{ rows.length }}</div><div class="k">租户总数</div></div>
      <div class="kpi"><div class="v">{{ enabledCount }}</div><div class="k">启用中</div></div>
      <div class="kpi"><div class="v">{{ rows.length - enabledCount }}</div><div class="k">已停用</div></div>
      <div class="kpi"><div class="v">{{ selfCount }}</div><div class="k">自助注册</div></div>
    </div>

    <div class="card">
      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="还没有租户，点右上角开通"
      >
        <el-table-column prop="id" label="ID" width="190" class-name="mono" />
        <el-table-column prop="code" label="编码" width="140" class-name="mono" />
        <el-table-column prop="name" label="名称" min-width="160" />
        <el-table-column label="来源" width="110">
          <template #default="{ row }">
            <el-tag :type="sourceTagType(row.source)" effect="plain">{{ sourceLabel(row.source) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'" effect="light">
              {{ row.status === 'ENABLED' ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="maxFaq" label="FAQ 配额" width="110" />
        <el-table-column prop="maxQps" label="QPS" width="80" />
        <el-table-column label="每日 Token" width="110">
          <template #default="{ row }">{{ row.dailyTokenLimit > 0 ? row.dailyTokenLimit : '不限' }}</template>
        </el-table-column>
        <el-table-column label="到期" width="170">
          <template #default="{ row }">{{ row.expireAt ? formatTime(row.expireAt) : '永久' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="330" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openFaq(row)">看 FAQ</el-button>
            <el-button link @click="openQuota(row)">改配额</el-button>
            <el-button link :type="row.status === 'ENABLED' ? 'warning' : 'success'" @click="toggle(row)">
              {{ row.status === 'ENABLED' ? '停用' : '启用' }}
            </el-button>
            <el-button link @click="invalidate(row)">失效缓存</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="createVisible" title="开通租户" width="540px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="租户编码" required>
          <el-input v-model="createForm.code" placeholder="acme" />
          <div class="field-tip">全局唯一，创建后不可改；建议小写字母加中划线。</div>
        </el-form-item>
        <el-form-item label="租户名称" required>
          <el-input v-model="createForm.name" placeholder="ACME 集团" />
        </el-form-item>
        <el-form-item label="租户来源">
          <el-radio-group v-model="createForm.source">
            <el-radio value="PLATFORM">平台开通</el-radio>
            <el-radio value="INVITE">邀请开通</el-radio>
          </el-radio-group>
          <div class="field-tip">演示账套与自助注册租户由门户写入，这里不能手工指定。</div>
        </el-form-item>
        <div class="form-grid">
          <el-form-item label="FAQ 条数上限">
            <el-input-number v-model="createForm.maxFaq" :min="1" controls-position="right" />
          </el-form-item>
          <el-form-item label="QPS 上限">
            <el-input-number v-model="createForm.maxQps" :min="1" controls-position="right" />
          </el-form-item>
          <el-form-item label="每日生成 token 额度" class="span-2">
            <el-input-number v-model="createForm.dailyTokenLimit" :min="0" controls-position="right" />
            <div class="field-tip">0 表示不限；只约束模型生成，FAQ 直出不受影响。</div>
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="create">开通</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="quotaVisible" :title="`调整配额 · ${quotaTarget?.name || ''}`" width="520px">
      <el-form label-position="top">
        <div class="form-grid">
          <el-form-item label="FAQ 条数上限">
            <el-input-number v-model="quotaForm.maxFaq" :min="1" controls-position="right" />
            <div class="field-tip">只影响新增，不会删除已有 FAQ。</div>
          </el-form-item>
          <el-form-item label="QPS 上限">
            <el-input-number v-model="quotaForm.maxQps" :min="1" controls-position="right" />
            <div class="field-tip">保存后立即失效本实例缓存。</div>
          </el-form-item>
        </div>
        <el-form-item label="每日生成 token 额度">
          <el-input-number v-model="quotaForm.dailyTokenLimit" :min="0" controls-position="right" />
          <div class="field-tip">0 表示不限。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="quotaVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveQuota">保存</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="faqVisible" :title="`只读查看 · ${faqTenant?.name || ''}`" size="820px">
      <el-alert type="info" :closable="false" show-icon>
        只读视图：平台端只能看，不能改。每次查询都会写一条 PLATFORM_VIEW_FAQ 审计。
      </el-alert>
      <div class="toolbar" style="margin: 14px 0">
        <el-input v-model="faqKeyword" class="grow" placeholder="关键词（同时匹配问题与答案）" @keyup.enter="loadTenantFaq" />
        <el-button :loading="faqLoading" @click="loadTenantFaq">查询</el-button>
      </div>
      <div class="muted" style="margin-bottom: 10px">
        共 {{ faqTotal }} 条<template v-if="faqTotal > tenantFaq.length">，显示前 {{ tenantFaq.length }} 条</template>
      </div>
      <el-table v-loading="faqLoading" :data="tenantFaq" stripe empty-text="没有匹配的 FAQ">
        <el-table-column label="ID" width="90">
          <template #default="{ row }">#{{ row.id }}</template>
        </el-table-column>
        <el-table-column prop="question" label="问题" min-width="220" show-overflow-tooltip />
        <el-table-column prop="answer" label="答案" min-width="280" show-overflow-tooltip />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">{{ statusLabel(String(row.status)) }}</template>
        </el-table-column>
      </el-table>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { platformApi } from '@/api/platform'
import type { Tenant } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)

const rows = ref<Tenant[]>([])
const loading = ref(false)
const sourceFilter = ref('')
const sourceOptions = [
  { value: 'SELF', label: '自助注册' },
  { value: 'INVITE', label: '邀请开通' },
  { value: 'PLATFORM', label: '平台开通' },
  { value: 'DEMO', label: '演示账套' }
]
const createVisible = ref(false)
const creating = ref(false)
const createForm = reactive({ code: '', name: '', source: 'PLATFORM', maxFaq: 1000, maxQps: 20, dailyTokenLimit: 0 })

const quotaVisible = ref(false)
const quotaTarget = ref<Tenant | null>(null)
const quotaForm = reactive({ maxFaq: 1, maxQps: 1, dailyTokenLimit: 0 })
const saving = ref(false)

const faqVisible = ref(false)
const faqTenant = ref<Tenant | null>(null)
const faqKeyword = ref('')
const faqLoading = ref(false)
const tenantFaq = ref<Record<string, unknown>[]>([])
const faqTotal = ref(0)

const enabledCount = computed(() => rows.value.filter((row) => row.status === 'ENABLED').length)
const selfCount = computed(() => rows.value.filter((row) => row.source === 'SELF').length)

function sourceLabel(source?: string) {
  return sourceOptions.find((item) => item.value === source)?.label || source || '—'
}

function sourceTagType(source?: string) {
  if (source === 'SELF') return 'success'
  if (source === 'DEMO') return 'info'
  if (source === 'INVITE') return 'warning'
  return ''
}

function formatTime(value?: string | null) {
  if (!value) return '—'
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function statusLabel(status: string) {
  return { DRAFT: '草稿', PENDING: '待审', PUBLISHED: '已发布', OFFLINE: '已下线' }[status] || status
}

async function load() {
  loading.value = true
  try {
    rows.value = (await platformApi.tenants(sourceFilter.value || undefined)) || []
  } catch (error) {
    notifyError(error, '加载租户失败：')
  } finally {
    loading.value = false
  }
}

function openCreate() {
  createForm.code = ''
  createForm.name = ''
  createForm.source = 'PLATFORM'
  createForm.maxFaq = 1000
  createForm.maxQps = 20
  createForm.dailyTokenLimit = 0
  createVisible.value = true
}

async function create() {
  if (!createForm.code.trim()) return ElMessage.warning('租户编码不能为空')
  if (!createForm.name.trim()) return ElMessage.warning('租户名称不能为空')
  creating.value = true
  try {
    const created = await platformApi.createTenant({
      code: createForm.code.trim(),
      name: createForm.name.trim(),
      source: createForm.source,
      maxFaq: createForm.maxFaq,
      maxQps: createForm.maxQps,
      dailyTokenLimit: createForm.dailyTokenLimit
    })
    createVisible.value = false
    ElMessage.success(`已开通租户「${created.name}」`)
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    creating.value = false
  }
}

function openQuota(row: Tenant) {
  quotaTarget.value = row
  quotaForm.maxFaq = row.maxFaq
  quotaForm.maxQps = row.maxQps
  quotaForm.dailyTokenLimit = row.dailyTokenLimit || 0
  quotaVisible.value = true
}

async function saveQuota() {
  if (!quotaTarget.value) return
  saving.value = true
  try {
    await platformApi.updateQuota(quotaTarget.value.id, { ...quotaForm })
    quotaVisible.value = false
    ElMessage.success('配额已更新')
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function toggle(row: Tenant) {
  const next = row.status !== 'ENABLED'
  const verb = next ? '启用' : '停用'
  try {
    await ElMessageBox.confirm(
      `确认${verb}租户「${row.name || row.code}」？${next ? '' : '停用后该租户的签名请求会被直接拒绝。'}`,
      `确认${verb}`,
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await platformApi.setTenantEnabled(row.id, next)
    ElMessage.success(`已${verb}`)
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function invalidate(row: Tenant) {
  try {
    await platformApi.invalidateTenant(row.id)
    ElMessage.success('已失效本实例缓存；其他实例在 TTL 内仍是旧值')
  } catch (error) {
    notifyError(error)
  }
}

async function openFaq(row: Tenant) {
  faqTenant.value = row
  faqKeyword.value = ''
  tenantFaq.value = []
  faqTotal.value = 0
  faqVisible.value = true
  await loadTenantFaq()
}

async function loadTenantFaq() {
  if (!faqTenant.value) return
  faqLoading.value = true
  try {
    const result = await platformApi.tenantFaq(faqTenant.value.id, {
      page: 1,
      size: 50,
      keyword: faqKeyword.value.trim() || undefined
    })
    tenantFaq.value = result.records || []
    faqTotal.value = result.total || 0
  } catch (error) {
    notifyError(error, '查询失败：')
  } finally {
    faqLoading.value = false
  }
}

onMounted(load)
</script>
