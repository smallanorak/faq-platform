/**
 * 面向用户的枚举文案：接口里是 TRAFFIC / ISSUED 这种机读值，页面上一律走这里，
 * 未登记的取值原样返回，避免后端新增枚举时前端显示空白。
 */

const PLAN: Record<string, string> = {
  TRIAL: '试用版',
  FREE: '免费版',
  PAYG: '按量付费',
  BASIC: '基础版',
  PRO: '专业版'
}

const ACCESS_MODE: Record<string, string> = {
  FAQ: 'FAQ 优先',
  BOT: '生成优先',
  BOTH: 'FAQ + 生成'
}

const APP_STATUS: Record<string, string> = {
  ENABLED: '启用中',
  DISABLED: '已停用'
}

const APP_SOURCE: Record<string, string> = {
  DB: '门户创建',
  CONFIG: '配置文件'
}

const BILL_STATUS: Record<string, string> = {
  ISSUED: '待支付',
  PARTIAL: '部分支付',
  PAID: '已结清',
  VOID: '已作废'
}

const BILLING_MODE: Record<string, string> = {
  TIME: '周期订阅',
  TRAFFIC: '按量计费'
}

const LEDGER_TYPE: Record<string, string> = {
  RECHARGE: '充值',
  CONSUME: '消费',
  REFUND: '退款',
  ADJUST: '调账'
}

export function planLabel(code?: string | null): string {
  return (code && PLAN[code]) || code || '-'
}

export function accessModeLabel(mode?: string | null): string {
  return (mode && ACCESS_MODE[mode]) || mode || '-'
}

export function appStatusLabel(status?: string | null): string {
  return (status && APP_STATUS[status]) || status || '-'
}

export function appSourceLabel(source?: string | null): string {
  return (source && APP_SOURCE[source]) || source || '-'
}

export function billStatusLabel(status?: string | null): string {
  return (status && BILL_STATUS[status]) || status || '-'
}

export function billingModeLabel(mode?: string | null): string {
  return (mode && BILLING_MODE[mode]) || mode || '-'
}

export function ledgerTypeLabel(type?: string | null): string {
  return (type && LEDGER_TYPE[type]) || type || '-'
}

/** 账单状态对应的 el-tag 语义色 */
export function billStatusType(status?: string | null): 'success' | 'warning' | 'info' | 'danger' {
  if (status === 'PAID') return 'success'
  if (status === 'ISSUED' || status === 'PARTIAL') return 'warning'
  if (status === 'VOID') return 'info'
  return 'info'
}