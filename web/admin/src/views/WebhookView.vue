<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>WebHook</h2>
        <p>FAQ 与反馈事件推送到租户回调地址。密钥用 HMAC-SHA256 签名，测试投递与投递记录都保留可追溯结果。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openEditor()">新建订阅</el-button>
      </div>
    </div>

    <div class="card">
      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="还没有订阅，点右上角新建"
      >
        <el-table-column prop="id" label="ID" width="76" />
        <el-table-column prop="url" label="回调地址" min-width="280" show-overflow-tooltip />
        <el-table-column label="事件" width="200">
          <template #default="{ row }">{{ row.events === '*' ? '全部' : row.events }}</template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" effect="light">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="secretMasked" label="密钥" width="140" class-name="mono" />
        <el-table-column prop="remark" label="备注" min-width="140" show-overflow-tooltip />
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="260" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :loading="testingId === row.id" @click="test(row)">测试</el-button>
            <el-button link @click="openEditor(row)">编辑</el-button>
            <el-button link @click="openDeliveries(row)">投递记录</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="editorVisible" :title="editingId ? `编辑订阅 #${editingId}` : '新建 WebHook 订阅'" width="600px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="回调地址" required>
          <el-input v-model="form.url" placeholder="https://example.com/faq-hook" />
        </el-form-item>
        <el-form-item :label="editingId ? '签名密钥（留空不修改）' : '签名密钥'">
          <div class="secret-row">
            <el-input v-model="form.secret" placeholder="16–128 位，对方用它重算 HMAC-SHA256" />
            <el-button @click="form.secret = randomSecret()">换一个</el-button>
          </div>
        </el-form-item>
        <el-form-item label="订阅事件" required>
          <el-checkbox v-model="form.allEvents">全部（*）</el-checkbox>
          <el-checkbox-group v-model="form.events" :disabled="form.allEvents" class="event-grid">
            <el-checkbox v-for="event in events" :key="event" :value="event">{{ event }}</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="form.enabled" active-text="启用" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" maxlength="200" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="deliveriesVisible" :title="`投递记录 · 订阅 #${deliveriesHookId}`" size="900px">
      <div class="toolbar" style="margin-bottom: 12px">
        <el-select v-model="deliveryStatus" placeholder="全部状态" clearable style="width: 180px" @change="loadDeliveries(1)">
          <el-option label="待投递 / 重试中" value="PENDING" />
          <el-option label="成功" value="SUCCESS" />
          <el-option label="最终失败" value="FAILED" />
        </el-select>
        <span class="muted">重试时 X-FAQ-Delivery 不变，可按它做幂等。</span>
      </div>
      <el-table v-loading="deliveriesLoading" :data="deliveries" stripe empty-text="还没有投递记录">
        <el-table-column prop="id" label="ID" width="76" />
        <el-table-column prop="eventType" label="事件" width="170" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="deliveryType(row.status)" effect="light">{{ deliveryLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="attempts" label="尝试" width="72" />
        <el-table-column label="响应码" width="90">
          <template #default="{ row }">{{ row.responseCode ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="lastError" label="失败原因" min-width="200" show-overflow-tooltip />
        <el-table-column label="入队时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="成功时间" width="170">
          <template #default="{ row }">{{ formatTime(row.deliveredAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button v-if="row.status !== 'SUCCESS'" link type="primary" @click="retry(row)">重投</el-button>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <span class="muted">共 {{ deliveriesTotal }} 条</span>
        <el-pagination
          v-model:current-page="deliveryPage"
          :page-size="10"
          :total="deliveriesTotal"
          layout="prev, pager, next"
          @current-change="loadDeliveries"
        />
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { Delivery, Webhook } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)

const events = [
  'faq.created',
  'faq.updated',
  'faq.published',
  'faq.offline',
  'faq.deleted',
  'feedback.negative',
  'feedback.positive'
]

const rows = ref<Webhook[]>([])
const loading = ref(false)
const editorVisible = ref(false)
const editingId = ref<number | null>(null)
const saving = ref(false)
const testingId = ref<number | null>(null)
const form = reactive({
  url: '',
  secret: '',
  allEvents: true,
  events: [] as string[],
  enabled: true,
  remark: ''
})

const deliveriesVisible = ref(false)
const deliveriesHookId = ref(0)
const deliveriesLoading = ref(false)
const deliveries = ref<Delivery[]>([])
const deliveriesTotal = ref(0)
const deliveryPage = ref(1)
const deliveryStatus = ref('')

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

function deliveryType(status: string) {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  return 'warning'
}

function deliveryLabel(status: string) {
  if (status === 'SUCCESS') return '成功'
  if (status === 'FAILED') return '失败'
  return '待投递'
}

async function load() {
  loading.value = true
  try {
    rows.value = (await tenantApi.webhooks()) || []
  } catch (error) {
    notifyError(error, '加载 WebHook 失败：')
  } finally {
    loading.value = false
  }
}

function openEditor(row?: Webhook) {
  editingId.value = row?.id || null
  form.url = row?.url || ''
  form.secret = row ? '' : randomSecret()
  form.allEvents = !row || row.events === '*'
  form.events = row && row.events !== '*' ? row.events.split(',').filter(Boolean) : []
  form.enabled = row ? row.enabled : true
  form.remark = row?.remark || ''
  editorVisible.value = true
}

async function save() {
  if (!form.url.trim()) return ElMessage.warning('回调地址不能为空')
  if (!/^https?:\/\//i.test(form.url.trim())) return ElMessage.warning('回调地址只支持 http/https')
  const eventValue = form.allEvents ? '*' : form.events.join(',')
  if (!eventValue) return ElMessage.warning('至少选一个事件')
  const payload: Record<string, unknown> = {
    url: form.url.trim(),
    events: eventValue,
    enabled: form.enabled,
    remark: form.remark.trim()
  }
  if (form.secret.trim()) payload.secret = form.secret.trim()
  saving.value = true
  try {
    if (editingId.value) {
      await tenantApi.updateWebhook(editingId.value, payload)
      ElMessage.success('已保存')
    } else {
      await tenantApi.createWebhook(payload)
      ElMessage.success('已创建')
    }
    editorVisible.value = false
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function test(row: Webhook) {
  testingId.value = row.id
  try {
    const result = await tenantApi.testWebhook(row.id)
    if (result.ok) {
      ElMessage.success(`投递成功：HTTP ${result.responseCode}，耗时 ${result.costMs}ms`)
    } else {
      ElMessage.error(`投递失败：${result.error || `HTTP ${result.responseCode}`}`)
    }
  } catch (error) {
    notifyError(error, '测试投递失败：')
  } finally {
    testingId.value = null
  }
}

async function remove(row: Webhook) {
  try {
    await ElMessageBox.confirm(`删除后不再向 ${row.url} 推送事件，历史投递记录保留。`, '删除订阅', {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await tenantApi.deleteWebhook(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function openDeliveries(row: Webhook) {
  deliveriesHookId.value = row.id
  deliveryStatus.value = ''
  deliveriesVisible.value = true
  await loadDeliveries(1)
}

async function loadDeliveries(page: number) {
  deliveryPage.value = page
  deliveriesLoading.value = true
  try {
    const result = await tenantApi.deliveries(deliveriesHookId.value, page, 10, deliveryStatus.value || undefined)
    deliveries.value = result.records || []
    deliveriesTotal.value = result.total || 0
  } catch (error) {
    notifyError(error, '加载投递记录失败：')
  } finally {
    deliveriesLoading.value = false
  }
}

async function retry(row: Delivery) {
  try {
    await tenantApi.retryDelivery(deliveriesHookId.value, row.id)
    ElMessage.success('已重新入队，最多 15 秒后投递')
    await loadDeliveries(deliveryPage.value)
  } catch (error) {
    notifyError(error)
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

.event-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 18px;
  margin-top: 8px;
  width: 100%;
}
</style>
