<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const store = useUserStore()

/** 导航按「接入 / 知识 / 账户」分组：菜单数量涨到 10 项后平铺会让人找不到落点 */
const menuGroups = [
  {
    title: '开始',
    items: [
      { path: '/dashboard', label: '概览' },
      { path: '/onboarding', label: '开通引导' }
    ]
  },
  {
    title: '接入',
    items: [
      { path: '/access', label: '接入管理' },
      { path: '/model', label: '模型设置' },
      { path: '/sensitive', label: '敏感词' }
    ]
  },
  {
    title: '知识',
    items: [
      { path: '/faq', label: 'FAQ 管理' },
      { path: '/faq/import', label: '文档导入' }
    ]
  },
  {
    title: '账户',
    items: [
      { path: '/usage', label: '用量统计' },
      { path: '/billing', label: '费用管理' },
      { path: '/settings', label: '账号设置' }
    ]
  }
]

// 900 以下正文宽度放不下「侧栏 + 表单」，侧栏整体换成抽屉
const mobileQuery = window.matchMedia('(max-width: 900px)')
const isMobile = ref(mobileQuery.matches)
const drawerOpen = ref(false)

function onMobileChange() {
  isMobile.value = mobileQuery.matches
  if (!isMobile.value) drawerOpen.value = false
}

mobileQuery.addEventListener('change', onMobileChange)
onBeforeUnmount(() => mobileQuery.removeEventListener('change', onMobileChange))

// 抽屉里点完跳转就收起，否则会盖住刚打开的页面
watch(
  () => route.path,
  () => {
    drawerOpen.value = false
  }
)

const active = computed(() => route.path)
const title = computed(() => (route.meta.title as string) || '概览')

/** 旧数据里租户名可能是「手机号掩码 的知识库」，这类自动名不再展示，也不与右上角手机号重复 */
const tenantName = computed(() => {
  const name = store.me?.tenantName?.trim()
  if (!name || name.includes('****')) return ''
  if (name === store.me?.maskedPhone) return ''
  return name
})
/** 套餐标签：免费档不再有到期概念，付费档只看套餐名 */
const planLabel = computed(() => {
  const code = store.me?.planCode
  if (!code) return ''
  if (code === 'FREE') return '免费档'
  if (code === 'BASIC') return '基础版'
  if (code === 'PRO') return '专业版'
  return code
})

/** 演示账号是只读的：顶部常驻提示，避免用户以为功能坏了 */
const isDemo = computed(() => store.me?.demo === true)

async function logout() {
  await store.logout()
  router.push('/login')
}
</script>

<template>
  <div class="console-shell">
    <aside v-if="!isMobile" class="aside">
      <div class="brand">
        <div class="brand-mark"><img src="/logo.svg" alt="FAQ Platform" /></div>
        <div class="brand-text">
          <strong>FAQ Platform</strong>
          <span>自助门户</span>
        </div>
      </div>
      <el-menu :default-active="active" router class="nav-menu">
        <div v-for="group in menuGroups" :key="group.title" class="nav-group">
          <span class="nav-group-title">{{ group.title }}</span>
          <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
            <span class="nav-dot" />
            <template #title>{{ item.label }}</template>
          </el-menu-item>
        </div>
      </el-menu>
      <div class="aside-foot">
        <span class="plan-name">{{ isDemo ? '演示账套 · 只读' : planLabel }}</span>
        <el-button v-if="!isDemo" link type="primary" @click="router.push('/billing')">升级</el-button>
      </div>
    </aside>

    <div class="main-panel">
      <header class="topbar">
        <div class="topbar-title">
          <el-button v-if="isMobile" text class="nav-toggle" aria-label="打开导航" @click="drawerOpen = true">
            <span class="burger" aria-hidden="true"><i /><i /><i /></span>
          </el-button>
          <span class="crumb">自助门户</span>
          <span v-if="!isMobile" class="sep">/</span>
          <strong>{{ title }}</strong>
        </div>
        <div class="topbar-right">
          <el-tag v-if="isDemo" size="small" type="info" effect="dark">演示 · 只读</el-tag>
          <el-tag v-else-if="planLabel" size="small" type="warning" effect="plain">{{ planLabel }}</el-tag>
          <span v-if="tenantName && !isMobile" class="tenant">{{ tenantName }}</span>
          <el-dropdown @command="logout">
            <span class="user">{{ store.me?.maskedPhone }}</span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <main class="content">
        <div v-if="isDemo" class="demo-notice">
          <span>当前是演示账套，所有写操作都会被拒绝；注册自己的账号后可使用完整功能。</span>
          <el-button link type="primary" @click="logout">退出演示并注册</el-button>
        </div>
        <router-view />
      </main>
    </div>

    <el-drawer v-model="drawerOpen" direction="ltr" size="252px" :with-header="false" class="nav-drawer">
      <div class="brand">
        <div class="brand-mark"><img src="/logo.svg" alt="FAQ Platform" /></div>
        <div class="brand-text">
          <strong>FAQ Platform</strong>
          <span>自助门户</span>
        </div>
      </div>
      <el-menu :default-active="active" router class="nav-menu" @select="drawerOpen = false">
        <div v-for="group in menuGroups" :key="group.title" class="nav-group">
          <span class="nav-group-title">{{ group.title }}</span>
          <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
            <span class="nav-dot" />
            <template #title>{{ item.label }}</template>
          </el-menu-item>
        </div>
      </el-menu>
    </el-drawer>
  </div>
</template>

<style scoped>
.console-shell {
  display: flex;
  min-height: 100vh;
  background: var(--faq-bg-page);
}

