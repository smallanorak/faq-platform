export type FaqStatus = 'DRAFT' | 'PENDING' | 'PUBLISHED' | 'OFFLINE'
export type IpMode = 'OFF' | 'OBSERVE' | 'ENFORCE'
export type AppStatus = 'ENABLED' | 'DISABLED'

export interface Category {
  id: number
  name: string
  sortNo?: number
}

export interface TagCount {
  tag: string
  count: number
}

export interface FaqItem {
  id: number
  question: string
  answer: string
  answerType: 'TEXT' | 'MARKDOWN' | 'LINK'
  categoryId: number | null
  tags: string[]
  synonyms: string[]
  weight: number
  status: FaqStatus
  submittedBy?: string
  submittedAt?: string
  publishedBy?: string
  publishedAt?: string
  createdAt?: string
  updatedAt?: string
}

export interface FaqVersion {
  id: number
  versionNo: number
  question: string
  answer: string
  answerType: string
  status: string
  operator: string
  createdAt: string
}

export interface BatchResult {
  total: number
  succeeded: number
  failed: { id: number; message: string }[]
}

export interface ImportReport {
  dryRun: boolean
  total: number
  created: number
  updated: number
  skipped: number
  errors: { line: number; message: string; question?: string }[]
}

export interface PhraseImportReport {
  dryRun: boolean
  total: number
  created: number
  updated: number
  skipped: number
  warnings: string[]
  errors: { line: number; scene?: string; title?: string; message: string }[]
}

export type TenantSource = 'SELF' | 'INVITE' | 'PLATFORM' | 'DEMO'

export interface Tenant {
  id: string
  code: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  maxFaq: number
  maxQps: number
  dailyTokenLimit: number
  expireAt: string | null
  source: TenantSource
}

export interface Plan {
  code: string
  name: string
  billingMode: 'TIME' | 'TRAFFIC'
  priceCent: number
  period: 'MONTH' | 'YEAR' | null
  includedCalls: number
  includedTokens: number
  overageCallsCent: number
  overageTokensCent: number
  maxQps: number
  maxFaq: number
  allowCustomModel: boolean
  allowStableModel: boolean
  stableTokenMultiplier: number
  trialDays: number
  status: 'ENABLED' | 'DISABLED'
  sortNo: number
}

/** 短信通道：密钥只写不读，列表只回 secretConfigured */
export interface SmsChannel {
  id: number
  name: string
  provider: 'GENERIC_HTTP' | 'ALIYUN' | 'TENCENT'
  endpoint: string | null
  appKey: string | null
  secretConfigured: boolean
  signName: string | null
  templateCode: string | null
  templateBody: string | null
  priority: number
  enabled: boolean
  dailyQuota: number
  usedToday: number
  failCount: number
  lastError: string | null
  remark: string | null
}

export interface AppCredential {
  appId: string
  tenantId: string
  name: string
  status: AppStatus
  ipPolicyMode: IpMode
  maxQps: number
  expiresAt: string | null
  secretMasked: string | null
  secretRotatedAt: string | null
  source: 'DB' | 'CONFIG'
}

export interface AdminToken {
  id: number
  name: string
  tenantId: string | null
  role: 'TENANT_ADMIN' | 'READONLY'
  enabled: boolean
  remark: string | null
  createdAt: string
}

export interface IssuedToken {
  id: number
  name: string
  token: string
}

export interface AuditRow {
  id: number
  tenantId: string
  action: string
  target: string
  detail: string
  operator: string
  createdAt: string
}

export interface TrendPoint {
  date: string
  total: number
  faqHits: number
  fallbacks: number
  rejected: number
  costMs: number
  negative: number
}

export interface TopReport {
  questions: { question: string; count: number }[]
  topFaqs: { faqId: number; question: string; count: number }[]
}

export interface MissedItem {
  question: string
  count: number
  lastAt: string
  variants?: string[]
}

export interface NegativeItem {
  question?: string
  remark?: string
  faqId?: number | null
  createdAt: string
}

export interface TodoReport {
  missed: MissedItem[]
  negative: NegativeItem[]
}

export interface SimilarHit {
  faqId: number
  question: string
  score: number
  answerPreview: string
}

export interface SynonymGap {
  faqId: number
  question: string
  synonymCount: number
  suggestions: { question: string; score: number; asks: number }[]
}

export interface Phrase {
  id: number
  scene: string
  title: string | null
  content: string
  sortNo: number
  enabled: boolean
  remark: string | null
  updatedAt: string
}

export interface PhraseTemplate {
  scene: string
  title: string
  content: string
}

export interface Webhook {
  id: number
  url: string
  events: string
  enabled: boolean
  remark: string | null
  secretMasked: string | null
  createdAt: string
}

export interface Delivery {
  id: number
  eventType: string
  status: 'PENDING' | 'SUCCESS' | 'FAILED'
  attempts: number
  responseCode: number | null
  lastError: string | null
  createdAt: string
  deliveredAt: string | null
}

export interface UsageTenant {
  name: string
  code: string
  status: string
  faqCount: number
  total: number
  faqHits: number
  generated: number
  fallbacks: number
  rejected: number
  hitRate: number
  avgCostMs: number
  promptTokens: number
  completionTokens: number
}

export interface UsageReport {
  tenants: UsageTenant[]
}

export interface LlmSettings {
  available: boolean
  systemPrompt: string
}

export interface LlmUsage {
  available: boolean
  limited: boolean
  usedToday: number
  dailyLimit: number
  remaining: number
}

export interface SensitiveWord {
  id: number
  word: string
  category: string
  action: string
  source: string
  enabled: boolean
  createdAt?: string
  updatedAt?: string
}

export interface SensitiveWordPage {
  items: SensitiveWord[]
  total: number
  page: number
  size: number
}

export interface SensitiveWordVersion {
  code: string
  name: string
  version: string
  wordCount: number
  status: string
}

export interface SensitiveWordSummary {
  builtinTotal: number
  categoryCounts: Record<string, number>
  mineTotal: number
  effectiveTotal: number
  versions: SensitiveWordVersion[]
}
