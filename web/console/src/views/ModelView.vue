<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { request } from '@/utils/request'

type Source = 'PLATFORM' | 'STABLE' | 'CUSTOM'

interface ModelView {
  id?: number
  source: Source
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
  modelTier?: 'BASIC' | 'STABLE' | 'CUSTOM'
  stableModelAllowed?: boolean
}

interface ProbeResult {
  ok: boolean
  latencyMs: number
  message: string
  status?: 'OK' | 'FAILED' | 'NOT_CONFIGURED'
}

interface ProbeLog {
  id: number
  source: Source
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
const form = reactive({ source: 'PLATFORM' as Source, provider: 'OPENAI_COMPAT', baseUrl: '', model: '', apiKey: '' })

/** 套餐是否开放稳定档 / 自有模型；未开放时在切换处就拦回，不让人填完再吃报错 */
const stableAllowed = computed(() => current.value?.stableModelAllowed !== false)
const customAllowed = computed(() => current.value?.customModelAllowed !== false)

function sourceAllowed(source: Source) {
  if (source === 'STABLE') return stableAllowed.value
  if (source === 'CUSTOM') return customAllowed.value
  return true
}

function onSourceChange(value: string | number | boolean | undefined) {
  const next = value as Source
  if (sourceAllowed(next)) return
  ElMessage.warning(next === 'STABLE' ? '当前套餐未开放平台稳定档，请升级套餐' : '当前套餐未开放自有模型，请升级套餐')
  form.source = 'PLATFORM'
}

const sourceLabel = (source?: Source) => {
  if (source === 'STABLE') return '平台稳定'
  if (source === 'CUSTOM') return '自有模型'
  return '平台保底'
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
  if (!sourceAllowed(form.source)) {
    ElMessage.warning('当前套餐未开放该档位，请升级套餐')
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
  if (!sourceAllowed(form.source)) {
    ElMessage.warning('当前套餐未开放该档位，请升级套餐')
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

/** 三档的计费差异写在一处，避免用户切档后才发现额度扣得更快 */
const tierCards = [
  {
    key: 'PLATFORM',
    title: '平台保底',
    tag: '默认',
    desc: '共享通道，按套餐额度 1:1 计 token；高峰期可能排队。'
  },
  {
    key: 'STABLE',
    title: '平台稳定',
    tag: 'token ×2',
    desc: '独立通道优先调度，token 按 2 倍计入套餐额度，单价不变。'
  },
  {
    key: 'CUSTOM',
    title: '自有模型',
    tag: 'token 不计费',
    desc: '填自己的 Base URL 与 Key，token 只统计不扣额度，调用次数照常计。'
  }
] as const

onMounted(load)
</script>

<template>
  <div>
    <h2 class="page-title">模型设置</h2>
    <p class="page-sub">三选一：平台保底 / 平台稳定 / 自有模型。自有模型的 Key 加密保存，查询只回掩码。</p>

    <el-row :gutter="18">
      <el-col :xs="24" :sm="14">
        <el-card v-loading="loading">
          <template #header><b>模型通道</b></template>
          <el-radio-group v-model="form.source" @change="onSourceChange">
            <el-radio-button value="PLATFORM">平台保底</el-radio-button>
            <el-radio-button value="STABLE" :disabled="!stableAllowed">平台稳定</el-radio-button>
            <el-radio-button value="CUSTOM" :disabled="!customAllowed">自有模型</el-radio-button>
          </el-radio-group>

          <div class="tier-grid">
            <div
              v-for="card in tierCards"
              :key="card.key"
              class="tier"
              :class="{ active: form.source === card.key, disabled: !sourceAllowed(card.key) }"
            >
              <div class="tier-head">
                <b>{{ card.title }}</b>
                <el-tag size="small" effect="plain">{{ card.tag }}</el-tag>
              </div>
              <p>{{ card.desc }}</p>
            </div>
          </div>

          <el-alert
            v-if="!stableAllowed || !customAllowed"
            type="warning"
            :closable="false"
            show-icon
            style="margin-top: 4px"
            :title="`当前套餐未开放：${!stableAllowed ? '平台稳定档' : ''}${!stableAllowed && !customAllowed ? '、' : ''}${!customAllowed ? '自有模型' : ''}，升级后可切换。`"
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
            <el-descriptions-item label="通道">{{ sourceLabel(current?.source) }}</el-descriptions-item>
            <el-descriptions-item label="Base URL">{{ current?.baseUrl || '未配置' }}</el-descriptions-item>
            <el-descriptions-item label="模型">{{ current?.model || '未配置' }}</el-descriptions-item>
            <el-descriptions-item label="Key">
              {{ current?.keyMasked || (current?.source === 'CUSTOM' ? '未配置' : '平台托管') }}
            </el-descriptions-item>
            <el-descriptions-item label="计费">
              <span v-if="current?.source === 'CUSTOM'">token 只统计不计费，调用次数照常计</span>
              <span v-else-if="current?.source === 'STABLE'">token 按 2 倍计入套餐额度</span>
              <span v-else>token 按 1:1 计入套餐额度</span>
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
        <el-table-column label="通道" width="110">
          <template #default="{ row }">{{ sourceLabel(row.source) }}</template>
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
.tier-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 10px;
  margin: 16px 0 12px;
}

.tier {
  border: 1px solid var(--faq-border);
  border-radius: var(--faq-radius-md);
  padding: 10px 12px;
  background: var(--faq-bg-fill);
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.tier.active {
  border-color: var(--faq-primary);
  background: var(--faq-primary-soft, rgba(45, 106, 230, 0.06));
}

.tier.disabled {
  opacity: 0.55;
}

.tier-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 14px;
}

.tier p {
  margin: 6px 0 0;
  color: var(--faq-text-tertiary);
  font-size: 12px;
  line-height: 1.6;
}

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
