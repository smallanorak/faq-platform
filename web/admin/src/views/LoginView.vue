<template>
  <div class="login-page">
    <section class="login-brand">
      <div class="login-logo">
        <span class="brand-mark small"><img src="/logo.svg" alt="FAQ Platform" /></span>
        <span>FAQ Platform</span>
      </div>

      <div class="login-brand-body">
        <h1>让知识库自己回答</h1>
        <p>一套知识库，接住官网、公众号、企业微信和自研系统里的重复提问。</p>
        <ul class="login-points">
          <li><strong>命中即答</strong><span>FAQ 与同义问法匹配，毫秒级返回</span></li>
          <li><strong>未命中兜底</strong><span>大模型接管，话术与敏感词双层过滤</span></li>
          <li><strong>可接入</strong><span>签名接口与 OpenAI 兼容网关，改个 base_url 就能挂</span></li>
        </ul>
      </div>

      <div class="login-brand-foot">多租户 FAQ 中台 · 管理台</div>
    </section>

    <section class="login-panel">
      <div class="login-form">
        <h2>登录管理台</h2>
        <p class="login-sub">使用管理账号登录，可维护 FAQ、话术、敏感词与接入凭据。</p>

        <el-form :model="form" label-position="top" @submit.prevent="submit">
          <el-form-item label="账号">
            <el-input
              v-model="form.username"
              placeholder="admin"
              autocomplete="username"
              clearable
              @keyup.enter="submit"
            />
          </el-form-item>
          <el-form-item label="密码">
            <el-input
              v-model="form.password"
              type="password"
              placeholder="请输入密码"
              autocomplete="current-password"
              show-password
              @keyup.enter="submit"
            />
          </el-form-item>

          <el-button type="primary" size="large" class="login-submit" :loading="submitting" @click="submit">
            登录
          </el-button>
        </el-form>

        <p class="login-hint">
          账号密码由运维在服务器环境变量配置（FAQ_ADMIN_LOGIN_USERNAME / FAQ_ADMIN_LOGIN_PASSWORD）。
        </p>
        <p class="login-session">登录状态只保留在当前浏览器会话，关闭标签页即退出。</p>
      </div>

      <footer class="login-foot">FAQ Platform 管理台</footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { auth } from '@/stores/auth'
import { request, notifyError } from '@/api/http'

interface LoginResult {
  token: string
  username: string
  tenantId: number
  role: string
  platformToken?: string | null
}

const router = useRouter()
const submitting = ref(false)
const form = reactive({ username: 'admin', password: '' })

async function submit() {
  if (submitting.value) return
  if (!form.username.trim() || !form.password.trim()) {
    ElMessage.warning('请填写账号和密码')
    return
  }
  submitting.value = true
  try {
    const data = await request<LoginResult>({
      url: '/api/v1/admin/auth/login',
      method: 'post',
      body: { username: form.username.trim(), password: form.password }
    })
    auth.signIn(data.token, data.platformToken || '')
    ElMessage.success(`欢迎，${data.username}`)
    router.replace('/faq')
  } catch (error) {
    notifyError(error, '登录失败：')
  } finally {
    submitting.value = false
  }
}
</script>