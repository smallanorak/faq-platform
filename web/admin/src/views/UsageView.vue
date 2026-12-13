<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>租户用量</h2>
        <p>平台视角查看各租户窗口内调用量、FAQ 命中、生成与 token 消耗。只展示统计，不在这里修改租户配额。</p>
      </div>
      <div class="toolbar">
        <el-select v-model="days" style="width: 120px" @change="load">
          <el-option label="近 7 天" :value="7" />
          <el-option label="近 14 天" :value="14" />
          <el-option label="近 30 天" :value="30" />
        </el-select>
        <el-button @click="load">刷新</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><div class="v">{{ rows.length }}</div><div class="k">租户数</div></div>
      <div class="kpi"><div class="v">{{ totals.calls }}</div><div class="k">窗口调用量</div></div>
      <div class="kpi"><div class="v">{{ totals.faq }}</div><div class="k">FAQ 总量</div></div>
      <div class="kpi"><div class="v">{{ totals.tokens }}</div><div class="k">生成 Token</div></div>
    </div>

    <div class="card">
      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="还没有租户"
      >
        <el-table-column prop="name" label="租户" min-width="150" />
        <el-table-column prop="code" label="编码" width="130" class-name="mono" />
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'" effect="light">
              {{ row.status === 'ENABLED' ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="faqCount" label="FAQ" width="80" />
        <el-table-column prop="total" label="调用量" width="90" />
        <el-table-column prop="faqHits" label="FAQ 命中" width="100" />
        <el-table-column prop="generated" label="生成" width="80" />
        <el-table-column prop="fallbacks" label="兜底" width="80" />
        <el-table-column prop="rejected" label="被拦截" width="90" />
        <el-table-column label="命中率" width="90">
          <template #default="{ row }">{{ row.total > 0 ? `${(row.hitRate * 100).toFixed(1)}%` : '—' }}</template>
        </el-table-column>
        <el-table-column label="平均耗时" width="100">
          <template #default="{ row }">{{ row.total > 0 ? `${row.avgCostMs.toFixed(0)} ms` : '—' }}</template>
        </el-table-column>
        <el-table-column prop="promptTokens" label="Prompt token" width="120" />
        <el-table-column prop="completionTokens" label="生成 token" width="110" />
      </el-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { platformApi } from '@/api/platform'
import type { UsageTenant } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)

const days = ref(7)
const loading = ref(false)
const rows = ref<UsageTenant[]>([])

const totals = computed(() =>
  rows.value.reduce(
    (acc, row) => {
      acc.calls += row.total || 0
      acc.faq += row.faqCount || 0
      acc.tokens += (row.promptTokens || 0) + (row.completionTokens || 0)
      return acc
    },
    { calls: 0, faq: 0, tokens: 0 }
  )
)

async function load() {
  loading.value = true
  try {
    const report = await platformApi.usage(days.value)
    rows.value = report?.tenants || []
  } catch (error) {
    notifyError(error, '加载用量失败：')
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>
