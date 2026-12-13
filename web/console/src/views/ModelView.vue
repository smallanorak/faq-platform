<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { request } from '@/utils/request'

interface ModelView {
  id?: number
  source: 'PLATFORM' | 'CUSTOM'
  provider?: string
  baseUrl?: string
  model?: string
  keyMasked?: string
  enabled?: boolean
  lastCheckAt?: string
  lastCheckOk?: boolean
  lastCheckMsg?: string
  generateEnabled?: boolean
  customModelAllowed?: boolean
}

interface ProbeResult {
  ok: boolean
  latencyMs: number
  message: string
  status?: 'OK' | 'FAILED' | 'NOT_CONFIGURED'
}

interface ProbeLog {
  id: number
  source: 'PLATFORM' | 'CUSTOM'
  baseUrl?: string
  model?: string
  ok: boolean
  status: 'OK' | 'FAILED' | 'NOT_CONFIGURED'
  latencyMs: number
  message?: string
  createdAt: string
}

const current = ref<ModelView | null>(null)
const loading = ref(false)
const probing = ref(false)
const probeResult = ref<ProbeResult | null>(null)
const probeLogs = ref<ProbeLog[]>([])
const form = reactive({ source: 'PLATFORM', provider: 'OPENAI_COMPAT', baseUrl: '', model: '', apiKey: '' })

/** 套餐未开放自有模型时，切换来源即拦截，不让用户填完再在保存/探测处吃报错 */
const customAllowed = computed(() => current.value?.customModelAllowed !== false)

function onSourceChange(value: string | number | boolean | undefined) {
  if (value === 'CUSTOM' && !customAllowed.value) {
    ElMessage.warning('当前套餐不支持自有模型，请升级到专业版')
    form.source = 'PLATFORM'
  }
}

async function loadProbes() {
  try {
    probeLogs.value = await request<ProbeLog[]>({ url: '/model/probes', method: 'get', params: { limit: 10 } })
  } catch {
    probeLogs.value = []
  }
}

async function load() {
  loading.value = true
  try {
    current.value = await request<ModelView>({ url: '/model', method: 'get' })
    form.source = current.value.source
    form.baseUrl = current.value.baseUrl || ''
    form.model = current.value.model || ''
  } finally {
    loading.value = false
  }
  await loadProbes()
}

async function save() {
  if (form.source === 'CUSTOM' && !customAllowed.value) {
    ElMessage.warning('当前套餐不支持自有模型，请升级到专业版')
    return
  }
  await request({
    url: '/model',
    method: 'put',
    data: {
      source: form.source,
      provider: form.provider,
      baseUrl: form.source === 'CUSTOM' ? form.baseUrl : null,
      model: form.source === 'CUSTOM' ? form.model : null,
      apiKey: form.apiKey || null
    }
  })
  form.apiKey = ''
  ElMessage.success('已保存')
  probeResult.value = null
  await load()
}

function probeError(error: unknown) {
  const response = (error as { response?: { data?: { message?: string } } }).response
  if (response?.data?.message) return response.data.message
  return error instanceof Error ? error.message : '连接失败'
}

async function probe() {
  if (form.source === 'CUSTOM' && !customAllowed.value) {
    ElMessage.warning('当前套餐不支持自有模型，请升级到专业版')
    return
  }
  if (form.source === 'CUSTOM' && (!form.baseUrl.trim() || !form.model.trim())) {
    ElMessage.warning('请先填写 Base URL 与模型名')
    return
  }
  probing.value = true
  try {
    probeResult.value = await request<ProbeResult>({
      url: '/model/test',
      method: 'post',
      data: { source: form.source, provider: form.provider, baseUrl: form.baseUrl, model: form.model, apiKey: form.apiKey || null }
    })
  } catch (error) {
    probeResult.value = { ok: false, latencyMs: 0, message: probeError(error), status: 'FAILED' }
  } finally {
    probing.value = false
    await loadProbes()
  }
}

const latestProbe = computed(() => probeLogs.value[0] || null)

function probeStatusText(status: string) {
  if (status === 'OK') return '连接正常'
  if (status === 'NOT_CONFIGURED') return '配置缺项'
  return '连接失败'
}

function probeStatusType(status: string): 'success' | 'warning' | 'danger' {
  if (status === 'OK') return 'success'
  if (status === 'NOT_CONFIGURED') return 'warning'
  return 'danger'
}

function formatTime(value?: string) {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12: false })
}

const probeAlert = computed(() => {
  const result = probeResult.value
  if (!result) return { type: 'info' as const, title: '' }
  if (result.status === 'NOT_CONFIGURED') {
    return { type: 'info' as const, title: result.message }
  }
  return {
    type: (result.ok ? 'success' : 'error') as 'success' | 'error',
    title: `${result.message}（${result.latencyMs} ms）`
  }
})

onMounted(load)
</script>

