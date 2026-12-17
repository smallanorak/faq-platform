<template>
  <div class="admin-shell">
    <aside v-if="!isMobile" class="sidebar" :class="{ collapsed }">
      <div class="sidebar-brand">
        <div class="brand-mark small"><img src="/logo.svg" alt="FAQ Platform" /></div>
        <div v-show="!collapsed" class="brand-text">
          <strong>FAQ Platform</strong>
          <span>管理台</span>
        </div>
      </div>

      <el-scrollbar class="nav-scroll">
        <el-menu v-show="!collapsed" :default-active="route.path" router class="nav-menu">
          <template v-for="group in visibleGroups" :key="group.title">
            <div class="nav-group">{{ group.title }}</div>
            <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
              <span class="nav-dot" />
              <template #title>{{ item.label }}</template>
            </el-menu-item>
          </template>
        </el-menu>

        <!-- 收起状态：Element 折叠菜单需要图标，这里用首字方块兜底，悬停给全名 -->
        <nav v-show="collapsed" class="nav-rail">
          <el-tooltip
            v-for="item in flatItems"
            :key="item.path"
            :content="item.label"
            placement="right"
            :show-after="200"
          >
            <router-link
              :to="item.path"
              class="nav-rail-item"
              :class="{ 'is-active': route.path === item.path }"
              :aria-label="item.label"
            >
              {{ item.rail }}
            </router-link>
          </el-tooltip>
        </nav>
      </el-scrollbar>

      <div class="sidebar-foot">
        <el-button text class="collapse-btn" @click="toggleNav">
          {{ collapsed ? '展开' : '收起导航' }}
        </el-button>
      </div>
    </aside>

    <div class="main-panel">
      <header class="topbar">
        <div class="topbar-title">
          <el-button v-if="isMobile" text class="nav-toggle" aria-label="打开导航" @click="drawerOpen = true">
            <span class="burger" aria-hidden="true"><i /><i /><i /></span>
          </el-button>
          <span class="crumb">管理台</span>
          <span class="sep">/</span>
          <strong>{{ route.meta.title }}</strong>
        </div>
        <div class="topbar-right">
          <span v-if="auth.hasAdmin" class="role-badge">租户管理员</span>
          <span v-if="auth.hasPlatform" class="role-badge is-platform">平台治理</span>
          <el-button text @click="logout">退出</el-button>
        </div>
      </header>

      <main class="content">
        <router-view v-slot="{ Component }">
          <component :is="Component" />
        </router-view>
      </main>
    </div>

    <!-- 手机端：侧栏收起为抽屉，避免 64px 的巷道挤掉表格宽度 -->
    <el-drawer v-model="drawerOpen" direction="ltr" size="252px" :with-header="false" class="nav-drawer">
      <div class="drawer-brand">
        <div class="brand-mark small"><img src="/logo.svg" alt="FAQ Platform" /></div>
        <div class="brand-text">
          <strong>FAQ Platform</strong>
          <span>管理台</span>
        </div>
      </div>
      <nav class="drawer-nav">
        <template v-for="group in visibleGroups" :key="group.title">
          <div class="nav-group">{{ group.title }}</div>
          <router-link
            v-for="item in group.items"
            :key="item.path"
            :to="item.path"
            class="drawer-link"
            :class="{ 'is-active': route.path === item.path }"
          >
            {{ item.label }}
          </router-link>
        </template>
      </nav>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { auth } from '@/stores/auth'

const route = useRoute()
const router = useRouter()

// 窄屏自动收起，宽屏自动展开；用户手动点过后不被自动逻辑覆盖，直到下次跨断点
// 1280 是 FAQ 列表全部列能放下的临界宽度（侧栏 224 + 内容 1168）
const compactQuery = window.matchMedia('(max-width: 1280px)')
const collapsed = ref(compactQuery.matches)
let manual = false

// 768 以下连 64px 巷道都嫌挤，侧栏整体换成抽屉
const mobileQuery = window.matchMedia('(max-width: 768px)')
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

function syncCompact() {
  if (!manual) collapsed.value = compactQuery.matches
}

function onBreakpointChange() {
  manual = false
  syncCompact()
}

compactQuery.addEventListener('change', onBreakpointChange)
onBeforeUnmount(() => compactQuery.removeEventListener('change', onBreakpointChange))

function toggleNav() {
  manual = true
  collapsed.value = !collapsed.value
}

type NavItem = { path: string; label: string; rail: string }
type NavGroup = { title: string; scope: 'admin' | 'platform' | 'any'; items: NavItem[] }

const groups: NavGroup[] = [
  {
    title: '内容运营',
    scope: 'admin',
    items: [
      { path: '/faq', label: 'FAQ 管理', rail: 'FAQ' },
      { path: '/phrases', label: '常用语', rail: '话术' },
      { path: '/todo', label: '未命中待办', rail: '待办' },
      { path: '/synonyms', label: '同义问法', rail: '同义' },
      { path: '/sensitive', label: '敏感词库', rail: '敏感' }
    ]
  },
  {
    title: '模型与集成',
    scope: 'admin',
    items: [
      { path: '/llm', label: '生成设置', rail: '模型' },
      { path: '/webhooks', label: 'WebHook', rail: '回调' }
    ]
  },
  {
    title: '数据',
    scope: 'admin',
    items: [{ path: '/stats', label: '调用统计', rail: '统计' }]
  },
  {
    title: '平台治理',
    scope: 'platform',
    items: [
      { path: '/tenants', label: '租户管理', rail: '租户' },
      { path: '/plans', label: '套餐规则', rail: '套餐' },
      { path: '/apps', label: '接入凭据', rail: '凭据' },
      { path: '/tokens', label: '管理令牌', rail: '令牌' },
      { path: '/usage', label: '租户用量', rail: '用量' },
      { path: '/sms', label: '短信通道', rail: '短信' }
    ]
  },
  {
    title: '安全',
    scope: 'any',
    items: [{ path: '/audit', label: '审计日志', rail: '审计' }]
  }
]

const visibleGroups = computed(() =>
  groups.filter((group) => {
    if (group.scope === 'admin') return auth.hasAdmin
    if (group.scope === 'platform') return auth.hasPlatform
    return auth.hasAny
  })
)

const flatItems = computed(() => visibleGroups.value.flatMap((group) => group.items))

async function logout() {
  try {
    await ElMessageBox.confirm('退出后需要重新输入账号密码，确认退出？', '退出管理台', { type: 'warning' })
  } catch {
    return
  }
  try {
    // 顺带吊销服务端会话，避免关掉页面后令牌还能用
    await fetch('/api/v1/admin/auth/logout', {
      method: 'POST',
      headers: { 'X-Admin-Token': auth.adminToken }
    })
  } catch {
    /* 网络异常不阻塞本地退出 */
  }
  auth.signOut()
  router.replace('/login')
}
</script>
