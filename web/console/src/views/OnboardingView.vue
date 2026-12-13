<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { request } from '@/utils/request'
import { useUserStore } from '@/stores/user'

interface Progress {
  mode: 'FAQ' | 'BOT' | 'BOTH'
  planCode: string
  trialEndsAt?: string
  onboarded: boolean
  appCount: number
  trialDays: number
}

const router = useRouter()
const store = useUserStore()
const progress = ref<Progress | null>(null)
const mode = ref<'FAQ' | 'BOT' | 'BOTH'>('BOTH')

const steps = computed(() => [
  { title: '选择接入模式', done: !!progress.value?.mode },
  { title: '创建接入凭据', done: (progress.value?.appCount || 0) > 0 },
  { title: '准备 FAQ 内容', done: false, action: '/faq/import' },
  { title: '标记开通完成', done: !!progress.value?.onboarded }
])

async function load() {
  progress.value = await request<Progress>({ url: '/onboarding', method: 'get' })
  mode.value = progress.value.mode || 'BOTH'
}

async function saveMode() {
  await request({ url: '/onboarding/mode', method: 'put', data: { mode: mode.value } })
  ElMessage.success('接入模式已保存')
  await load()
  await store.load(true)
}

async function complete() {
  await request({ url: '/onboarding/complete', method: 'put' })
  ElMessage.success('开通引导已完成')
  await store.load(true)
  await load()
  router.push('/dashboard')
}

onMounted(load)
</script>

<template>
  <div>
    <h2 class="page-title">开通引导</h2>
    <p class="page-sub">试用期 {{ progress?.trialDays || 14 }} 天，完成下面几步就可以接第一个问答请求。</p>

    <el-card style="margin-bottom: 18px">
      <el-steps :active="steps.filter((s) => s.done).length" align-center>
        <el-step v-for="step in steps" :key="step.title" :title="step.title" />
      </el-steps>
    </el-card>

    <el-row :gutter="18">
      <el-col :xs="24" :sm="14">
        <el-card>
          <template #header><b>第一步：选择接入模式</b></template>
          <el-radio-group v-model="mode">
            <el-radio-button value="FAQ">FAQ 优先（只召回，不生成）</el-radio-button>
            <el-radio-button value="BOT">生成优先（未命中走大模型）</el-radio-button>
            <el-radio-button value="BOTH">两者都开</el-radio-button>
          </el-radio-group>
          <p class="hint">
            FAQ 模式最省成本，答案也可控；生成模式能回答没收录的问题，但要先配好模型；两者都开时先查 FAQ，没命中再交给模型。
          </p>
          <el-button type="primary" @click="saveMode">保存模式</el-button>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="10">
        <el-card>
          <template #header><b>接下来</b></template>
          <div class="next-item">
            <span>创建接入凭据（当前 {{ progress?.appCount || 0 }} 个）</span>
            <el-button link type="primary" @click="router.push('/access')">去创建</el-button>
          </div>
          <div class="next-item">
            <span>导入 FAQ 文档，生成待审核草稿</span>
            <el-button link type="primary" @click="router.push('/faq/import')">去导入</el-button>
          </div>
          <div class="next-item">
            <span>配置自有模型（可选）</span>
            <el-button link type="primary" @click="router.push('/model')">去配置</el-button>
          </div>
          <el-divider />
          <el-button type="success" :disabled="progress?.onboarded" @click="complete">
            {{ progress?.onboarded ? '已完成开通' : '标记开通完成' }}
          </el-button>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.hint {
  color: var(--faq-text-tertiary);
  font-size: 13px;
  margin: 14px 0 18px;
}
.next-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 10px 0;
  border-bottom: 1px dashed var(--faq-border-light);
  font-size: 14px;
}
.next-item:last-of-type {
  border-bottom: none;
}
</style>
