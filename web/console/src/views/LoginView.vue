<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { request } from '@/utils/request'
import { useUserStore } from '@/stores/user'

const router = useRouter()
const route = useRoute()
const store = useUserStore()
const tab = ref<'login' | 'register'>('login')
const loginMode = ref<'password' | 'sms'>('password')
const loading = ref(false)
const countdown = ref(0)
const resetCountdown = ref(0)
const devCode = ref('')
const resetVisible = ref(false)

const login = reactive({ phone: '', password: '', smsCode: '' })
const register = reactive({ phone: '', smsCode: '', password: '', tenantName: '' })
const reset = reactive({ phone: '', smsCode: '', newPassword: '', confirmPassword: '' })

function tick() {
  countdown.value = 60
  const timer = setInterval(() => {
    countdown.value -= 1
    if (countdown.value <= 0) clearInterval(timer)
  }, 1000)
}

function tickReset() {
  resetCountdown.value = 60
  const timer = setInterval(() => {
    resetCountdown.value -= 1
    if (resetCountdown.value <= 0) clearInterval(timer)
  }, 1000)
}

async function sendCode(scene: 'LOGIN' | 'REGISTER', phone: string) {
  if (countdown.value > 0) return
  if (!/^1[3-9]\d{9}$/.test(phone)) {
    ElMessage.warning('请先填写正确的手机号')
    return
  }
  const result = await request<{ ttlSeconds: number; devCode?: string }>({
    url: '/auth/sms/send',
    method: 'post',
    data: { phone, scene }
  })
  devCode.value = result.devCode || ''
  ElMessage.success(devCode.value ? `验证码（开发环境）：${devCode.value}` : '验证码已发送')
  tick()
}

async function sendResetCode() {
  if (resetCountdown.value > 0) return
  if (!/^1[3-9]\d{9}$/.test(reset.phone)) {
    ElMessage.warning('请先填写正确的手机号')
    return
  }
  const result = await request<{ ttlSeconds: number; devCode?: string }>({
    url: '/auth/sms/send',
    method: 'post',
    data: { phone: reset.phone, scene: 'RESET' }
  })
  devCode.value = result.devCode || ''
  ElMessage.success(devCode.value ? `验证码（开发环境）：${devCode.value}` : '验证码已发送')
  tickReset()
}

function openReset() {
  reset.phone = login.phone
  reset.smsCode = ''
  reset.newPassword = ''
  reset.confirmPassword = ''
  resetVisible.value = true
}

async function submitReset() {
  if (!/^1[3-9]\d{9}$/.test(reset.phone)) {
    ElMessage.warning('请填写正确的手机号')
    return
  }
  if (reset.newPassword.length < 8) {
    ElMessage.warning('新口令至少 8 位')
    return
  }
  if (reset.newPassword !== reset.confirmPassword) {
    ElMessage.warning('两次输入的口令不一致')
    return
  }
  loading.value = true
  try {
    await request({
      url: '/auth/reset-password',
      method: 'post',
      data: { phone: reset.phone, smsCode: reset.smsCode, newPassword: reset.newPassword }
    })
    resetVisible.value = false
    login.phone = reset.phone
    login.password = ''
    loginMode.value = 'password'
    tab.value = 'login'
    ElMessage.success('口令已重置，请用新口令登录')
  } finally {
    loading.value = false
  }
}

async function submitLogin() {
  loading.value = true
  try {
    await store.login({
      phone: login.phone,
      password: loginMode.value === 'password' ? login.password : undefined,
      smsCode: loginMode.value === 'sms' ? login.smsCode : undefined
    })
    await router.push((route.query.redirect as string) || '/dashboard')
  } finally {
    loading.value = false
  }
}

