import { request } from './http'
import type { AdminToken, AppCredential, AuditRow, IssuedToken, Plan, SmsChannel, Tenant, UsageReport } from './types'

export const platformApi = {
  tenants: (source?: string) => request<Tenant[]>({ url: '/api/v1/platform/tenant', params: { source } }),
  createTenant: (body: Record<string, unknown>) => request<Tenant>({ url: '/api/v1/platform/tenant', method: 'POST', body }),
  updateQuota: (id: string, body: Record<string, unknown>) =>
    request<void>({ url: `/api/v1/platform/tenant/${id}/quota`, method: 'PUT', body }),
  setTenantEnabled: (id: string, enabled: boolean) =>
    request<void>({ url: `/api/v1/platform/tenant/${id}/status`, method: 'PUT', params: { enabled } }),
  invalidateTenant: (id: string) => request<void>({ url: `/api/v1/platform/tenant/${id}/invalidate`, method: 'POST', body: {} }),
  tenantFaq: (id: string, params: Record<string, unknown>) =>
    request<{ total: number; records: Record<string, unknown>[] }>({ url: `/api/v1/platform/tenant/${id}/faq`, params }),

  plans: () => request<Plan[]>({ url: '/api/v1/platform/plan' }),
  createPlan: (body: Plan) => request<Plan>({ url: '/api/v1/platform/plan', method: 'POST', body }),
  updatePlan: (code: string, body: Plan) =>
    request<Plan>({ url: `/api/v1/platform/plan/${encodeURIComponent(code)}`, method: 'PUT', body }),

  tokens: () => request<AdminToken[]>({ url: '/api/v1/platform/token' }),
  issueToken: (body: Record<string, unknown>) => request<IssuedToken>({ url: '/api/v1/platform/token', method: 'POST', body }),
  rotateToken: (id: number) => request<IssuedToken>({ url: `/api/v1/platform/token/${id}/rotate`, method: 'POST', body: {} }),
  setTokenEnabled: (id: number, enabled: boolean) =>
    request<void>({ url: `/api/v1/platform/token/${id}`, method: 'PUT', body: { enabled } }),
  deleteToken: (id: number) => request<void>({ url: `/api/v1/platform/token/${id}`, method: 'DELETE' }),

  apps: () => request<AppCredential[]>({ url: '/api/v1/platform/app' }),
  createApp: (body: Record<string, unknown>) => request<void>({ url: '/api/v1/platform/app', method: 'POST', body }),
  updateApp: (appId: string, body: Record<string, unknown>) =>
    request<void>({ url: `/api/v1/platform/app/${encodeURIComponent(appId)}`, method: 'PUT', body }),
  deleteApp: (appId: string) =>
    request<void>({ url: `/api/v1/platform/app/${encodeURIComponent(appId)}`, method: 'DELETE' }),
  invalidateApp: (appId: string) =>
    request<void>({ url: `/api/v1/platform/app/${encodeURIComponent(appId)}/invalidate`, method: 'POST', body: {} }),
  forceOffIp: (appId: string) =>
    request<void>({ url: `/api/v1/platform/app/${encodeURIComponent(appId)}/ip-policy/off`, method: 'PUT', body: {} }),
  getIpPolicy: (appId: string) =>
    request<{ appId: string; mode: string; source: string; rules: Record<string, unknown>[] }>({
      url: `/api/v1/platform/app/${encodeURIComponent(appId)}/ip-policy`
    }),
  saveIpPolicy: (appId: string, body: Record<string, unknown>) =>
    request<{ appId: string; mode: string; source: string; rules: Record<string, unknown>[] }>({
      url: `/api/v1/platform/app/${encodeURIComponent(appId)}/ip-policy`,
      method: 'PUT',
      body
    }),

  usage: (days: number) => request<UsageReport>({ url: '/api/v1/platform/usage', params: { days } }),

  smsChannels: () => request<SmsChannel[]>({ url: '/api/v1/platform/sms/channels' }),
  createSmsChannel: (body: Record<string, unknown>) =>
    request<SmsChannel>({ url: '/api/v1/platform/sms/channels', method: 'POST', body }),
  updateSmsChannel: (id: number, body: Record<string, unknown>) =>
    request<SmsChannel>({ url: `/api/v1/platform/sms/channels/${id}`, method: 'PUT', body }),
  deleteSmsChannel: (id: number) =>
    request<void>({ url: `/api/v1/platform/sms/channels/${id}`, method: 'DELETE' }),

  audit: (params: Record<string, unknown>) =>
    request<{ total: number; records: AuditRow[] }>({ url: '/api/v1/platform/audit', params })
}
