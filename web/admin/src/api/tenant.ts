import { request, requestRaw } from './http'
import type {
  BatchResult,
  Category,
  Delivery,
  FaqItem,
  FaqVersion,
  ImportReport,
  LlmSettings,
  LlmUsage,
  Phrase,
  PhraseImportReport,
  PhraseTemplate,
  SensitiveWord,
  SensitiveWordPage,
  SensitiveWordSummary,
  SimilarHit,
  SynonymGap,
  TagCount,
  TodoReport,
  TopReport,
  TrendPoint,
  Webhook
} from './types'

export interface FaqQuery {
  page: number
  size: number
  status?: string
  keyword?: string
  categoryId?: number | null
  tag?: string
}

export interface FaqPayload {
  question: string
  answer: string
  answerType: string
  categoryId: number | null
  tags: string[]
  synonyms: string[]
  weight: number
  publish?: boolean
}

export const tenantApi = {
  categories: () => request<Category[]>({ url: '/api/v1/tenant/category' }),
  tags: () => request<TagCount[]>({ url: '/api/v1/tenant/faq/tags' }),

  listFaq: (params: FaqQuery) => request<{ total: number; records: FaqItem[] }>({ url: '/api/v1/tenant/faq', params }),
  getFaq: (id: number) => request<FaqItem>({ url: `/api/v1/tenant/faq/${id}` }),
  createFaq: (body: FaqPayload) => request<FaqItem>({ url: '/api/v1/tenant/faq', method: 'POST', body }),
  updateFaq: (id: number, body: FaqPayload) => request<FaqItem>({ url: `/api/v1/tenant/faq/${id}`, method: 'PUT', body }),
  deleteFaq: (id: number) => request<void>({ url: `/api/v1/tenant/faq/${id}`, method: 'DELETE' }),
  transition: (id: number, action: 'submit' | 'publish' | 'reject' | 'offline') =>
    request<void>({ url: `/api/v1/tenant/faq/${id}/${action}`, method: 'POST', body: {} }),
  batchStatus: (ids: number[], status: string) =>
    request<BatchResult>({ url: '/api/v1/tenant/faq/batch/status', method: 'POST', body: { ids, status } }),
  batchTags: (ids: number[], tags: string[], mode: string) =>
    request<BatchResult>({ url: '/api/v1/tenant/faq/batch/tags', method: 'POST', body: { ids, tags, mode } }),
  versions: (id: number, limit = 30) =>
    request<FaqVersion[]>({ url: `/api/v1/tenant/faq/${id}/versions`, params: { limit } }),
  rollback: (id: number, versionId: number) =>
    request<void>({ url: `/api/v1/tenant/faq/${id}/rollback`, method: 'POST', body: { versionId } }),
  addSynonyms: (id: number, synonyms: string[]) =>
    request<{ added: number; total: number }>({ url: `/api/v1/tenant/faq/${id}/synonyms`, method: 'POST', body: { synonyms } }),
  similar: (question: string, limit = 5) =>
    request<SimilarHit[]>({ url: '/api/v1/tenant/faq/similar', params: { question, limit } }),
  synonymGaps: (maxSynonyms: number, days: number, limit = 30) =>
    request<SynonymGap[]>({ url: '/api/v1/tenant/faq/synonym-gaps', params: { maxSynonyms, days, limit } }),

  exportCsv: () => requestRaw({ url: '/api/v1/tenant/faq/export', method: 'GET' }),
  importTemplate: (format: 'csv' | 'txt' = 'csv') =>
    requestRaw({ url: '/api/v1/tenant/faq/import-template', method: 'GET', params: { format } }),
  importCsv: (text: string, dryRun: boolean, format: 'csv' | 'txt' = 'csv') =>
    request<ImportReport>({
      url: '/api/v1/tenant/faq/import',
      method: 'POST',
      params: { dryRun, format },
      body: text,
      headers: { 'Content-Type': 'text/plain; charset=utf-8' }
    }),

  trend: (days: number) => request<TrendPoint[]>({ url: '/api/v1/tenant/stat/trend', params: { days } }),
  top: (days: number, limit = 10, source?: string) =>
    request<TopReport>({ url: '/api/v1/tenant/stat/top', params: { days, limit, source } }),

  todo: (days: number, limit = 50) => request<TodoReport>({ url: '/api/v1/tenant/feedback/todo', params: { days, limit } }),
  draftFromMissed: (question: string) =>
    request<number>({ url: '/api/v1/tenant/feedback/draft', method: 'POST', body: { question } }),

  audit: (params: Record<string, unknown>) => request<{ total: number; records: Record<string, unknown>[] }>({ url: '/api/v1/tenant/audit', params }),

  phrases: () => request<Phrase[]>({ url: '/api/v1/tenant/phrase' }),
  createPhrase: (body: Partial<Phrase>) => request<Phrase>({ url: '/api/v1/tenant/phrase', method: 'POST', body }),
  updatePhrase: (id: number, body: Partial<Phrase>) => request<Phrase>({ url: `/api/v1/tenant/phrase/${id}`, method: 'PUT', body }),
  togglePhrase: (id: number, enabled: boolean) =>
    request<void>({ url: `/api/v1/tenant/phrase/${id}/enabled`, method: 'PUT', params: { enabled } }),
  deletePhrase: (id: number) => request<void>({ url: `/api/v1/tenant/phrase/${id}`, method: 'DELETE' }),
  phraseTemplates: () => request<PhraseTemplate[]>({ url: '/api/v1/tenant/phrase/templates' }),
  phraseImportTemplate: () => requestRaw({ url: '/api/v1/tenant/phrase/import-template', method: 'GET' }),
  importPhrases: (csv: string, dryRun: boolean) =>
    request<PhraseImportReport>({
      url: '/api/v1/tenant/phrase/import',
      method: 'POST',
      params: { dryRun },
      body: csv,
      headers: { 'Content-Type': 'text/plain; charset=utf-8' }
    }),
  applyPhraseTemplates: () =>
    request<{ created: number; skippedScenes: string[] }>({ url: '/api/v1/tenant/phrase/templates/apply', method: 'POST' }),

  webhooks: () => request<Webhook[]>({ url: '/api/v1/tenant/webhook' }),
  createWebhook: (body: Record<string, unknown>) => request<Webhook>({ url: '/api/v1/tenant/webhook', method: 'POST', body }),
  updateWebhook: (id: number, body: Record<string, unknown>) =>
    request<Webhook>({ url: `/api/v1/tenant/webhook/${id}`, method: 'PUT', body }),
  deleteWebhook: (id: number) => request<void>({ url: `/api/v1/tenant/webhook/${id}`, method: 'DELETE' }),
  testWebhook: (id: number) =>
    request<{ ok: boolean; responseCode: number; costMs: number; error?: string }>({
      url: `/api/v1/tenant/webhook/${id}/test`,
      method: 'POST'
    }),
  deliveries: (id: number, page: number, size: number, status?: string) =>
    request<{ total: number; records: Delivery[] }>({
      url: `/api/v1/tenant/webhook/${id}/deliveries`,
      params: { page, size, status }
    }),
  retryDelivery: (hookId: number, deliveryId: number) =>
    request<void>({ url: `/api/v1/tenant/webhook/${hookId}/deliveries/${deliveryId}/retry`, method: 'POST' }),

  llmSettings: () => request<LlmSettings>({ url: '/api/v1/tenant/llm-settings' }),
  saveLlmSettings: (systemPrompt: string) =>
    request<LlmSettings>({ url: '/api/v1/tenant/llm-settings', method: 'PUT', body: { systemPrompt } }),
  llmUsage: () => request<LlmUsage>({ url: '/api/v1/tenant/llm-usage' }),

  platformAudit: (params: Record<string, unknown>) =>
    request<{ total: number; records: Record<string, unknown>[] }>({ url: '/api/v1/platform/audit', params }),

  sensitiveWords: (params: { scope: string; category?: string; keyword?: string; page: number; size: number }) =>
    request<SensitiveWordPage>({ url: '/api/v1/tenant/sensitive-words', params }),
  sensitiveWordSummary: () => request<SensitiveWordSummary>({ url: '/api/v1/tenant/sensitive-words/summary' }),
  createSensitiveWord: (body: { word: string; category: string; action: string }) =>
    request<SensitiveWord>({ url: '/api/v1/tenant/sensitive-words', method: 'POST', body }),
  updateSensitiveWord: (id: number, body: { category?: string; action?: string; enabled?: boolean }) =>
    request<SensitiveWord>({ url: `/api/v1/tenant/sensitive-words/${id}`, method: 'PUT', body }),
  deleteSensitiveWord: (id: number) =>
    request<void>({ url: `/api/v1/tenant/sensitive-words/${id}`, method: 'DELETE' })
}
