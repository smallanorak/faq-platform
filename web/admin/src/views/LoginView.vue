<template>
  <div class="login-page">
    <div class="login-card">
      <div class="brand">
        <div class="brand-mark">F</div>
        <div>
          <h1>FAQ Platform</h1>
          <p>平台管理台</p>
        </div>
      </div>

      <el-alert type="info" :closable="false" show-icon class="login-tip">
        <template #title>使用管理账号登录</template>
        登录后自动获得租户管理权限，可维护 FAQ、话术、敏感词、统计与 WebHook。
      </el-alert>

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

      <div class="login-foot">
        账号密码由运维在服务器环境变量里配置（FAQ_ADMIN_LOGIN_USERNAME / FAQ_ADMIN_LOGIN_PASSWORD）。
        登录状态只保留在当前浏览器会话，关闭标签页即退出。
      </div>
    </div>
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