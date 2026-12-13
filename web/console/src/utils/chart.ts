/**
 * 图表基座：只注册用得到的模块，避免把整包 echarts（约 1MB）打进产物。
 * 系列色统一取 tokens.css 的 --faq-chart-*，与管理台的图例同源。
 */
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([LineChart, GridComponent, TooltipComponent, LegendComponent, CanvasRenderer])

export type EChartsInstance = echarts.ECharts

export function initChart(el: HTMLElement): EChartsInstance {
  return echarts.init(el)
}

/** 取第 index 个系列色（1 起），取不到时退回默认蓝 */
export function chartColor(index: number): string {
  if (typeof window === 'undefined') return '#5470c6'
  const value = getComputedStyle(document.documentElement)
    .getPropertyValue(`--faq-chart-${index}`)
    .trim()
  return value || '#5470c6'
}

/** 折线图通用坐标轴样式：浅灰轴线、无轴刻度，图例交给 HTML */
export function axisStyle() {
  return {
    axisLine: { lineStyle: { color: '#e5e8ee' } },
    axisTick: { show: false },
    axisLabel: { color: '#6b7280', fontSize: 11 },
    splitLine: { lineStyle: { color: '#eef0f4' } }
  }
}