<script setup lang="ts">
import { reactive, ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { useRouter } from 'vue-router'
import { request } from '@/utils/request'
import { useUserStore } from '@/stores/user'
import { accessModeLabel, planLabel } from '@/utils/labels'

const router = useRouter()
const userStore = useUserStore()

/** 与顶部一致：旧数据里「手机号掩码 的知识库」这类自动名不展示 */
const tenantName = computed(() => {
  const name = userStore.me?.tenantName?.trim()
  return !name || name.includes('****') ? '我的知识库' : name
})

const form = reactive({ oldPassword: '', newPassword: '', confirm: '' })
const saving = ref(false)

async function changePassword() {
  if (form.newPassword.length < 8) {
    ElMessage.warning('新口令至少 8 位')
    return
  }
  if (form.newPassword !== form.confirm) {
    ElMessage.warning('两次输入不一致')
    return
  }
  saving.value = true
  try {
    await request({ url: '/auth/password', method: 'put', data: { oldPassword: form.oldPassword, newPassword: form.newPassword } })
    ElMessage.success('口令已修改，请重新登录')
    await userStore.logout()
    router.replace('/login')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">账号设置</h2>
    <p class="page-sub">一个账号对应一个租户；租户下所有凭据共享同一份额度与词库。</p>

    <el-row :gutter="18">
      <el-col :xs="24" :sm="10">
        <el-card>
          <template #header><b>账号信息</b></template>
          <el-descriptions :column="1" border>
            <el-descriptions-item label="租户">{{ tenantName }}</el-descriptions-item>
            <el-descriptions-item label="租户编码">{{ userStore.me?.tenantCode }}</el-descriptions-item>
            <el-descriptions-item label="手机号">{{ userStore.me?.maskedPhone }}</el-descriptions-item>
            <el-descriptions-item label="使用模式">{{ accessModeLabel(userStore.me?.mode) }}</el-descriptions-item>
            <el-descriptions-item label="当前套餐">{{ planLabel(userStore.me?.planCode) }}</el-descriptions-item>
          </el-descriptions>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="14">
        <el-card>
          <template #header><b>修改口令</b></template>
          <el-form label-position="top" style="max-width: 420px">
            <el-form-item label="原口令">
              <el-input v-model="form.oldPassword" type="password" show-password />
            </el-form-item>
            <el-form-item label="新口令（8-64 位）">
              <el-input v-model="form.newPassword" type="password" show-password />
            </el-form-item>
            <el-form-item label="确认新口令">
              <el-input v-model="form.confirm" type="password" show-password />
            </el-form-item>
          </el-form>
          <el-button type="primary" :loading="saving" @click="changePassword">保存并重新登录</el-button>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>
