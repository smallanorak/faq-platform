<script setup lang="ts">
import { onUnmounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { request } from '@/utils/request'
import { useUserStore } from '@/stores/user'

type SmsScene = 'LOGIN' | 'REGISTER' | 'RESET'

interface SendSmsResult {
  ttlSeconds: number
  devCode?: string | null
  mock?: boolean
}

const router = useRouter()
const route = useRoute()
const store = useUserStore()
const tab = ref<'login' | 'register'>('login')
const loginMode = ref<'password' | 'sms'>('password')
const loading = ref(false)
const countdown = ref(0)
const resetCountdown = ref(0)
const resetVisible = ref(false)

const codeDialog = reactive({
  visible: false,
  code: '',
  phone: '',
  scene: '' as '' | SmsScene,
  ttl: 0,
  remain: 0
})
let codeTimer: number | undefined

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

/**
 * mock 通道发不出真短信，后端会把验证码回显在 devCode 里；
 * 这里用弹窗展示，避免 toast 一闪而过导致测试时来不及抄。
 */
function showCode(result: SendSmsResult, phone: string, scene: SmsScene) {
  if (!result.devCode) {
    ElMessage.success('验证码已发送')
    return
  }
  codeDialog.code = result.devCode
  codeDialog.phone = phone
  codeDialog.scene = scene
  codeDialog.ttl = result.ttlSeconds || 300
  codeDialog.remain = codeDialog.ttl
  codeDialog.visible = true
  if (codeTimer) clearInterval(codeTimer)
  codeTimer = window.setInterval(() => {
    codeDialog.remain -= 1
    if (codeDialog.remain <= 0) {
      clearInterval(codeTimer)
      codeTimer = undefined
    }
  }, 1000)
  ElMessage.success('验证码已生成（测试模式）')
}

function fillCode() {
  if (codeDialog.scene === 'LOGIN') login.smsCode = codeDialog.code
  else if (codeDialog.scene === 'REGISTER') register.smsCode = codeDialog.code
  else if (codeDialog.scene === 'RESET') reset.smsCode = codeDialog.code
  codeDialog.visible = false
}

async function copyCode() {
  try {
    await navigator.clipboard.writeText(codeDialog.code)
    ElMessage.success('验证码已复制')
  } catch {
    ElMessage.info('复制失败，请手动选中验证码')
  }
}

function mmss(seconds: number) {
  const left = Math.max(0, seconds)
  return `${String(Math.floor(left / 60)).padStart(2, '0')}:${String(left % 60).padStart(2, '0')}`
}

onUnmounted(() => {
  if (codeTimer) clearInterval(codeTimer)
})

async function sendCode(scene: 'LOGIN' | 'REGISTER', phone: string) {
  if (countdown.value > 0) return
  if (!/^1[3-9]\d{9}$/.test(phone)) {
    ElMessage.warning('请先填写正确的手机号')
    return
  }
  const result = await request<SendSmsResult>({
    url: '/auth/sms/send',
    method: 'post',
    data: { phone, scene }
  })
  showCode(result, phone, scene)
  tick()
}

async function sendResetCode() {
  if (resetCountdown.value > 0) return
  if (!/^1[3-9]\d{9}$/.test(reset.phone)) {
    ElMessage.warning('请先填写正确的手机号')
    return
  }
  const result = await request<SendSmsResult>({
    url: '/auth/sms/send',
    method: 'post',
    data: { phone: reset.phone, scene: 'RESET' }
  })
  showCode(result, reset.phone, 'RESET')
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

const DEMO = { phone: 'demo', password: 'Demo@2026' }

/** 演示账号是只读的，用来先看功能；真实使用必须短信验证码注册 */
async function enterDemo() {
  loading.value = true
  try {
    login.phone = DEMO.phone
    login.password = DEMO.password
    loginMode.value = 'password'
    await store.login({ phone: DEMO.phone, password: DEMO.password })
    ElMessage.success('已进入演示账套（只读）')
    await router.push('/dashboard')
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
    ElMessage.success('注册成功，已开通免费档')
    await router.push('/onboarding')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="auth-page">
    <!-- ≥1024 走「左主视觉 + 右表单」，窄屏只留居中表单卡 -->
    <section class="auth-hero" aria-hidden="true">
      <div class="hero-brand">
        <div class="logo"><img src="/logo.svg" alt="FAQ Platform" /></div>
        <span>FAQ Platform</span>
      </div>
      <div class="hero-body">
        <h2>一次接入，即可实现<br />FAQ + 智能客服</h2>
        <p>上传文档、维护 FAQ、接入业务系统，一个门户管完客服知识与对话质量。</p>
        <ul class="hero-points">
          <li>文档导入自动切分，命中即答</li>
          <li>敏感词、话术统一管控，风险可控</li>
          <li>注册即用免费档：每月 1,000 次 / 50 万 token</li>
        </ul>
      </div>
      <div class="hero-foot">
        <span>开放接口</span>
        <span>私有化部署</span>
        <span>MIT 开源</span>
      </div>
    </section>

    <section class="auth-panel">
      <div class="auth-card">
        <div class="auth-brand">
          <div class="logo"><img src="/logo.svg" alt="FAQ Platform" /></div>
          <div>
            <h1>FAQ Platform</h1>
            <p>注册即用免费档 · 短信验证码开通真实账套</p>
          </div>
        </div>

        <el-tabs v-model="tab">
          <el-tab-pane label="登录" name="login">
            <el-radio-group v-model="loginMode" size="small" class="mode-switch">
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

            <div class="demo-card">
              <div class="demo-text">
                <b>先看演示账套</b>
                <span>demo / Demo@2026 · 只读，可浏览 FAQ、用量与账单，不能改数据</span>
              </div>
              <el-button :loading="loading" @click="enterDemo">一键进入</el-button>
            </div>
          </el-tab-pane>

          <el-tab-pane label="注册" name="register">
            <el-alert
              type="info"
              :closable="false"
              show-icon
              style="margin-bottom: 12px"
              title="真实账套必须短信验证码注册；短信通道未配置时会提示不可用，可先用演示账号浏览。"
            />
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
    </section>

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

    <el-dialog
      v-model="codeDialog.visible"
      title="测试验证码"
      width="380px"
      append-to-body
      :close-on-click-modal="false"
    >
      <p class="code-tip">当前短信通道为 mock 模式，验证码不会发送到手机，仅在此处展示用于联调测试。</p>
      <div class="code-value">{{ codeDialog.code }}</div>
      <p class="code-meta">
        {{ codeDialog.phone }}
        <span v-if="codeDialog.remain > 0"> · {{ mmss(codeDialog.remain) }} 后失效</span>
        <span v-else> · 已过期，请重新获取</span>
      </p>
      <template #footer>
        <el-button @click="copyCode">复制验证码</el-button>
        <el-button type="primary" :disabled="codeDialog.remain <= 0" @click="fillCode">填入表单</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 与管理台登录页同一套深色主视觉：底色、网格、辉光都取 --faq-hero-* */
.auth-page {
  min-height: 100vh;
  display: flex;
  background:
    radial-gradient(900px 460px at 22% 8%, var(--faq-hero-glow-1), transparent 62%),
    radial-gradient(720px 420px at 88% 96%, var(--faq-hero-glow-2), transparent 60%),
    linear-gradient(158deg, var(--faq-hero-bg-1), var(--faq-hero-bg-2) 52%, var(--faq-hero-bg-3));
  position: relative;
  overflow: hidden;
}

.auth-page::before {
  content: '';
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(var(--faq-hero-grid) 1px, transparent 1px),
    linear-gradient(90deg, var(--faq-hero-grid) 1px, transparent 1px);
  background-size: 56px 56px;
  mask-image: radial-gradient(circle at 30% 35%, #000 0%, transparent 78%);
  pointer-events: none;
}

.auth-hero {
  position: relative;
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: var(--faq-space-8);
  color: var(--faq-hero-text, #fff);
}

.hero-brand {
  display: flex;
  align-items: center;
  gap: var(--faq-space-3);
  font-size: var(--faq-font-md);
  font-weight: 600;
  letter-spacing: 0.01em;
}

.hero-brand .logo {
  background: rgba(255, 255, 255, 0.12);
}

.hero-body {
  max-width: 520px;
}

.hero-body h2 {
  margin: 0 0 var(--faq-space-4);
  font-size: 30px;
  line-height: 1.32;
  font-weight: 600;
  letter-spacing: -0.01em;
  color: #fff;
}

.hero-body p {
  margin: 0 0 var(--faq-space-6);
  font-size: var(--faq-font-base);
  line-height: var(--faq-lh-relaxed);
  color: rgba(255, 255, 255, 0.72);
}

.hero-points {
  margin: 0;
  padding: 0;
  list-style: none;
  display: grid;
  gap: var(--faq-space-3);
}

.hero-points li {
  position: relative;
  padding-left: var(--faq-space-5);
  font-size: var(--faq-font-base);
  color: rgba(255, 255, 255, 0.86);
}

.hero-points li::before {
  content: '';
  position: absolute;
  left: 2px;
  top: 8px;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--faq-primary);
  box-shadow: 0 0 0 3px rgba(45, 106, 230, 0.22);
}

.hero-foot {
  display: flex;
  gap: var(--faq-space-5);
  font-size: var(--faq-font-xs);
  color: rgba(255, 255, 255, 0.5);
}

.auth-panel {
  position: relative;
  flex: 0 0 520px;
  display: grid;
  place-items: center;
  padding: var(--faq-space-8) var(--faq-space-6);
  background: var(--faq-bg-card);
  box-shadow: -1px 0 0 var(--faq-border);
}

.auth-card {
  width: 100%;
  max-width: 360px;
}

.auth-brand {
  display: flex;
  gap: var(--faq-space-3);
  align-items: center;
  margin-bottom: var(--faq-space-2);
}

.logo {
  width: 42px;
  height: 42px;
  border-radius: var(--faq-radius-md);
  overflow: hidden;
  display: grid;
  place-items: center;
  flex: none;
}

.logo img {
  width: 100%;
  height: 100%;
  display: block;
}

h1 {
  font-size: var(--faq-font-xl);
  font-weight: 600;
  letter-spacing: -0.01em;
  margin: 0;
  color: var(--faq-text);
}

.auth-brand p {
  margin: 2px 0 0;
  color: var(--faq-text-tertiary);
  font-size: var(--faq-font-xs);
}

.mode-switch {
  margin-bottom: 14px;
}

.code-row {
  display: flex;
  gap: var(--faq-space-2);
  width: 100%;
}

.submit {
  width: 100%;
  margin-top: var(--faq-space-1);
}

.login-hint {
  margin-top: var(--faq-space-2);
  text-align: right;
}

/* 演示入口做成带边框的小卡，和表单按钮区分开，避免误当成登录主路径 */
.demo-card {
  margin-top: var(--faq-space-5);
  padding: var(--faq-space-3);
  border: 1px dashed var(--faq-border-strong, var(--faq-border));
  border-radius: var(--faq-radius-md);
  background: var(--faq-bg-fill);
  display: flex;
  align-items: center;
  gap: var(--faq-space-3);
}

.demo-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.demo-text b {
  font-size: var(--faq-font-sm);
  color: var(--faq-text);
}

.demo-text span {
  font-size: var(--faq-font-xs);
  color: var(--faq-text-tertiary);
  line-height: 1.5;
}

.code-tip {
  margin: 0 0 var(--faq-space-3);
  color: var(--faq-text-tertiary);
  font-size: var(--faq-font-xs);
  line-height: var(--faq-lh-relaxed);
}

.code-value {
  font-family: var(--faq-font-mono);
  font-size: 32px;
  font-weight: 700;
  letter-spacing: 8px;
  text-align: center;
  padding: var(--faq-space-3) 0 var(--faq-space-3) var(--faq-space-2);
  border: 1px solid var(--faq-border);
  border-radius: var(--faq-radius-md);
  background: var(--faq-bg-fill);
  color: var(--faq-text);
  user-select: all;
}

.code-meta {
  margin: var(--faq-space-2) 0 0;
  text-align: center;
  color: var(--faq-text-tertiary);
  font-size: var(--faq-font-xs);
  font-variant-numeric: tabular-nums;
}

@media (max-width: 1023px) {
  .auth-page {
    display: grid;
    place-items: center;
    padding: var(--faq-space-8) var(--faq-space-4);
  }

  .auth-hero {
    display: none;
  }

  .auth-panel {
    flex: none;
    width: 420px;
    max-width: calc(100vw - 24px);
    padding: var(--faq-space-8) var(--faq-space-6) var(--faq-space-6);
    border: 1px solid var(--faq-border);
    border-radius: 12px;
    box-shadow: var(--faq-shadow-3);
  }

  .auth-card {
    max-width: none;
  }
}

@media (max-width: 480px) {
  .auth-panel {
    width: 100%;
    padding: var(--faq-space-6) var(--faq-space-4) var(--faq-space-4);
  }
}
</style>
