<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>管理令牌</h2>
        <p>租户级 API 管理令牌，可签发只读或管理角色。明文只在签发时显示一次，服务端只存 SHA-256 摘要。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openCreate">签发令牌</el-button>
      </div>
    </div>

    <div class="card">
      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="还没有令牌，点右上角签发"
      >
        <el-table-column prop="id" label="ID" width="76" />
        <el-table-column prop="name" label="名称" width="160" class-name="mono" />
        <el-table-column prop="tenantId" label="租户" width="190" class-name="mono">
          <template #default="{ row }">{{ row.tenantId ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="角色" width="100">
          <template #default="{ row }">
            <el-tag effect="plain">{{ row.role === 'READONLY' ? '只读' : '管理' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" effect="light">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ row.remark || '—' }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="rotate(row)">轮换</el-button>
            <el-button link @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">吊销</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="createVisible" title="签发管理令牌" width="500px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="令牌名" required>
          <el-input v-model="form.name" placeholder="cs-readonly" />
          <div class="field-tip">字母、数字、点、下划线、中划线，2–64 位；会写进审计的操作人。</div>
        </el-form-item>
        <el-form-item label="租户 ID" required>
          <el-input v-model="form.tenantId" placeholder="19 位租户 ID，按字符串填写" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="form.role">
            <el-option label="管理（可读写）" value="TENANT_ADMIN" />
            <el-option label="只读（仅 GET）" value="READONLY" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" placeholder="发给客服组，2027-01 到期" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="create">签发</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="tokenVisible" title="令牌已签发" width="520px">
      <p>令牌 <span class="mono">{{ issued.name }}</span> 的明文如下：</p>
      <div class="secret-box">
        <code>{{ issued.token }}</code>
        <el-button size="small" @click="copy(issued.token)">复制</el-button>
      </div>
      <el-alert type="warning" :closable="false" show-icon>
        这只显示这一次。服务端只存 SHA-256 摘要，丢失只能重新签发或轮换。
      </el-alert>
      <template #footer>
        <el-button type="primary" @click="tokenVisible = false">我已妥善保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { platformApi } from '@/api/platform'
import type { AdminToken } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)

const rows = ref<AdminToken[]>([])
const loading = ref(false)
const createVisible = ref(false)
const saving = ref(false)
const form = reactive({ name: '', tenantId: '', role: 'TENANT_ADMIN', remark: '' })

const tokenVisible = ref(false)
const issued = reactive({ name: '', token: '' })

function formatTime(value?: string) {
  if (!value) return '—'
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

async function load() {
  loading.value = true
  try {
    rows.value = (await platformApi.tokens()) || []
  } catch (error) {
    notifyError(error, '加载令牌失败：')
  } finally {
    loading.value = false
  }
}

function openCreate() {
  form.name = ''
  form.tenantId = ''
  form.role = 'TENANT_ADMIN'
  form.remark = ''
  createVisible.value = true
}

async function create() {
  if (!form.name.trim()) return ElMessage.warning('令牌名不能为空')
  if (!form.tenantId.trim()) return ElMessage.warning('租户 ID 不能为空')
  saving.value = true
  try {
    const result = await platformApi.issueToken({
      name: form.name.trim(),
      tenantId: form.tenantId.trim(),
      role: form.role,
      remark: form.remark.trim() || null
    })
    createVisible.value = false
    issued.name = result.name
    issued.token = result.token
    tokenVisible.value = true
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function rotate(row: AdminToken) {
  try {
    await ElMessageBox.confirm(
      `轮换后 ${row.name} 的旧令牌立即失效（其它实例最多延迟一个缓存 TTL）。使用方需要换新令牌。`,
      '轮换令牌',
      { type: 'warning', confirmButtonText: '确认轮换' }
    )
  } catch {
    return
  }
  try {
    const result = await platformApi.rotateToken(row.id)
    issued.name = result.name
    issued.token = result.token
    tokenVisible.value = true
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function toggle(row: AdminToken) {
  const target = row.enabled ? '停用' : '启用'
  try {
    await ElMessageBox.confirm(`${target} ${row.name} 后，用该令牌的请求会被拒绝（最多延迟一个缓存 TTL）。`, `${target}令牌`, {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await platformApi.setTokenEnabled(row.id, !row.enabled)
    ElMessage.success(`${target}成功`)
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function remove(row: AdminToken) {
  try {
    await ElMessageBox.confirm(`吊销 ${row.name} 后该令牌立即不可用，历史审计仍按名字保留。`, '吊销令牌', {
      type: 'warning',
      confirmButtonText: '吊销'
    })
  } catch {
    return
  }
  try {
    await platformApi.deleteToken(row.id)
    ElMessage.success('已吊销')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function copy(value: string) {
  try {
    await navigator.clipboard.writeText(value)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请手动选中')
  }
}

onMounted(load)
</script>
