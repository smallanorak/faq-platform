<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>短信通道</h2>
        <p>
          注册与找回口令都走真实短信。通道按优先级升序尝试，一条失败自动切下一条；连续失败 5 次熔断 5 分钟，
          每日额度为 0 表示不限。密钥只写不读，保存后不再回显。
        </p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openEditor()">新建通道</el-button>
      </div>
    </div>

    <div class="card">
      <el-table v-loading="loading" :data="rows" stripe empty-text="还没有通道；未配置时注册入口会返回「短信不可用」">
        <el-table-column label="优先级" width="80" align="center">
          <template #default="{ row }">{{ row.priority }}</template>
        </el-table-column>
        <el-table-column prop="name" label="通道名" min-width="130" />
        <el-table-column label="协议" width="120">
          <template #default="{ row }">{{ providerLabel(row.provider) }}</template>
        </el-table-column>
        <el-table-column label="密钥" width="90">
          <template #default="{ row }">
            <el-tag :type="row.secretConfigured ? 'success' : 'warning'" size="small" effect="light">
              {{ row.secretConfigured ? '已配置' : '缺失' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="今日用量" width="120" align="right">
          <template #default="{ row }">
            {{ row.usedToday }}{{ row.dailyQuota > 0 ? ` / ${row.dailyQuota}` : '' }}
          </template>
        </el-table-column>
        <el-table-column label="失败" width="80" align="right">
          <template #default="{ row }">
            <span :class="{ danger: row.failCount > 0 }">{{ row.failCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" size="small" effect="light">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最近错误" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">{{ row.lastError || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEditor(row)">编辑</el-button>
            <el-button link @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog
      v-model="editorVisible"
      :title="editingId ? '编辑通道' : '新建通道'"
      width="720px"
      destroy-on-close
    >
      <el-form label-position="top">
        <div class="form-grid">
          <el-form-item label="通道名" required>
            <el-input v-model="form.name" placeholder="阿里云-主" maxlength="64" />
          </el-form-item>
          <el-form-item label="协议">
            <el-select v-model="form.provider">
              <el-option label="通用 HTTP（自带网关）" value="GENERIC_HTTP" />
              <el-option label="阿里云短信" value="ALIYUN" />
              <el-option label="腾讯云短信（暂未实现）" value="TENCENT" />
            </el-select>
          </el-form-item>
          <el-form-item label="网关地址（通用 HTTP 必填；阿里云留空用默认域名）">
            <el-input v-model="form.endpoint" placeholder="https://sms.example.com/send" />
          </el-form-item>
          <el-form-item label="AppKey / AccessKeyId">
            <el-input v-model="form.appKey" />
          </el-form-item>
          <el-form-item :label="`密钥（${form.secretConfigured ? '已配置，留空沿用' : '未配置'}）`">
            <el-input v-model="form.appSecret" type="password" show-password />
          </el-form-item>
          <el-form-item label="短信签名">
            <el-input v-model="form.signName" placeholder="FAQ 平台" />
          </el-form-item>
          <el-form-item label="模板编号">
            <el-input v-model="form.templateCode" placeholder="SMS_123456" />
          </el-form-item>
          <el-form-item label="模板正文（含 {code} 占位）">
            <el-input v-model="form.templateBody" placeholder="您的验证码是 {code}，5 分钟内有效" />
          </el-form-item>
          <el-form-item label="优先级（越小越先试）">
            <el-input-number v-model="form.priority" :min="1" :max="999" controls-position="right" />
          </el-form-item>
          <el-form-item label="每日额度（0 不限）">
            <el-input-number v-model="form.dailyQuota" :min="0" controls-position="right" />
          </el-form-item>
          <el-form-item label="启用">
            <el-switch v-model="form.enabled" />
          </el-form-item>
          <el-form-item label="备注">
            <el-input v-model="form.remark" maxlength="128" />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ editingId ? '保存' : '创建' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { platformApi } from '@/api/platform'
import { notifyError } from '@/api/http'
import type { SmsChannel } from '@/api/types'

interface ChannelForm {
  name: string
  provider: SmsChannel['provider']
  endpoint: string
  appKey: string
  appSecret: string
  secretConfigured: boolean
  signName: string
  templateCode: string
  templateBody: string
  priority: number
  enabled: boolean
  dailyQuota: number
  remark: string
}

const rows = ref<SmsChannel[]>([])
const loading = ref(false)
const saving = ref(false)
const editorVisible = ref(false)
const editingId = ref(0)

const blank = (): ChannelForm => ({
  name: '',
  provider: 'GENERIC_HTTP',
  endpoint: '',
  appKey: '',
  appSecret: '',
  secretConfigured: false,
  signName: '',
  templateCode: '',
  templateBody: '',
  priority: 10,
  enabled: true,
  dailyQuota: 0,
  remark: ''
})

const form = reactive<ChannelForm>(blank())

function providerLabel(provider: string) {
  if (provider === 'ALIYUN') return '阿里云'
  if (provider === 'TENCENT') return '腾讯云'
  return '通用 HTTP'
}

async function load() {
  loading.value = true
  try {
    rows.value = (await platformApi.smsChannels()) || []
  } catch (error) {
    notifyError(error, '加载短信通道失败：')
  } finally {
    loading.value = false
  }
}

function openEditor(row?: SmsChannel) {
  Object.assign(form, blank())
  if (row) {
    Object.assign(form, {
      name: row.name,
      provider: row.provider,
      endpoint: row.endpoint || '',
      appKey: row.appKey || '',
      signName: row.signName || '',
      templateCode: row.templateCode || '',
      templateBody: row.templateBody || '',
      priority: row.priority,
      enabled: row.enabled,
      dailyQuota: row.dailyQuota,
      remark: row.remark || '',
      secretConfigured: row.secretConfigured
    })
  }
  editingId.value = row?.id || 0
  editorVisible.value = true
}

async function save() {
  if (!form.name.trim()) return ElMessage.warning('通道名不能为空')
  if (form.provider === 'GENERIC_HTTP' && !form.endpoint.trim()) {
    return ElMessage.warning('通用 HTTP 通道必须填网关地址')
  }
  if (!editingId.value && !form.appSecret.trim()) {
    return ElMessage.warning('新建通道必须填密钥')
  }
  const payload: Record<string, unknown> = {
    name: form.name.trim(),
    provider: form.provider,
    endpoint: form.endpoint.trim() || null,
    appKey: form.appKey.trim() || null,
    appSecret: form.appSecret.trim() || null,
    signName: form.signName.trim() || null,
    templateCode: form.templateCode.trim() || null,
    templateBody: form.templateBody.trim() || null,
    priority: form.priority,
    enabled: form.enabled,
    dailyQuota: form.dailyQuota,
    remark: form.remark.trim() || null
  }
  saving.value = true
  try {
    if (editingId.value) {
      await platformApi.updateSmsChannel(editingId.value, payload)
      ElMessage.success('通道已更新')
    } else {
      await platformApi.createSmsChannel(payload)
      ElMessage.success('通道已创建')
    }
    editorVisible.value = false
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function toggle(row: SmsChannel) {
  try {
    await platformApi.updateSmsChannel(row.id, { ...row, enabled: !row.enabled, appSecret: null })
    ElMessage.success(row.enabled ? '已停用' : '已启用')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function remove(row: SmsChannel) {
  try {
    await ElMessageBox.confirm(`确认删除通道「${row.name}」？已发出的验证码不受影响。`, '确认删除', {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await platformApi.deleteSmsChannel(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

onMounted(load)
</script>

<style scoped>
.form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 18px;
}
.danger {
  color: var(--faq-danger);
  font-weight: 600;
}
@media (max-width: 720px) {
  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
