<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>敏感词库</h2>
        <p>
          平台内置词库由迁移脚本维护，对所有租户生效且只读；本租户自建词的增删改在门户「敏感词」页完成，这里只做查看与误杀核对。
        </p>
      </div>
      <div class="toolbar">
        <el-button :loading="loading" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><div class="v">{{ summary.builtinTotal }}</div><div class="k">平台内置</div></div>
      <div class="kpi"><div class="v">{{ summary.mineTotal }}</div><div class="k">本租户自建</div></div>
      <div class="kpi"><div class="v">{{ summary.effectiveTotal }}</div><div class="k">当前生效</div></div>
      <div class="kpi"><div class="v">{{ activeVersionText }}</div><div class="k">词库版本</div></div>
    </div>

    <div class="card">
      <div class="toolbar">
        <el-radio-group v-model="scope" @change="reload">
          <el-radio-button value="builtin">平台内置</el-radio-button>
          <el-radio-button value="mine">本租户自建</el-radio-button>
        </el-radio-group>
        <el-select
          v-model="category"
          clearable
          placeholder="全部类别"
          style="width: 190px"
          @change="reload"
        >
          <el-option
            v-for="item in categories"
            :key="item.value"
            :label="`${item.label}（${summary.categoryCounts[item.value] ?? 0}）`"
            :value="item.value"
          />
        </el-select>
        <el-input
          v-model="keyword"
          placeholder="搜索词条"
          clearable
          style="width: 200px"
          @keyup.enter="reload"
          @clear="reload"
        />
        <el-button @click="reload">查询</el-button>
        <el-switch v-model="masked" active-text="脱敏显示" />
      </div>

      <el-table v-loading="loading" :data="rows" stripe empty-text="没有查到词条">
        <el-table-column label="词条" min-width="180">
          <template #default="{ row }">
            <span class="mono">{{ masked ? mask(row.word) : row.word }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类别" width="130">
          <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column label="动作" width="100">
          <template #default="{ row }">
            <el-tag :type="actionTag(row.action)" effect="light">{{ actionLabel(row.action) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="110">
          <template #default="{ row }">
            <el-tag :type="row.source === 'SYSTEM' ? 'info' : 'success'" effect="plain">
              {{ row.source === 'SYSTEM' ? '平台内置' : row.source === 'IMPORT' ? '导入' : '手工' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" effect="light">
              {{ row.enabled ? '生效' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="180">
          <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
        </el-table-column>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="total"
          :page-sizes="[20, 50, 100]"
          layout="total, sizes, prev, pager, next"
          background
          @current-change="loadWords"
          @size-change="reload"
        />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { tenantApi } from '@/api/tenant'
import type { SensitiveWord, SensitiveWordSummary } from '@/api/types'
import { notifyError } from '@/api/http'

const categories = [
  { value: 'ILLEGAL', label: '违法违规' },
  { value: 'POLITICAL', label: '涉政敏感' },
  { value: 'PORN', label: '色情低俗' },
  { value: 'VIOLENCE', label: '暴力血腥' },
  { value: 'ABUSE', label: '威胁恐吓' },
  { value: 'INSULT', label: '辱骂侮辱' },
  { value: 'AD', label: '广告导流' },
  { value: 'PRIVACY', label: '隐私信息' }
]

const actionLabels: Record<string, string> = {
  BLOCK: '拦截',
  MASK: '打码',
  WARN: '告警',
  ALLOW: '白名单'
}

const scope = ref<'builtin' | 'mine'>('builtin')
const category = ref<string>('')
const keyword = ref('')
const masked = ref(false)
const loading = ref(false)
const rows = ref<SensitiveWord[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const summary = ref<SensitiveWordSummary>({
  builtinTotal: 0,
  categoryCounts: {},
  mineTotal: 0,
  effectiveTotal: 0,
  versions: []
})

const activeVersionText = computed(() => {
  const active = summary.value.versions.find((item) => item.status === 'ACTIVE')
  return active ? `${active.version} · ${active.wordCount} 条` : '—'
})

function categoryLabel(value: string) {
  return categories.find((item) => item.value === value)?.label || value
}

function actionLabel(value: string) {
  return actionLabels[value] || value
}

function actionTag(value: string) {
  if (value === 'BLOCK') return 'danger'
  if (value === 'MASK') return 'warning'
  if (value === 'ALLOW') return 'info'
  return 'success'
}

function mask(word: string) {
  if (!word) return ''
  return word.slice(0, 1) + '*'.repeat(Math.min(Math.max(word.length - 1, 1), 6))
}

function formatTime(value?: string) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

async function loadSummary() {
  try {
    summary.value = await tenantApi.sensitiveWordSummary()
  } catch (error) {
    notifyError(error, '加载词库概况失败：')
  }
}

async function loadWords() {
  loading.value = true
  try {
    const result = await tenantApi.sensitiveWords({
      scope: scope.value,
      category: category.value || undefined,
      keyword: keyword.value.trim() || undefined,
      page: page.value,
      size: size.value
    })
    rows.value = result.items || []
    total.value = result.total || 0
  } catch (error) {
    notifyError(error, '加载词条失败：')
  } finally {
    loading.value = false
  }
}

function reload() {
  page.value = 1
  loadWords()
}

async function loadAll() {
  await Promise.all([loadSummary(), loadWords()])
}

onMounted(loadAll)
</script>