<template>
  <div>
    <h2 class="page-title">模型设置</h2>
    <p class="page-sub">平台默认模型由平台统一配置；自有模型需套餐支持，Key 加密保存，查询时只显示掩码。</p>

    <el-row :gutter="18">
      <el-col :xs="24" :sm="14">
        <el-card v-loading="loading">
          <template #header><b>模型来源</b></template>
          <el-radio-group v-model="form.source" @change="onSourceChange">
            <el-radio-button value="PLATFORM">平台默认</el-radio-button>
            <el-radio-button value="CUSTOM">自有模型</el-radio-button>
          </el-radio-group>

          <el-alert
            v-if="!customAllowed"
            type="warning"
            :closable="false"
            show-icon
            style="margin-top: 12px"
            title="当前套餐未开放自有模型，切到自有模型会被拦回平台默认；升级到专业版后可用。"
          />

          <el-alert
            v-if="form.source === 'PLATFORM'"
            type="info"
            :closable="false"
            show-icon
            style="margin-top: 12px"
            title="平台默认模型是所有租户共享的通道：高峰期供应商并发受限时可能排队等待、延迟升高或返回 429；自有模型（专业版）使用独立配额。"
          />

          <el-form v-if="form.source === 'CUSTOM'" label-position="top" style="margin-top: 18px">
            <el-form-item label="Base URL（OpenAI 兼容，含 /v1）">
              <el-input v-model="form.baseUrl" placeholder="https://api.deepseek.com/v1" />
            </el-form-item>
            <el-form-item label="模型名">
              <el-input v-model="form.model" placeholder="deepseek-chat" />
            </el-form-item>
            <el-form-item :label="`API Key（已存：${current?.keyMasked || '无'}，留空表示沿用）`">
              <el-input v-model="form.apiKey" type="password" show-password placeholder="sk-..." />
            </el-form-item>
          </el-form>
          <el-alert
            v-if="customAllowed"
            type="info"
            :closable="false"
            show-icon
            title="平台默认模型由平台承担调用费用；切换到自有模型后 token 从你的套餐额度里扣。"
          />

          <div class="actions">
            <el-button :loading="probing" @click="probe">测试连接</el-button>
            <el-button type="primary" @click="save">保存</el-button>
          </div>

          <el-alert
            v-if="probeResult"
            :type="probeAlert.type"
            :title="probeAlert.title"
            :closable="false"
            style="margin-top: 14px"
          />
        </el-card>
      </el-col>

      <el-col :xs="24" :sm="10">
        <el-card>
          <template #header><b>当前状态</b></template>
          <el-descriptions :column="1" border>
            <el-descriptions-item label="来源">{{ current?.source === 'CUSTOM' ? '自有模型' : '平台默认' }}</el-descriptions-item>
            <el-descriptions-item label="Base URL">{{ current?.baseUrl || '未配置' }}</el-descriptions-item>
            <el-descriptions-item label="模型">{{ current?.model || '未配置' }}</el-descriptions-item>
            <el-descriptions-item label="Key">
              {{ current?.keyMasked || (current?.source === 'CUSTOM' ? '不适用' : '未配置') }}
            </el-descriptions-item>
            <el-descriptions-item v-if="current?.source !== 'CUSTOM'" label="生成链路">
              <el-tag :type="current?.generateEnabled ? 'success' : 'info'" size="small">
                {{ current?.generateEnabled ? '已接入生成' : 'FAQ 召回模式' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="最近探测">
              <el-tag v-if="latestProbe" :type="probeStatusType(latestProbe.status)" size="small">
                {{ probeStatusText(latestProbe.status) }}
              </el-tag>
              <span v-else>未探测</span>
            </el-descriptions-item>
          </el-descriptions>
          <p v-if="latestProbe?.message" class="msg">{{ latestProbe.message }}</p>
        </el-card>
      </el-col>
    </el-row>

    <el-card class="probe-card">
      <template #header>
        <div class="card-head">
          <b>测试记录</b>
          <span>最近 10 次；失败时按说明排查网络、Key、模型名</span>
        </div>
      </template>
      <el-table :data="probeLogs" size="small" empty-text="还没有测试记录，点「测试连接」后在这里看结果">
        <el-table-column label="时间" width="165">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="来源" width="100">
          <template #default="{ row }">{{ row.source === 'CUSTOM' ? '自有模型' : '平台默认' }}</template>
        </el-table-column>
        <el-table-column label="结果" width="110">
          <template #default="{ row }">
            <el-tag :type="probeStatusType(row.status)" size="small">{{ probeStatusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="90">
          <template #default="{ row }">{{ row.latencyMs }} ms</template>
        </el-table-column>
        <el-table-column label="目标" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <div>{{ row.model || '—' }}</div>
            <div class="target">{{ row.baseUrl || '' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="260" class-name="message-cell">
          <template #default="{ row }">{{ row.message || '—' }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<style scoped>
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 18px;
}
.msg {
  color: var(--faq-text-tertiary);
  font-size: 12px;
  margin-top: 10px;
}
.probe-card {
  margin-top: 18px;
}
.card-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.card-head span {
  color: var(--faq-text-tertiary);
  font-size: 12px;
}
.target {
  color: var(--faq-text-tertiary);
  font-size: 12px;
}
:deep(.message-cell .cell) {
  white-space: normal;
  word-break: break-all;
  line-height: 1.5;
}
</style>

