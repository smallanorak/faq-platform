import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { request } from '@/utils/request'
import { useUserStore, type Me } from './user'

vi.mock('@/utils/request', () => ({
  request: vi.fn()
}))

const mockedRequest = vi.mocked(request)

const me: Me = {
  userId: '1',
  maskedPhone: '138****8000',
  nickname: '测试账号',
  tenantId: '1',
  tenantCode: 'demo',
  tenantName: '测试租户',
  mode: 'FAQ',
  planCode: 'TRIAL',
  trialEndsAt: null,
  onboarded: true
}

describe('user store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    mockedRequest.mockReset()
  })

  it('caches the current account until forced', async () => {
    mockedRequest.mockResolvedValue(me as never)
    const store = useUserStore()

    await store.load()
    await store.load()

    expect(store.me).toEqual(me)
    expect(store.isLoggedIn).toBe(true)
    expect(mockedRequest).toHaveBeenCalledTimes(1)

    await store.load(true)
    expect(mockedRequest).toHaveBeenCalledTimes(2)
  })

  it('treats a failed session lookup as logged out', async () => {
    mockedRequest.mockRejectedValue(new Error('401'))
    const store = useUserStore()

    const result = await store.load()

    expect(result).toBeNull()
    expect(store.me).toBeNull()
    expect(store.loaded).toBe(true)
  })

  it('logs in then refreshes the account', async () => {
    mockedRequest.mockImplementation(async (config) => {
      if (config.url === '/auth/login') return undefined as never
      return me as never
    })
    const store = useUserStore()

    await store.login({ phone: '13800138000', password: 'secret123' })

    expect(mockedRequest).toHaveBeenNthCalledWith(1, {
      url: '/auth/login',
      method: 'post',
      data: { phone: '13800138000', password: 'secret123' }
    })
    expect(mockedRequest).toHaveBeenNthCalledWith(2, { url: '/auth/me', method: 'get' })
    expect(store.me?.tenantName).toBe('测试租户')
  })

  it('clears local state after logout', async () => {
    mockedRequest.mockResolvedValue(me as never)
    const store = useUserStore()
    await store.load()

    mockedRequest.mockResolvedValue(undefined as never)
    await store.logout()

    expect(store.me).toBeNull()
    expect(store.isLoggedIn).toBe(false)
    expect(mockedRequest).toHaveBeenLastCalledWith({ url: '/auth/logout', method: 'post' })
  })
})
