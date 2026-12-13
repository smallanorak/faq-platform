<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const store = useUserStore()

const menus = [
  { path: '/dashboard', label: '概览' },
  { path: '/onboarding', label: '开通引导' },
  { path: '/access', label: '接入管理' },
  { path: '/faq', label: 'FAQ 管理' },
  { path: '/faq/import', label: '文档导入' },
  { path: '/model', label: '模型设置' },
  { path: '/sensitive', label: '敏感词' },
  { path: '/usage', label: '用量统计' },
  { path: '/billing', label: '费用管理' },
  { path: '/settings', label: '账号设置' }
]

const active = computed(() => route.path)
const title = computed(() => (route.meta.title as string) || '概览')

/** 旧数据里租户名可能是「手机号掩码 的知识库」，这类自动名不再展示，也不与右上角手机号重复 */
const tenantName = computed(() => {
  const name = store.me?.tenantName?.trim()
  if (!name || name.includes('****')) return ''
  if (name === store.me?.maskedPhone) return ''
  return name
})
const trialTip = computed(() => (store.me?.planCode === 'TRIAL' ? '试用中' : store.me?.planCode || ''))
const trialDaysLeft = computed(() => {
  const endsAt = store.me?.trialEndsAt
  if (!endsAt) return null
  return Math.ceil((new Date(endsAt).getTime() - Date.now()) / 86_400_000)
})
const showTrialNotice = computed(
  () => store.me?.planCode === 'TRIAL' && trialDaysLeft.value !== null && trialDaysLeft.value <= 7
)
const trialNotice = computed(() => {
  const days = trialDaysLeft.value
  if (days === null) return ''
  if (days <= 0) return '试用已到期，系统将在下一次任务执行后降为免费版。'
  return `试用还剩 ${days} 天，到期后自动降为免费版（每月 100 次 / 20 万 token）。`
})

async function logout() {
  await store.logout()
  router.push('/login')
}
</script>

<template>
  <el-container class="layout">
    <el-aside width="216px" class="aside">
      <div class="brand">
        <div class="logo"><img src="/logo.svg" alt="FAQ Platform" /></div>
        <div>
          <div class="brand-name">自助门户</div>
          <div class="brand-sub">FAQ Platform</div>
        </div>
      </div>
      <el-menu :default-active="active" router class="menu">
        <el-menu-item v-for="item in menus" :key="item.path" :index="item.path">{{ item.label }}</el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <div class="header-title">{{ title }}</div>
        <div class="header-right">
          <el-tag v-if="trialTip" size="small" type="warning" effect="plain">{{ trialTip }}</el-tag>
          <span v-if="tenantName" class="tenant">{{ tenantName }}</span>
          <el-dropdown @command="logout">
            <span class="user">{{ store.me?.maskedPhone }}</span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
      <el-main class="main">
        <div v-if="showTrialNotice" class="trial-notice">
          <span>{{ trialNotice }}</span>
          <el-button link type="primary" @click="router.push('/billing')">查看套餐并升级</el-button>
        </div>
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.layout {
  min-height: 100vh;
}
.aside {
  background: #14213d;
  color: #fff;
  padding: 18px 0;
}
.brand {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 0 20px 18px;
}
.logo {
  width: 38px;
  height: 38px;
  border-radius: 9px;
  overflow: hidden;
  display: grid;
  place-items: center;
}
.logo img {
  width: 100%;
  height: 100%;
  display: block;
}
.brand-name {
  font-size: 15px;
  font-weight: 600;
}
.brand-sub {
  font-size: 11px;
  color: #9fb0d0;
}
.menu {
  border-right: none;
  background: transparent;
  --el-menu-text-color: #c9d4e8;
  --el-menu-hover-bg-color: #1e2f52;
  --el-menu-active-color: #fff;
}
.menu :deep(.el-menu-item.is-active) {
  background: #2f5a9a;
}
.header {
  background: #fff;
  border-bottom: 1px solid #e8ecf3;
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.header-title {
  font-size: 16px;
  font-weight: 600;
}
.header-right {
  display: flex;
  gap: 14px;
  align-items: center;
}
.tenant {
  color: #4b5563;
}
.user {
  cursor: pointer;
  color: #1f3a68;
}
.main {
  padding: 22px 26px;
}
.trial-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
  padding: 10px 14px;
  border: 1px solid #f3d19e;
  border-radius: 8px;
  background: #fdf6ec;
  color: #8a5a12;
  font-size: 13px;
}
</style>
