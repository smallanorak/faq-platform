<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>生成设置</h2>
        <p>租户级系统提示词，留空保存即恢复服务端默认。修改只影响模型生成，不改变 FAQ 直出。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" :loading="saving" :disabled="!available" @click="save">保存</el-button>
      </div>
    </div>

    <div v-loading="loading" class="card">
      <div class="section-title">系统提示词</div>
      <el-alert
        v-if="!available"
        type="warning"
        :closable="false"
        show-icon
        title="当前部署未接入租户配置存储，无法保存"
      />
      <el-input
        v-model="systemPrompt"
        type="textarea"
        :rows="14"
        :disabled="!available"
        maxlength="8000"
        show-word-limit
        placeholder="留空保存即恢复服务端默认提示词"
      />
      <div class="muted tip-line">保存后本机立即生效，多实例最迟一个缓存周期。</div>
    </div>

    <div class="card">
      <div class="section-title">今日 token 用量</div>
      <div v-if="!usage" class="muted">暂无用量数据</div>
      <template v-else>
        <el-alert
          v-if="!usage.available"
          type="info"
          :closable="false"
          show-icon
          title="当前部署未接入配额存储，无法统计"
        />
        <template v-else>
          <div class="kpis">
            <div class="kpi"><div class="v">{{ usage.usedToday }}</div><div class="k">今日已用 token</div></div>
            <div class="kpi">
              <div class="v">{{ usage.limited ? usage.dailyLimit : '不限' }}</div>
              <div class="k">每日额度</div>
            </div>
            <div class="kpi">
              <div class="v">{{ usage.limited ? usage.remaining : '—' }}</div>
              <div class="k">剩余</div>
            </div>
          </div>
          <el-progress
            v-if="usage.limited && usage.dailyLimit > 0"
            class="usage-bar"
            :percentage="Math.min(100, Math.round((usage.usedToday / usage.dailyLimit) * 100))"
            :status="usage.remaining <= 0 ? 'exception' : undefined"
          />
        </template>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { LlmUsage } from '@/api/types'
import { notifyError } from '@/api/http'

const loading = ref(false)
const saving = ref(false)
const available = ref(false)
const systemPrompt = ref('')
const usage = ref<LlmUsage | null>(null)

async function load() {
  loading.value = true
  try {
    const [settings, usageInfo] = await Promise.allSettled([tenantApi.llmSettings(), tenantApi.llmUsage()])
    if (settings.status === 'fulfilled') {
      available.value = !!settings.value.available
      systemPrompt.value = settings.value.systemPrompt || ''
    } else {
      notifyError(settings.reason, '加载生成设置失败：')
    }
    usage.value = usageInfo.status === 'fulfilled' ? usageInfo.value : null
  } finally {
    loading.value = false
  }
}

async function save() {
  saving.value = true
  try {
    const result = await tenantApi.saveLlmSettings(systemPrompt.value.trim())
    systemPrompt.value = result.systemPrompt || ''
    ElMessage.success('已保存')
  } catch (error) {
    notifyError(error, '保存失败：')
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.tip-line {
  margin-top: 8px;
  font-size: var(--faq-font-xs);
}

.usage-bar {
  margin-top: 16px;
}
</style>
