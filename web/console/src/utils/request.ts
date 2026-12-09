import axios, { type AxiosError, type AxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'

export interface ApiResult<T> {
  code: string
  message: string
  data: T
  traceId?: string
}

const client = axios.create({ baseURL: '/api/v1/console', timeout: 20000 })

function csrfToken(): string {
  const item = document.cookie.split('; ').find((row) => row.startsWith('faq_console_csrf='))
  return item ? decodeURIComponent(item.split('=')[1]) : ''
}

client.interceptors.request.use((config) => {
  const method = (config.method || 'get').toUpperCase()
  if (method !== 'GET' && method !== 'HEAD') {
    config.headers['X-CSRF-Token'] = csrfToken()
  }
  return config
})

client.interceptors.response.use(
  (response) => {
    // 下载类请求（模板、导出）直接给原始响应，交给调用方拿 blob，别当 JSON 解包
    if (response.config.responseType === 'blob') {
      return response as never
    }
    const body = response.data as ApiResult<unknown>
    if (body && body.code && body.code !== 'OK' && body.code !== 'SUCCESS') {
      ElMessage.error(body.message || '请求失败')
      return Promise.reject(new Error(body.message))
    }
    return body?.data as never
  },
  (error: AxiosError<ApiResult<unknown>>) => {
    const status = error.response?.status
    if (status === 401) {
      if (!location.hash.startsWith('#/login')) {
        location.hash = '#/login'
      }
    } else {
      ElMessage.error(error.response?.data?.message || error.message || '网络异常')
    }
    return Promise.reject(error)
  }
)

export function request<T>(config: AxiosRequestConfig): Promise<T> {
  // 响应拦截器已把 ApiResult.data 解包，Axios 1.13 的类型签名仍会推导为 AxiosResponseResult。
  return client.request(config) as unknown as Promise<T>
}

export default client
