<template>
  <div class="login-page">
    <section class="login-brand">
      <div class="login-logo">
        <span class="brand-mark small"><img src="/logo.svg" alt="FAQ Platform" /></span>
        <span>FAQ Platform</span>
      </div>

      <div class="login-brand-body">
        <h1>一次接入，即可实现<br />FAQ + 智能客服</h1>
        <p>不用自己开发问答系统。</p>
        <ul class="login-points">
          <li><strong>知识库</strong><span>FAQ、文档、话术统一维护</span></li>
          <li><strong>智能客服</strong><span>命中即答，未命中交给模型</span></li>
          <li><strong>接入</strong><span>标准接口，拿到地址就能用</span></li>
        </ul>
      </div>

      <div class="login-brand-foot">多租户 · 公有云 / 私有化 · MIT 开源</div>
    </section>

    <section class="login-panel">
      <div class="login-form">
        <h2>登录管理台</h2>
        <p class="login-sub">维护知识库、话术与租户，查看接入与用量。</p>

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