import { createRouter, createWebHistory } from 'vue-router'
import { auth } from '@/stores/auth'

declare module 'vue-router' {
  interface RouteMeta {
    scope?: 'admin' | 'platform' | 'any'
    title?: string
  }
}

const router = createRouter({
  // 跟随构建基址：/admin/ 或部署时传入的 /faq/admin/，避免登录后路径漂移出前缀
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    { path: '/login', name: 'login', component: () => import('@/views/LoginView.vue'), meta: { title: '登录' } },
    {
      path: '/',
      component: () => import('@/layouts/AdminLayout.vue'),
      redirect: () => (auth.hasAdmin ? '/faq' : auth.hasPlatform ? '/apps' : '/login'),
      children: [
        { path: 'faq', name: 'faq', component: () => import('@/views/FaqView.vue'), meta: { scope: 'admin', title: 'FAQ 管理' } },
        { path: 'phrases', name: 'phrases', component: () => import('@/views/PhraseView.vue'), meta: { scope: 'admin', title: '常用语' } },
        { path: 'stats', name: 'stats', component: () => import('@/views/StatView.vue'), meta: { scope: 'admin', title: '统计' } },
        { path: 'todo', name: 'todo', component: () => import('@/views/TodoView.vue'), meta: { scope: 'admin', title: '未命中待办' } },
        { path: 'synonyms', name: 'synonyms', component: () => import('@/views/SynonymView.vue'), meta: { scope: 'admin', title: '同义问法' } },
        { path: 'sensitive', name: 'sensitive', component: () => import('@/views/SensitiveView.vue'), meta: { scope: 'admin', title: '敏感词库' } },
        { path: 'llm', name: 'llm', component: () => import('@/views/LlmView.vue'), meta: { scope: 'admin', title: '生成设置' } },
        { path: 'webhooks', name: 'webhooks', component: () => import('@/views/WebhookView.vue'), meta: { scope: 'admin', title: 'WebHook' } },
        { path: 'audit', name: 'audit', component: () => import('@/views/AuditView.vue'), meta: { scope: 'any', title: '审计' } },
        { path: 'tenants', name: 'tenants', component: () => import('@/views/TenantView.vue'), meta: { scope: 'platform', title: '租户管理' } },
        { path: 'plans', name: 'plans', component: () => import('@/views/PlanView.vue'), meta: { scope: 'platform', title: '套餐规则' } },
        { path: 'apps', name: 'apps', component: () => import('@/views/AppView.vue'), meta: { scope: 'platform', title: '接入凭据' } },
        { path: 'tokens', name: 'tokens', component: () => import('@/views/TokenView.vue'), meta: { scope: 'platform', title: '管理令牌' } },
        { path: 'usage', name: 'usage', component: () => import('@/views/UsageView.vue'), meta: { scope: 'platform', title: '租户用量' } },
        { path: 'sms', name: 'sms', component: () => import('@/views/SmsView.vue'), meta: { scope: 'platform', title: '短信通道' } }
      ]
    },
    { path: '/:pathMatch(.*)*', redirect: '/' }
  ]
})

router.beforeEach((to) => {
  if (to.meta.scope === 'admin' && !auth.hasAdmin) return '/login'
  if (to.meta.scope === 'platform' && !auth.hasPlatform) return '/login'
  if (to.meta.scope === 'any' && !auth.hasAny) return '/login'
  if (to.name === 'login' && auth.hasAny) return auth.hasAdmin ? '/faq' : '/apps'
  return true
})

router.afterEach((to) => {
  document.title = `${to.meta.title || '管理台'} · FAQ Platform`
})

export default router
