<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { axisStyle, chartColor, initChart, type EChartsInstance } from '@/utils/chart'
import { useMediaQuery } from '@/composables/useMediaQuery'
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

/** 计费口径的 token 分桶：自有模型只统计不计费，稳定档按倍率折算后才进额度 */
interface BillingUsage {
  usedCalls: number
  usedTokens: number
  platformTokens: number
  stableTokens: number
  customTokens: number
  modelTier: string
}

const billing = ref<BillingUsage | null>(null)

const overview = ref<Overview | null>(null)
const trend = ref<Point[]>([])
const missed = ref<Missed[]>([])
const days = ref(30)
const isMobile = useMediaQuery('(max-width: 768px)')
const chartEl = ref<HTMLDivElement>()
const loading = ref(false)
const failed = ref(false)
let chart: EChartsInstance | null = null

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
  await loadBilling()
  failed.value = [o, t, m].some((item) => item.status === 'rejected')
  loading.value = false
  render()
}

/** 计费桶单独取一次：统计模块只关心问答量，不承担计费口径 */
async function loadBilling() {
  try {
    const data = await request<{ usage?: BillingUsage }>({ url: '/billing/overview', method: 'get' })
    billing.value = data.usage ?? null
  } catch {
    billing.value = null
  }
}

function wan(tokens?: number) {
  if (!tokens) return '0'
  return `${(tokens / 10000).toLocaleString('zh-CN', { maximumFractionDigits: 1 })} 万`
}

function render() {
  if (!chartEl.value) return
  chart = chart || initChart(chartEl.value)
  const axis = axisStyle()
  const series = [
    { key: 'total', name: '请求数' },
    { key: 'faqHits', name: 'FAQ 命中' },
    { key: 'generated', name: '生成' },
    { key: 'fallbacks', name: '兜底' },
    { key: 'rejected', name: '拦截' }
  ] as const
  chart.setOption({
    tooltip: { trigger: 'axis' },
    // containLabel：按轴标签实际宽度留白，窄屏最后一个日期不会被切掉
    grid: { left: 8, right: 14, top: 16, bottom: 6, containLabel: true },
    // showMaxLabel：末位日期是当天，被自动隐藏会误以为数据没更新
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: trend.value.map((p) => p.date.slice(5)),
      ...axis,
      axisLabel: { ...axis.axisLabel, showMaxLabel: true }
    },
    yAxis: { type: 'value', ...axis },
    series: series.map((item, index) => ({
      name: item.name,
      type: 'line' as const,
      smooth: true,
      showSymbol: false,
      lineStyle: { width: 2, color: chartColor(index + 1) },
      itemStyle: { color: chartColor(index + 1) },
      data: trend.value.map((p) => p[item.key])
    }))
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
      <template #header>
        <div class="chart-head">
          <b>请求趋势</b>
          <div class="chart-legend">
            <span class="item"><i class="s1" />请求数</span>
            <span class="item"><i class="s2" />FAQ 命中</span>
            <span class="item"><i class="s3" />生成</span>
            <span class="item"><i class="s4" />兜底</span>
            <span class="item"><i class="s5" />拦截</span>
          </div>
        </div>
      </template>
      <div ref="chartEl" v-loading="loading" class="chart-box"></div>
    </el-card>

    <el-card v-if="billing" style="margin-bottom: 18px">
      <template #header>
        <div class="chart-head">
          <b>本周期 token 用量（计费口径）</b>
          <span class="bucket-tip">稳定档 token 按 {{ billing.modelTier === 'STABLE' ? '2 倍' : '套餐倍率' }} 计入额度；自有模型只统计不计费</span>
        </div>
      </template>
      <div class="stat-grid">
        <div class="stat-card"><div class="label">平台保底 token</div><div class="value">{{ wan(billing.platformTokens) }}</div></div>
        <div class="stat-card"><div class="label">平台稳定 token</div><div class="value">{{ wan(billing.stableTokens) }}</div></div>
        <div class="stat-card"><div class="label">自有模型 token（不计费）</div><div class="value">{{ wan(billing.customTokens) }}</div></div>
        <div class="stat-card"><div class="label">计费口径合计</div><div class="value">{{ wan(billing.usedTokens) }}</div></div>
      </div>
    </el-card>

    <el-card>
      <template #header><b>未命中问题 Top 10</b></template>
      <el-table v-if="!isMobile" :data="missed" empty-text="窗口内没有兜底问题">
        <el-table-column type="index" width="60" />
        <el-table-column prop="question" label="问题" min-width="360" />
        <el-table-column prop="count" label="出现次数" width="120" class-name="num" />
      </el-table>

      <div v-if="isMobile" class="mobile-cards">
        <div v-for="(row, index) in missed" :key="row.question" class="mobile-card">
          <div class="mobile-card-top">第 {{ index + 1 }} 位</div>
          <div class="mobile-card-title">{{ row.question }}</div>
          <div class="mobile-card-meta">出现 {{ row.count }} 次</div>
        </div>
        <el-empty v-if="!missed.length" description="窗口内没有兜底问题" :image-size="60" />
      </div>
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

.chart-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}

.bucket-tip {
  color: var(--faq-text-tertiary);
  font-size: 12px;
}
</style>


