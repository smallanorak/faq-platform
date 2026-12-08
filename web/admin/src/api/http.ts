import axios, { type AxiosRequestConfig, type AxiosResponse } from 'axios'
import { ElMessage } from 'element-plus'
import { auth } from '@/stores/auth'

export interface ApiEnvelope<T> {
  code?: string
  message?: string
  data: T
}

export type ApiRequestConfig = Omit<AxiosRequestConfig, 'data'> & { body?: unknown }

export interface PageResult<T> {
  total: number
  page: number
  size: number
  records: T[]
}

const http = axios.create({
  baseURL: '',
  timeout: 20000
})

http.interceptors.request.use((config) => {
  const url = config.url || ''
  if (url.startsWith('/api/v1/platform/')) {
    if (auth.platformToken) config.headers['X-Platform-Token'] = auth.platformToken
  } else if (auth.adminToken) {
    config.headers['X-Admin-Token'] = auth.adminToken
  }
  return config
})

http.interceptors.response.use(
  (res) => res,
  (error) => {
    const status = error?.response?.status
    const payload = error?.response?.data
    let message = payload?.message || error?.message || '请求失败'
    if (payload?.code && payload.code !== 'OK') message += `（${payload.code}）`
    if (status === 401) message += '：令牌无效或已失效，请退出后重新填写'
    error.friendlyMessage = message
    return Promise.reject(error)
  }
)

function unwrap<T>(res: AxiosResponse<ApiEnvelope<T>>): T {
  const body = res.data
  if (body && body.code && body.code !== 'OK') {
    throw new Error(body.message || body.code)
  }
  return body?.data as T
}

export async function request<T>(config: ApiRequestConfig): Promise<T> {
  const { body, ...rest } = config
  const res = await http.request<ApiEnvelope<T>>({ ...rest, data: body })
  return unwrap(res)
}

export async function requestRaw(config: AxiosRequestConfig): Promise<AxiosResponse<Blob>> {
  return http.request<Blob>({ ...config, responseType: 'blob' })
}

export function errorMessage(error: unknown): string {
  if (typeof error === 'object' && error && 'friendlyMessage' in error) {
    return String((error as { friendlyMessage?: string }).friendlyMessage)
  }
  if (error instanceof Error) return error.message
  return String(error)
}

export function notifyError(error: unknown, prefix = '') {
  ElMessage.error(prefix + errorMessage(error))
}