async function submitRegister() {
  loading.value = true
  try {
    const password = register.password.trim()
    const tenantName = register.tenantName.trim()
    await store.register({
      phone: register.phone,
      smsCode: register.smsCode,
      ...(password ? { password } : {}),
      ...(tenantName ? { tenantName } : {})
    })
    ElMessage.success('注册成功，已开通 14 天试用')
    await router.push('/onboarding')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="auth-page">
    <div class="auth-card">
      <div class="auth-brand">
        <div class="logo">FAQ</div>
        <div>
          <h1>FAQ Platform</h1>
          <p>自助门户 · 注册即开通试用</p>
        </div>
      </div>

      <el-tabs v-model="tab">
        <el-tab-pane label="登录" name="login">
          <el-radio-group v-model="loginMode" size="small" style="margin-bottom: 14px">
            <el-radio-button value="password">口令登录</el-radio-button>
            <el-radio-button value="sms">验证码登录</el-radio-button>
          </el-radio-group>
          <el-form label-position="top" @submit.prevent="submitLogin">
            <el-form-item label="手机号">
              <el-input v-model="login.phone" maxlength="11" placeholder="11 位手机号" />
            </el-form-item>
            <el-form-item v-if="loginMode === 'password'" label="口令">
              <el-input v-model="login.password" type="password" show-password placeholder="至少 8 位" />
            </el-form-item>
            <el-form-item v-else label="验证码">
              <div class="code-row">
                <el-input v-model="login.smsCode" maxlength="6" placeholder="6 位验证码" />
                <el-button :disabled="countdown > 0" @click="sendCode('LOGIN', login.phone)">
                  {{ countdown > 0 ? `${countdown}s` : '获取验证码' }}
                </el-button>
              </div>
            </el-form-item>
            <el-button type="primary" native-type="submit" :loading="loading" class="submit">登录</el-button>
            <div class="login-hint">
              <el-link type="primary" :underline="false" @click="openReset">忘记口令？用短信重置</el-link>
            </div>
          </el-form>
        </el-tab-pane>

        <el-tab-pane label="注册" name="register">
          <el-form label-position="top" @submit.prevent="submitRegister">
            <el-form-item label="手机号">
              <el-input v-model="register.phone" maxlength="11" placeholder="11 位手机号" />
            </el-form-item>
            <el-form-item label="验证码">
              <div class="code-row">
                <el-input v-model="register.smsCode" maxlength="6" placeholder="6 位验证码" />
                <el-button :disabled="countdown > 0" @click="sendCode('REGISTER', register.phone)">
                  {{ countdown > 0 ? `${countdown}s` : '获取验证码' }}
                </el-button>
              </div>
            </el-form-item>
            <el-form-item label="口令（可空，空表示只用验证码登录）">
              <el-input v-model="register.password" type="password" show-password placeholder="至少 8 位" />
            </el-form-item>
            <el-form-item label="租户名称（可空，默认用手机号后四位）">
              <el-input v-model="register.tenantName" maxlength="64" placeholder="例如：青岛某某科技" />
            </el-form-item>
            <el-button type="primary" native-type="submit" :loading="loading" class="submit">注册并开通</el-button>
          </el-form>
        </el-tab-pane>
      </el-tabs>
    </div>

    <el-dialog v-model="resetVisible" title="重置口令" width="380px" append-to-body>
      <el-form label-position="top" @submit.prevent="submitReset">
        <el-form-item label="手机号">
          <el-input v-model="reset.phone" maxlength="11" placeholder="11 位手机号" />
        </el-form-item>
        <el-form-item label="验证码">
          <div class="code-row">
            <el-input v-model="reset.smsCode" maxlength="6" placeholder="6 位验证码" />
            <el-button :disabled="resetCountdown > 0" @click="sendResetCode">
              {{ resetCountdown > 0 ? `${resetCountdown}s` : '获取验证码' }}
            </el-button>
          </div>
        </el-form-item>
        <el-form-item label="新口令">
          <el-input v-model="reset.newPassword" type="password" show-password placeholder="至少 8 位" />
        </el-form-item>
        <el-form-item label="确认新口令">
          <el-input v-model="reset.confirmPassword" type="password" show-password placeholder="再输入一次" />
        </el-form-item>
        <el-button type="primary" native-type="submit" :loading="loading" class="submit">重置并返回登录</el-button>
      </el-form>
    </el-dialog>
  </div>
</template>

<style scoped>
.auth-page {
  min-height: 100vh;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #14213d, #2f5a9a);
}
.auth-card {
  width: 420px;
  max-width: calc(100vw - 32px);
  background: #fff;
  border-radius: 14px;
  padding: 28px 30px 30px;
  box-shadow: 0 20px 60px rgba(10, 20, 40, 0.35);
}
.auth-brand {
  display: flex;
  gap: 12px;
  align-items: center;
  margin-bottom: 8px;
}
.logo {
  width: 44px;
  height: 44px;
  border-radius: 10px;
  background: #2f5a9a;
  color: #fff;
  display: grid;
  place-items: center;
  font-weight: 700;
  font-size: 14px;
}
h1 {
  font-size: 20px;
  margin: 0;
}
.auth-brand p {
  margin: 2px 0 0;
  color: #6b7280;
  font-size: 12px;
}
.code-row {
  display: flex;
  gap: 10px;
  width: 100%;
}
.submit {
  width: 100%;
  margin-top: 6px;
}
.login-hint {
  margin-top: 10px;
  text-align: right;
}
</style>
