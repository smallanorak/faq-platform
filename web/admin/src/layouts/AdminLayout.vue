<template>
  <div class="admin-shell">
    <aside class="sidebar" :class="{ collapsed }">
      <div class="sidebar-brand">
        <div class="brand-mark small"><img src="/logo.svg" alt="FAQ Platform" /></div>
        <div v-show="!collapsed" class="brand-text">
          <strong>FAQ Platform</strong>
          <span>管理台</span>
        </div>
      </div>

      <el-scrollbar class="nav-scroll">
        <el-menu :default-active="route.path" :collapse="collapsed" router class="nav-menu">
          <template v-for="group in visibleGroups" :key="group.title">
            <div v-show="!collapsed" class="nav-group">{{ group.title }}</div>
            <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
              <span class="nav-dot" />
              <template #title>{{ item.label }}</template>
            </el-menu-item>
          </template>
        </el-menu>
      </el-scrollbar>

      <div class="sidebar-foot">
        <el-button text class="collapse-btn" @click="collapsed = !collapsed">
          {{ collapsed ? '展开' : '收起导航' }}
        </el-button>
      </div>
    </aside>

    <div class="main-panel">
      <header class="topbar">
        <div class="topbar-title">
          <span class="crumb">管理台</span>
          <span class="sep">/</span>
          <strong>{{ route.meta.title }}</strong>
        </div>
        <div class="topbar-right">
          <el-tag v-if="auth.hasAdmin" type="success" effect="plain">租户管理</el-tag>
          <el-tag v-if="auth.hasPlatform" type="warning" effect="plain">平台治理</el-tag>
          <el-button text @click="logout">退出</el-button>
        </div>
      </header>

      <main class="content">
        <router-view v-slot="{ Component }">
          <component :is="Component" />
        </router-view>
      </main>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { auth } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const collapsed = ref(false)

const groups = [
  {
    title: '内容运营',
    scope: 'admin',
    items: [
      { path: '/faq', label: 'FAQ 管理' },
      { path: '/phrases', label: '常用语' },
      { path: '/todo', label: '未命中待办' },
      { path: '/synonyms', label: '同义问法' },
      { path: '/sensitive', label: '敏感词库' }
    ]
  },
  {
    title: '模型与集成',
    scope: 'admin',
    items: [
      { path: '/llm', label: '生成设置' },
      { path: '/webhooks', label: 'WebHook' }
    ]
  },
  {
    title: '数据',
    scope: 'admin',
    items: [{ path: '/stats', label: '调用统计' }]
  },
  {
    title: '平台治理',
    scope: 'platform',
    items: [
      { path: '/tenants', label: '租户管理' },
      { path: '/plans', label: '套餐规则' },
      { path: '/apps', label: '接入凭据' },
      { path: '/tokens', label: '管理令牌' },
      { path: '/usage', label: '租户用量' }
    ]
  },
  {
    title: '安全',
    scope: 'any',
    items: [{ path: '/audit', label: '审计日志' }]
  }
] as const

const visibleGroups = computed(() =>
  groups.filter((group) => {
    if (group.scope === 'admin') return auth.hasAdmin
    if (group.scope === 'platform') return auth.hasPlatform
    return auth.hasAny
  })
)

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
