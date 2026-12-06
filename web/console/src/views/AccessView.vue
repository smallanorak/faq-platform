<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request } from '@/utils/request'

interface AppItem {
  appId: string
  name: string
  status: string
  secretMasked: string
  source: string
  maxQps: number
  expiresAt?: string
  createdAt?: string
  lastUsedAt?: string
  remark?: string
}

const apps = ref<AppItem[]>([])
const loading = ref(false)
const createVisible = ref(false)
const createForm = reactive({ name: '', remark: '' })
const secretVisible = ref(false)
const issued = reactive({ appId: '', secret: '' })

async function load() {
  loading.value = true
  try {
    apps.value = await request<AppItem[]>({ url: '/apps', method: 'get' })
  } finally {
    loading.value = false
  }
}

async function createApp() {
  const result = await request<{ app: AppItem; secret: string }>({
    url: '/apps',
    method: 'post',
    data: createForm
  })
  createVisible.value = false
  createForm.name = ''
  createForm.remark = ''
  issued.appId = result.app.appId
  issued.secret = result.secret
  secretVisible.value = true
  await load()
}

async function rotate(app: AppItem) {
  await ElMessageBox.confirm(`轮换后旧密钥立即失效，确认轮换「${app.name}」？`, '轮换密钥', { type: 'warning' })
  const result = await request<{ app: AppItem; secret: string }>({
    url: `/apps/${app.appId}/rotate`,
    method: 'post'
  })
  issued.appId = result.app.appId
  issued.secret = result.secret
  secretVisible.value = true
  await load()
}

async function toggle(app: AppItem) {
  const enabled = app.status !== 'ENABLED'
  await request({ url: `/apps/${app.appId}`, method: 'put', data: { enabled } })
  ElMessage.success(enabled ? '已启用' : '已停用')
  await load()
}

async function remove(app: AppItem) {
  await ElMessageBox.confirm(`删除「${app.name}」后不可恢复，历史调用日志仍保留。`, '删除凭据', { type: 'warning' })
  await request({ url: `/apps/${app.appId}`, method: 'delete' })
  ElMessage.success('已删除')
  await load()
}

async function copy(text: string) {
  await navigator.clipboard.writeText(text)
  ElMessage.success('已复制')
}

function curlSample(appId: string) {
  return `curl -X POST https://your-host/api/v1/open/ask \\
  -H 'Content-Type: application/json' \\
  -H 'X-App-Id: ${appId}' \\
  -H 'X-Timestamp: $(date +%s)' \\
  -H 'X-Nonce: $(uuidgen)' \\
  -H 'X-Signature: <HMAC-SHA256>' \\
  -d '{"question":"怎么退款？"}'`
}

onMounted(load)
</script>

<template>
  <div>
    <h2 class="page-title">接入管理</h2>
    <p class="page-sub">凭据密钥只展示一次；签名规则见「接入文档」，密钥默认掩码。</p>

    <el-card>
      <template #header>
        <div class="card-head">
          <b>接入凭据</b>
          <el-button type="primary" @click="createVisible = true">申请凭据</el-button>
        </div>
      </template>
      <el-table v-loading="loading" :data="apps" empty-text="还没有凭据，先申请一个">
        <el-table-column prop="appId" label="App ID" min-width="180">
          <template #default="{ row }"><span class="mono">{{ row.appId }}</span></template>
        </el-table-column>
        <el-table-column prop="name" label="名称" min-width="120" />
        <el-table-column prop="secretMasked" label="密钥" min-width="140">
          <template #default="{ row }"><span class="mono">{{ row.secretMasked }}</span></template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'" size="small">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="source" label="来源" width="90" />
        <el-table-column label="最近使用" min-width="150">
          <template #default="{ row }">{{ row.lastUsedAt ? new Date(row.lastUsedAt).toLocaleString() : '未使用' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="rotate(row)">轮换</el-button>
            <el-button link @click="toggle(row)">{{ row.status === 'ENABLED' ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card v-if="apps.length" style="margin-top: 18px">
      <template #header><b>调用示例</b></template>
      <pre class="code">{{ curlSample(apps[0].appId) }}</pre>
    </el-card>

    <el-dialog v-model="createVisible" title="申请接入凭据" width="460px">
      <el-form label-position="top">
        <el-form-item label="应用名称">
          <el-input v-model="createForm.name" maxlength="64" placeholder="例如：官网客服" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="createForm.remark" maxlength="255" type="textarea" :rows="2" placeholder="用途、联系人" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" @click="createApp">申请</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="secretVisible" title="请立即保存密钥" width="560px">
      <el-alert type="warning" :closable="false" show-icon title="密钥只显示这一次，关闭后无法再次查看。" />
      <div class="secret-block">
        <div>
          <span class="label">App ID</span>
          <div class="mono">{{ issued.appId }}</div>
        </div>
        <div style="margin-top: 14px">
          <span class="label">Secret</span>
          <div class="mono secret">{{ issued.secret }}</div>
        </div>
      </div>
      <template #footer>
        <el-button @click="copy(issued.appId)">复制 App ID</el-button>
        <el-button type="primary" @click="copy(issued.secret)">复制 Secret</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.code {
  background: #0f172a;
  color: #d7e3ff;
  padding: 16px;
  border-radius: 8px;
  overflow: auto;
  font-size: 12px;
}
.secret-block {
  margin-top: 16px;
}
.label {
  color: #6b7280;
  font-size: 12px;
}
.secret {
  margin-top: 6px;
  padding: 10px 12px;
  background: #f5f7fb;
  border-radius: 8px;
  word-break: break-all;
}
</style>
