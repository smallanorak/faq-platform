import { defineStore } from 'pinia'
import { request } from '@/utils/request'

export interface Me {
  userId: string
  maskedPhone: string
  nickname: string
  tenantId: string
  tenantCode: string
  tenantName: string
  mode: 'FAQ' | 'BOT' | 'BOTH'
  planCode: string
  trialEndsAt: string | null
  onboarded: boolean
  demo?: boolean
}

export const useUserStore = defineStore('user', {
  state: () => ({ me: null as Me | null, loaded: false }),
  getters: {
    isLoggedIn: (state) => state.me !== null,
    isDemo: (state) => state.me?.demo === true,
    tenantName: (state) => state.me?.tenantName || '未登录'
  },
  actions: {
    async load(force = false) {
      if (this.loaded && !force) return this.me
      try {
        this.me = await request<Me>({ url: '/auth/me', method: 'get' })
      } catch {
        this.me = null
      }
      this.loaded = true
      return this.me
    },
    async login(payload: { phone: string; password?: string; smsCode?: string }) {
      await request({ url: '/auth/login', method: 'post', data: payload })
      await this.load(true)
    },
    async register(payload: { phone: string; smsCode: string; password?: string; tenantName?: string }) {
      await request({ url: '/auth/register', method: 'post', data: payload })
      await this.load(true)
    },
    async logout() {
      await request({ url: '/auth/logout', method: 'post' })
      this.me = null
      this.loaded = true
    }
  }
})
