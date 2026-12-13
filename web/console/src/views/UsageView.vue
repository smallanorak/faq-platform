<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import { request } from '@/utils/request'

interface Overview {
  todayTotal: number
  todayFaqHits: number
  todayGenerated: number
  todayFallbacks: number
  todayRejected: number
  hitRate: number
  avgCostMs: number
  monthCalls: number
  monthBillable: number
  promptTokens: number
  completionTokens: number
}
interface Point {
  date: string
  total: number
  faqHits: number
  generated: number
  fallbacks: number
  rejected: number
  hitRate: number
  costMs: number
}
interface Missed {
  question: string
  count: number
}

const overview = ref<Overview | null>(null)
const trend = ref<Point[]>([])
const missed = ref<Missed[]>([])
const days = ref(30)
const chartEl = ref<HTMLDivElement>()
const loading = ref(false)
const failed = ref(false)
let chart: echarts.ECharts | null = null

async function load() {
  loading.value = true
  const [o, t, m] = await Promise.allSettled([
    request<Overview>({ url: '/usage/overview', method: 'get' }),
    request<Point[]>({ url: '/usage/trend', method: 'get', params: { days: days.value } }),
    request<Missed[]>({ url: '/usage/top-missed', method: 'get', params: { days: days.value, limit: 10 } })
  ])
  if (o.status === 'fulfilled') overview.value = o.value
  if (t.status === 'fulfilled') trend.value = t.value
  if (m.status === 'fulfilled') missed.value = m.value
  failed.value = [o, t, m].some((item) => item.status === 'rejected')
  loading.value = false
  render()
}

function render() {
  if (!chartEl.value) return
  chart = chart || echarts.init(chartEl.value)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['请求数', 'FAQ 命中', '生成', '兜底', '拦截'] },
    grid: { left: 44, right: 18, top: 36, bottom: 30 },
    xAxis: { type: 'category', data: trend.value.map((p) => p.date.slice(5)) },
    yAxis: { type: 'value' },
    series: [
      { name: '请求数', type: 'line', smooth: true, data: trend.value.map((p) => p.total) },
      { name: 'FAQ 命中', type: 'line', smooth: true, data: trend.value.map((p) => p.faqHits) },
      { name: '生成', type: 'line', smooth: true, data: trend.value.map((p) => p.generated) },
      { name: '兜底', type: 'line', smooth: true, data: trend.value.map((p) => p.fallbacks) },
      { name: '拦截', type: 'line', smooth: true, data: trend.value.map((p) => p.rejected) }
    ]
  })
}

function exportCsv() {
  const header = 'date,total,faqHits,generated,fallbacks,rejected,hitRate,costMs'
  const lines = trend.value.map((p) => [p.date, p.total, p.faqHits, p.generated, p.fallbacks, p.rejected, p.hitRate, p.costMs].join(','))
  const blob = new Blob(['\ufeff' + [header, ...lines].join('\n')], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `usage-${days.value}d.csv`
  a.click()
  URL.revokeObjectURL(url)
  ElMessage.success('已导出')
}

function onResize() {
  chart?.resize()
}

onMounted(() => {
  load()
  window.addEventListener('resize', onResize)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  chart?.dispose()
})
</script>

<template>
  <div>
    <h2 class="page-title">用量统计</h2>
    <p class="page-sub">历史日期读日聚合、今天读明细，缺数据的天补 0，保证曲线连续。</p>

    <div v-if="failed" class="load-error">
      <span class="grow">这次没取到完整数据，曲线和列表可能缺项。</span>
      <el-button link type="danger" :loading="loading" @click="load">重试</el-button>
    </div>

    <div class="toolbar">
      <el-radio-group v-model="days" @change="load">
        <el-radio-button :value="7">近 7 天</el-radio-button>
        <el-radio-button :value="30">近 30 天</el-radio-button>
        <el-radio-button :value="90">近 90 天</el-radio-button>
      </el-radio-group>
      <el-button @click="exportCsv">导出 CSV</el-button>
    </div>

    <div class="stat-grid">
      <div class="stat-card"><div class="label">今日请求</div><div class="value">{{ overview?.todayTotal ?? '-' }}</div></div>
      <div class="stat-card"><div class="label">今日命中率</div><div class="value">{{ overview ? (overview.hitRate * 100).toFixed(1) + '%' : '-' }}</div></div>
      <div class="stat-card"><div class="label">今日生成</div><div class="value">{{ overview?.todayGenerated ?? '-' }}</div></div>
      <div class="stat-card"><div class="label">今日拦截</div><div class="value">{{ overview?.todayRejected ?? '-' }}</div></div>
    </div>

    <el-card style="margin-bottom: 18px">
      <template #header><b>请求趋势</b></template>
      <div ref="chartEl" v-loading="loading" class="chart-box"></div>
    </el-card>

    <el-card>
      <template #header><b>未命中问题 Top 10</b></template>
      <el-table :data="missed" empty-text="窗口内没有兜底问题">
        <el-table-column type="index" width="60" />
        <el-table-column prop="question" label="问题" min-width="360" />
        <el-table-column prop="count" label="出现次数" width="120" class-name="num" />
      </el-table>
    </el-card>
  </div>
</template>

<style scoped>
.chart-box {
  height: 320px;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
  margin-bottom: 18px;
}
</style>
