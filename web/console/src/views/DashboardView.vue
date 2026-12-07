<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import * as echarts from 'echarts'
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
}

interface BillingOverview {
  plans: { code: string; name: string; includedCalls: number; includedTokens: number }[]
  subscription?: { planCode: string; status: string; endAt?: string }
  usage: {
    plan?: { code: string; name: string; includedCalls?: number; includedTokens?: number }
    usedCalls: number
    usedTokens: number
  }
  balanceCent: number
}

const data = ref<Overview | null>(null)
const billing = ref<BillingOverview | null>(null)
const chartEl = ref<HTMLDivElement>()
let chart: echarts.ECharts | null = null

function percent(used: number, total: number) {
  if (!total) return 0
  return Math.min(100, Math.round((used * 10000) / total) / 100)
}

async function load() {
  const [overview, trend, billingData] = await Promise.all([
    request<Overview>({ url: '/usage/overview', method: 'get' }),
    request<Point[]>({ url: '/usage/trend', method: 'get', params: { days: 14 } }),
    request<BillingOverview>({ url: '/billing/overview', method: 'get' })
  ])
  data.value = overview
  billing.value = billingData
  render(trend)
}

function render(points: Point[]) {
  if (!chartEl.value) return
  chart = chart || echarts.init(chartEl.value)
  chart.setOption({
    grid: { left: 40, right: 16, top: 30, bottom: 30 },
    tooltip: { trigger: 'axis' },
    legend: { data: ['请求数', 'FAQ 命中', '生成'] },
    xAxis: { type: 'category', data: points.map((p) => p.date.slice(5)) },
    yAxis: { type: 'value' },
    series: [
      { name: '请求数', type: 'line', smooth: true, data: points.map((p) => p.total) },
      { name: 'FAQ 命中', type: 'line', smooth: true, data: points.map((p) => p.faqHits) },
      { name: '生成', type: 'line', smooth: true, data: points.map((p) => p.generated) }
    ]
  })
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
    <h2 class="page-title">概览</h2>
    <p class="page-sub">今日实时指标与本月计费口径；生成次数只统计真正走了模型的请求。</p>

    <div class="stat-grid">
      <div class="stat-card">
        <div class="label">今日请求</div>
        <div class="value">{{ data?.todayTotal ?? '-' }}</div>
      </div>
      <div class="stat-card">
        <div class="label">FAQ 命中率</div>
        <div class="value">{{ data ? (data.hitRate * 100).toFixed(1) + '%' : '-' }}</div>
      </div>
      <div class="stat-card">
        <div class="label">平均耗时</div>
        <div class="value">{{ data ? data.avgCostMs.toFixed(0) + ' ms' : '-' }}</div>
      </div>
      <div class="stat-card">
        <div class="label">本月计费调用</div>
        <div class="value">{{ data?.monthBillable ?? '-' }}</div>
      </div>
    </div>

    <el-row :gutter="18">
      <el-col :span="16">
        <el-card>
          <template #header><b>近 14 天趋势</b></template>
          <div ref="chartEl" style="height: 300px"></div>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header><b>套餐额度</b></template>
          <div class="plan-line">
            <span>当前套餐</span>
            <el-tag size="small">{{ billing?.usage?.plan?.name || billing?.subscription?.planCode || '未开通' }}</el-tag>
          </div>
          <div class="plan-line">
            <span>本周期调用</span>
            <b>{{ billing?.usage?.usedCalls ?? 0 }} / {{ billing?.usage?.plan?.includedCalls || '不限' }}</b>
          </div>
          <el-progress
            :percentage="percent(billing?.usage?.usedCalls || 0, billing?.usage?.plan?.includedCalls || 0)"
            :status="percent(billing?.usage?.usedCalls || 0, billing?.usage?.plan?.includedCalls || 0) > 90 ? 'exception' : ''"
          />
          <div class="plan-line" style="margin-top: 16px">
            <span>本周期 token</span>
            <b>{{ billing?.usage?.usedTokens ?? 0 }}</b>
          </div>
          <el-progress :percentage="percent(billing?.usage?.usedTokens || 0, billing?.usage?.plan?.includedTokens || 0)" />
          <div class="plan-line" style="margin-top: 16px">
            <span>账户余额</span>
            <b>¥{{ ((billing?.balanceCent || 0) / 100).toFixed(2) }}</b>
          </div>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.plan-line {
  display: flex;
  justify-content: space-between;
  margin-bottom: 8px;
  font-size: 14px;
}
</style>
