<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>调用统计</h2>
        <p>按日查看调用量、FAQ 命中率、兜底与被拦截情况；高频问题用于补内容，不要直接当作答案。</p>
      </div>
      <div class="toolbar">
        <el-select v-model="days" style="width: 120px" @change="load">
          <el-option label="近 7 天" :value="7" />
          <el-option label="近 14 天" :value="14" />
          <el-option label="近 30 天" :value="30" />
        </el-select>
        <el-select v-model="source" placeholder="全部来源" clearable style="width: 140px" @change="load">
          <el-option label="命中 FAQ" value="FAQ" />
          <el-option label="生成" value="GENERATED" />
          <el-option label="兜底" value="FALLBACK" />
          <el-option label="被拦截" value="REJECTED" />
        </el-select>
        <el-button @click="load">刷新</el-button>
      </div>
    </div>

    <div v-loading="loading">
      <div class="kpis">
        <div class="kpi"><div class="v">{{ summary.total }}</div><div class="k">调用量</div></div>
        <div class="kpi"><div class="v">{{ hitRate }}</div><div class="k">命中率</div></div>
        <div class="kpi"><div class="v">{{ summary.fallbacks }}</div><div class="k">兜底</div></div>
        <div class="kpi"><div class="v">{{ averageCost }}</div><div class="k">平均耗时</div></div>
        <div class="kpi"><div class="v">{{ summary.negative }}</div><div class="k">负反馈</div></div>
        <div class="kpi"><div class="v">{{ summary.rejected }}</div><div class="k">被拦截</div></div>
      </div>

      <div class="card chart-card">
        <div class="chart-head">
          <div class="section-title">按日趋势</div>
          <div class="chart-legend">
            <span class="item"><i style="background: var(--faq-chart-1)" />调用量</span>
            <span class="item"><i style="background: var(--faq-chart-2)" />FAQ 命中</span>
            <span class="item"><i style="background: var(--faq-chart-3)" />兜底</span>
            <span class="item"><i style="background: var(--faq-chart-4)" />被拦截</span>
          </div>
        </div>
        <div ref="chartRef" class="chart" />
      </div>

      <div class="two-col">
        <div class="card">
          <div class="section-title">高频问题{{ source ? `（来源 ${source}）` : '' }}</div>
          <el-table :data="top.questions" stripe empty-text="窗口内没有问题">
            <el-table-column prop="question" label="问题" min-width="220" show-overflow-tooltip />
            <el-table-column prop="count" label="次数" width="90" />
          </el-table>
        </div>
        <div class="card">
          <div class="section-title">高命中 FAQ</div>
          <el-table :data="top.topFaqs" stripe empty-text="窗口内没有命中记录">
            <el-table-column label="FAQ" width="90">
              <template #default="{ row }">#{{ row.faqId }}</template>
            </el-table-column>
            <el-table-column prop="question" label="问题" min-width="200" show-overflow-tooltip />
            <el-table-column prop="count" label="次数" width="90" />
          </el-table>
        </div>
      </div>

      <div class="card">
        <div class="section-title">按 traceId 查调用明细</div>
        <div class="toolbar">
          <el-input v-model="traceId" class="grow" placeholder="粘贴 traceId，排查单次调用为什么命中或兜底" @keyup.enter="lookupTrace" />
          <el-button :loading="traceLoading" @click="lookupTrace">查询</el-button>
        </div>
        <div v-if="traceResult" class="trace-card">
          <div v-for="item in traceRows" :key="item.label" class="trace-row">
            <span class="muted">{{ item.label }}</span>
            <span>{{ item.value }}</span>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
// 只引需要的图表与组件：整包 echarts 会让这个路由单独背 1MB
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { ElMessage } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import { notifyError, request } from '@/api/http'
import type { TopReport, TrendPoint } from '@/api/types'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

const days = ref(7)
const source = ref('')
const loading = ref(false)
const points = ref<TrendPoint[]>([])
const top = ref<TopReport>({ questions: [], topFaqs: [] })
const chartRef = ref<HTMLDivElement>()
let chart: ReturnType<typeof echarts.init> | null = null

const traceId = ref('')
const traceLoading = ref(false)
const traceResult = ref<Record<string, unknown> | null>(null)

