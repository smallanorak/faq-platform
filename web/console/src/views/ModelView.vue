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
  status?: 'OK' | 'FAILED' | 'DISABLED' | 'NOT_CONFIGURED'
}

const current = ref<ModelView | null>(null)
const loading = ref(false)
const probing = ref(false)
const probeResult = ref<ProbeResult | null>(null)
const form = reactive({ source: 'PLATFORM', provider: 'OPENAI_COMPAT', baseUrl: '', model: '', apiKey: '' })

/** 套餐未开放自有模型时，切换来源即拦截，不让用户填完再在保存/探测处吃报错 */
const customAllowed = computed(() => current.value?.customModelAllowed !== false)

function onSourceChange(value: string | number | boolean | undefined) {
  if (value === 'CUSTOM' && !customAllowed.value) {
    ElMessage.warning('当前套餐不支持自有模型，请升级到专业版')
    form.source = 'PLATFORM'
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
  }
}

const probeAlert = computed(() => {
  const result = probeResult.value
  if (!result) return { type: 'info' as const, title: '' }
  if (result.status === 'DISABLED' || result.status === 'NOT_CONFIGURED') {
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
    <p class="page-sub">平台默认模型开箱可用；自有模型需套餐支持，Key 加密入库、查询只回掩码。</p>

    <el-row :gutter="18">
      <el-col :span="14">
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
            v-else
            type="info"
            :closable="false"
            show-icon
            :title="
              customAllowed
                ? '平台默认模型由平台承担调用费用；切换到自有模型后 token 从你的套餐额度里扣。'
                : '平台默认模型由平台承担调用费用；当前套餐未开放自有模型。'
            "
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

      <el-col :span="10">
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
              <el-tag v-if="current?.lastCheckAt" :type="current.lastCheckOk ? 'success' : 'danger'" size="small">
                {{ current.lastCheckOk ? '正常' : '失败' }}
              </el-tag>
              <span v-else>未探测</span>
            </el-descriptions-item>
          </el-descriptions>
          <p v-if="current?.lastCheckMsg" class="msg">{{ current.lastCheckMsg }}</p>
        </el-card>
      </el-col>
    </el-row>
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
  color: #6b7280;
  font-size: 12px;
  margin-top: 10px;
}
</style>
