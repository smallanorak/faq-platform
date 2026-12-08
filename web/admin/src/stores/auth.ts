import { reactive } from 'vue'

const ADMIN_KEY = 'faq.admin'
const PLATFORM_KEY = 'faq.platform'

function read(key: string): string {
  try {
    return sessionStorage.getItem(key) || ''
  } catch {
    return ''
  }
}

function write(key: string, value: string) {
  try {
    if (value) sessionStorage.setItem(key, value)
    else sessionStorage.removeItem(key)
  } catch {
    /* 忽略隐私模式下的存储异常 */
  }
}

export const auth = reactive({
  adminToken: read(ADMIN_KEY),
  platformToken: read(PLATFORM_KEY),
  get hasAdmin() {
    return !!this.adminToken
  },
  get hasPlatform() {
    return !!this.platformToken
  },
  get hasAny() {
    return !!this.adminToken || !!this.platformToken
  },
  signIn(adminToken: string, platformToken: string) {
    this.adminToken = adminToken.trim()
    this.platformToken = platformToken.trim()
    write(ADMIN_KEY, this.adminToken)
    write(PLATFORM_KEY, this.platformToken)
  },
  signOut() {
    this.adminToken = ''
    this.platformToken = ''
    write(ADMIN_KEY, '')
    write(PLATFORM_KEY, '')
  }
})