const summary = computed(() =>
  points.value.reduce(
    (acc, point) => {
      acc.total += point.total || 0
      acc.faqHits += point.faqHits || 0
      acc.fallbacks += point.fallbacks || 0
      acc.rejected += point.rejected || 0
      acc.costMs += point.costMs || 0
      acc.negative += point.negative || 0
      return acc
    },
    { total: 0, faqHits: 0, fallbacks: 0, rejected: 0, costMs: 0, negative: 0 }
  )
)

const hitRate = computed(() => {
  const effective = Math.max(summary.value.total - summary.value.rejected, 0)
  if (!effective) return '—'
  return `${((summary.value.faqHits / effective) * 100).toFixed(1)}%`
})

const averageCost = computed(() => {
  if (!summary.value.total) return '—'
  return `${(summary.value.costMs / summary.value.total).toFixed(0)} ms`
})

const traceRows = computed(() => {
  const labels: Record<string, string> = {
    traceId: 'traceId',
    appId: '应用',
    question: '提问',
    source: '来源',
    costMs: '耗时',
    createdAt: '时间',
    topScore: '最高分',
    hitFaqId: '命中 FAQ',
    hitFaqQuestion: '命中问题',
    useful: '反馈',
    remark: '备注'
  }
  if (!traceResult.value) return []
  return Object.entries(labels)
    .filter(([key]) => traceResult.value?.[key] !== undefined && traceResult.value?.[key] !== null)
    .map(([key, label]) => ({ label, value: String(traceResult.value?.[key] ?? '—') }))
})

function renderChart() {
  if (!chartRef.value) return
  chart = chart || echarts.init(chartRef.value)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    /* 图例移到 HTML 里（见模板 .chart-legend）：画布内图例与卡片标题不在一条基线，
       取色也只能写在 JS 里，挪出来后与标题同高、跟主题同一份 token */
    grid: { left: 8, right: 24, top: 20, bottom: 8, containLabel: true },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: points.value.map((point) => point.date),
      axisLabel: {
        hideOverlap: true,
        // 日期只留月-日，日跨度短时避免口径重复
        formatter: (value: string) => (value || '').slice(5)
      }
    },
    yAxis: { type: 'value', minInterval: 1 },
    series: [
      { name: '调用量', type: 'line', smooth: true, data: points.value.map((point) => point.total) },
      { name: 'FAQ 命中', type: 'line', smooth: true, data: points.value.map((point) => point.faqHits) },
      { name: '兜底', type: 'line', smooth: true, data: points.value.map((point) => point.fallbacks) },
      { name: '被拦截', type: 'line', smooth: true, data: points.value.map((point) => point.rejected) }
    ]
  })
}

async function load() {
  loading.value = true
  try {
    const [trend, topReport] = await Promise.all([
      tenantApi.trend(days.value),
      tenantApi.top(days.value, 10, source.value || undefined)
    ])
    points.value = trend || []
    top.value = topReport || { questions: [], topFaqs: [] }
    await nextTick()
    renderChart()
  } catch (error) {
    notifyError(error, '加载统计失败：')
  } finally {
    loading.value = false
  }
}

async function lookupTrace() {
  if (!traceId.value.trim()) return ElMessage.warning('先填 traceId')
  traceLoading.value = true
  try {
    traceResult.value = await request<Record<string, unknown>>({
      url: `/api/v1/tenant/call-log/${encodeURIComponent(traceId.value.trim())}`
    })
  } catch (error) {
    traceResult.value = null
    notifyError(error, '没有查到：')
  } finally {
    traceLoading.value = false
  }
}

function onResize() {
  chart?.resize()
}

onMounted(async () => {
  await load()
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  chart?.dispose()
})
</script>

<style scoped>
.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-top: 16px;
}

.two-col .card {
  margin-top: 0;
}

.trace-card {
  margin-top: 12px;
  border: 1px solid var(--line);
  border-radius: var(--faq-radius-md);
  padding: 12px 14px;
  background: var(--faq-bg-fill);
}

.trace-row {
  display: flex;
  gap: 14px;
  padding: 4px 0;
  font-size: var(--faq-font-sm);
}

.trace-row .muted {
  width: 78px;
  flex: 0 0 78px;
}

@media (max-width: 1000px) {
  .two-col {
    grid-template-columns: 1fr;
  }
}
</style>
