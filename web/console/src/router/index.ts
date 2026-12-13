import { createRouter, createWebHashHistory } from 'vue-router'
import { useUserStore } from '@/stores/user'

const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/login', name: 'login', component: () => import('@/views/LoginView.vue'), meta: { public: true } },
    {
      path: '/',
      component: () => import('@/layouts/ConsoleLayout.vue'),
      children: [
        { path: '', redirect: '/dashboard' },
        {
          path: 'onboarding',
          name: 'onboarding',
          component: () => import('@/views/OnboardingView.vue'),
          meta: { title: '开通引导' }
        },
        { path: 'dashboard', component: () => import('@/views/DashboardView.vue'), meta: { title: '概览' } },
        { path: 'access', component: () => import('@/views/AccessView.vue'), meta: { title: '接入管理' } },
        { path: 'faq', component: () => import('@/views/FaqView.vue'), meta: { title: 'FAQ 管理' } },
        { path: 'faq/import', component: () => import('@/views/DocImportView.vue'), meta: { title: '文档导入' } },
        { path: 'model', component: () => import('@/views/ModelView.vue'), meta: { title: '模型设置' } },
        { path: 'sensitive', component: () => import('@/views/SensitiveView.vue'), meta: { title: '敏感词' } },
        { path: 'usage', component: () => import('@/views/UsageView.vue'), meta: { title: '用量统计' } },
        { path: 'billing', component: () => import('@/views/BillingView.vue'), meta: { title: '费用管理' } },
        { path: 'settings', component: () => import('@/views/SettingsView.vue'), meta: { title: '账号设置' } }
      ]
    },
    // 未知路径回概览：手册或旧链接拼错时不要停在空白壳子上
    { path: '/:pathMatch(.*)*', redirect: '/dashboard' }
  ]
})

router.beforeEach(async (to) => {
  const store = useUserStore()
  if (to.meta.public) return true
  const me = await store.load()
  if (!me) return { path: '/login', query: { redirect: to.fullPath } }
  // 开通引导只做首次落地页，不阻断接入、导入等引导内动作
  if (!me.onboarded && to.path === '/dashboard') return { path: '/onboarding' }
  return true
})

export default router