/* 侧栏：与管理台同一套深色底、同一档菜单密度 */
.aside {
  width: var(--faq-sidebar-width);
  flex: 0 0 var(--faq-sidebar-width);
  display: flex;
  flex-direction: column;
  background: var(--faq-sidebar-bg);
  color: var(--faq-sidebar-text);
  position: sticky;
  top: 0;
  height: 100vh;
}

.brand {
  display: flex;
  gap: var(--faq-space-3);
  align-items: center;
  padding: var(--faq-space-4) var(--faq-space-4) var(--faq-space-3);
}

.brand-mark {
  width: 34px;
  height: 34px;
  border-radius: var(--faq-radius-md);
  background: var(--faq-bg-card);
  display: grid;
  place-items: center;
  overflow: hidden;
  flex: none;
}

.brand-mark img {
  width: 100%;
  height: 100%;
  display: block;
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: var(--faq-lh-tight);
}

.brand-text strong {
  color: var(--faq-sidebar-strong);
  font-size: var(--faq-font-base);
  font-weight: 600;
}

.brand-text span {
  color: var(--faq-sidebar-muted);
  font-size: var(--faq-font-xs);
}

.nav-menu {
  flex: 1;
  border-right: none;
  background: transparent;
  padding: var(--faq-space-2) 0;
  overflow-y: auto;
}

.nav-menu :deep(.el-menu-item) {
  height: 38px;
  line-height: 38px;
  margin: 2px var(--faq-space-2);
  padding-left: var(--faq-space-3) !important;
  border-radius: var(--faq-radius-control);
  color: var(--faq-sidebar-text);
  font-size: var(--faq-font-base);
  transition:
    background-color 0.15s ease,
    color 0.15s ease;
}

.nav-menu :deep(.el-menu-item:hover) {
  background: var(--faq-sidebar-hover);
  color: var(--faq-bg-card);
}

.nav-menu :deep(.el-menu-item.is-active) {
  background: var(--faq-sidebar-active);
  color: var(--faq-bg-card);
  font-weight: 600;
  box-shadow: inset 2px 0 0 var(--faq-sidebar-active-bar);
}

.nav-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
  opacity: 0.5;
  margin-right: var(--faq-space-2);
}

.nav-group + .nav-group {
  margin-top: var(--faq-space-1);
}

.nav-group-title {
  display: block;
  padding: var(--faq-space-2) var(--faq-space-4) var(--faq-space-1);
  color: var(--faq-sidebar-muted);
  font-size: var(--faq-font-xs);
  letter-spacing: 0.06em;
}

.aside-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--faq-space-2);
  padding: var(--faq-space-2) var(--faq-space-4);
  border-top: 1px solid var(--faq-sidebar-divider);
  font-size: var(--faq-font-xs);
  color: var(--faq-sidebar-muted);
}

.plan-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.main-panel {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.topbar {
  height: var(--faq-topbar-height);
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--faq-space-3);
  padding: 0 var(--faq-space-6);
  background: rgba(255, 255, 255, 0.88);
  backdrop-filter: saturate(180%) blur(8px);
  border-bottom: 1px solid var(--faq-border);
  position: sticky;
  top: 0;
  z-index: var(--faq-z-sticky);
}

.topbar-title {
  display: flex;
  align-items: center;
  gap: var(--faq-space-2);
  min-width: 0;
  font-size: var(--faq-font-base);
  color: var(--faq-text);
}

.topbar-title strong {
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.crumb {
  color: var(--faq-text-tertiary);
}

.sep {
  color: var(--faq-text-disabled);
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: var(--faq-space-3);
  flex: none;
  font-size: var(--faq-font-sm);
}

.tenant {
  color: var(--faq-text-secondary);
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user {
  cursor: pointer;
  color: var(--faq-text);
  font-variant-numeric: tabular-nums;
}

.user:hover {
  color: var(--faq-primary);
}

.content {
  flex: 1;
  min-width: 0;
  padding: var(--faq-space-6);
  max-width: var(--faq-content-max);
  width: 100%;
}

.trial-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--faq-space-3);
  margin-bottom: var(--faq-space-4);
  padding: var(--faq-space-2) var(--faq-space-3);
  border: 1px solid var(--faq-warning-border);
  border-radius: var(--faq-radius-md);
  background: var(--faq-warning-bg);
  color: var(--faq-warning);
  font-size: var(--faq-font-sm);
}

/* 演示态用中性蓝而不是警示黄：不是故障，只是权限受限 */
.demo-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--faq-space-3);
  margin-bottom: var(--faq-space-4);
  padding: var(--faq-space-2) var(--faq-space-3);
  border: 1px solid var(--faq-primary-border, var(--faq-border));
  border-radius: var(--faq-radius-md);
  background: var(--faq-primary-soft, var(--faq-bg-fill));
  color: var(--faq-text-secondary);
  font-size: var(--faq-font-sm);
}

/* 手机端汉堡：不引图标包，三条线用 CSS 画 */
.nav-toggle {
  padding: 0 var(--faq-space-1);
  color: var(--faq-text-secondary);
}

.burger {
  display: inline-flex;
  flex-direction: column;
  justify-content: center;
  gap: 4px;
  width: 16px;
  height: 16px;
}

.burger i {
  display: block;
  height: 1.5px;
  border-radius: 1px;
  background: currentColor;
}

@media (max-width: 900px) {
  .topbar {
    padding: 0 var(--faq-space-4);
  }

  .content {
    padding: var(--faq-space-4) var(--faq-space-3);
  }
}
</style>