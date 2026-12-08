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
        <template #title>两类令牌对应两类权限</template>
        租户管理令牌用于 FAQ、话术、统计、WebHook；平台治理令牌用于租户、套餐、接入凭据、管理令牌与全量用量。
      </el-alert>

      <el-form :model="form" label-position="top" @submit.prevent="submit">
        <el-form-item label="租户管理令牌">
          <el-input
            v-model="form.adminToken"
            placeholder="local-admin-token"
            autocomplete="off"
            clearable
            show-password
          />
          <div class="field-tip">请求头 X-Admin-Token，只能操作当前租户数据。</div>
        </el-form-item>
        <el-form-item label="平台治理令牌">
          <el-input
            v-model="form.platformToken"
            placeholder="local-platform-token"
            autocomplete="off"
            clearable
            show-password
          />
          <div class="field-tip">请求头 X-Platform-Token，可跨租户治理，请只在受信设备使用。</div>
        </el-form-item>

        <el-button type="primary" size="large" class="login-submit" :loading="submitting" @click="submit">
          进入管理台
        </el-button>
      </el-form>

      <div class="login-foot">
        至少填写一个令牌。令牌仅保存在当前浏览器会话，关闭标签页即清除。
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { auth } from '@/stores/auth'

const router = useRouter()
const submitting = ref(false)
const form = reactive({ adminToken: '', platformToken: '' })

function submit() {
  if (!form.adminToken.trim() && !form.platformToken.trim()) {
    ElMessage.warning('至少填写一个令牌')
    return
  }
  submitting.value = true
  auth.signIn(form.adminToken, form.platformToken)
  submitting.value = false
  ElMessage.success(auth.hasAdmin ? '已进入租户管理视角' : '已进入平台治理视角')
  router.replace(auth.hasAdmin ? '/faq' : '/apps')
}
</script>
