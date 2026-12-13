<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>审计日志</h2>
        <p>{{ auth.hasPlatform ? '平台治理视角，可跨租户查询。' : '租户视角，只能查看当前租户。' }}所有写操作与平台只读查看都会留痕。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load(1)">刷新</el-button>
        <el-button @click="reset">重置筛选</el-button>
      </div>
    </div>

    <div class="card">
      <div class="toolbar">
        <el-select v-model="filters.action" placeholder="全部动作" clearable filterable style="width: 220px" @change="load(1)">
          <el-option v-for="action in actions" :key="action" :label="action" :value="action" />
        </el-select>
        <el-input v-model="filters.operator" placeholder="操作人" clearable style="width: 170px" @keyup.enter="load(1)" />
        <el-date-picker
          v-model="filters.from"
          type="date"
          placeholder="开始日期"
          value-format="YYYY-MM-DD"
          style="width: 150px"
        />
        <el-date-picker
          v-model="filters.to"
          type="date"
          placeholder="结束日期"
          value-format="YYYY-MM-DD"
          style="width: 150px"
        />
        <el-input
          v-if="auth.hasPlatform"
          v-model="filters.tenant"
          placeholder="租户 ID（空=全部）"
          clearable
          style="width: 210px"
          @keyup.enter="load(1)"
        />
        <el-button type="primary" plain @click="load(1)">查询</el-button>
      </div>

      <el-table
        v-if="!isMobile"
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="没有符合条件的审计记录"
      >
        <el-table-column label="时间" width="180">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="租户" width="190" class-name="mono">
          <template #default="{ row }">{{ row.tenantId ?? '平台级' }}</template>
        </el-table-column>
        <el-table-column prop="action" label="动作" width="210" class-name="mono" />
        <el-table-column prop="target" label="目标" min-width="190" class-name="mono" show-overflow-tooltip />
        <el-table-column prop="operator" label="操作人" width="200" />
        <el-table-column prop="detail" label="详情" min-width="260" show-overflow-tooltip />
      </el-table>

      <!-- 手机端：表格只露出时间和租户，动作与目标要横滑才看得见，改卡片把动作提到第一行 -->
      <div v-else v-loading="loading" class="mobile-cards">
        <div v-if="!rows.length" class="empty">没有符合条件的审计记录</div>
        <article v-for="(row, i) in rows" :key="`${row.createdAt}-${i}`" class="mobile-card">
          <div class="mobile-card-top">
            <span class="mono">{{ row.action }}</span>
            <span class="muted">{{ formatTime(row.createdAt) }}</span>
          </div>
          <div v-if="row.target" class="mobile-card-title">{{ row.target }}</div>
          <div class="mobile-card-meta muted">
            租户 {{ row.tenantId ?? '平台级' }}<template v-if="row.operator"> · {{ row.operator }}</template>
          </div>
          <div v-if="row.detail" class="mobile-card-meta muted">{{ row.detail }}</div>
        </article>
      </div>

      <div class="pager">
        <span class="muted">共 {{ total }} 条</span>
        <el-pagination
          v-model:current-page="filters.page"
          :page-size="filters.size"
          :total="total"
          layout="prev, pager, next, jumper"
          @current-change="load"
        />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { platformApi } from '@/api/platform'
import { tenantApi } from '@/api/tenant'
import type { AuditRow } from '@/api/types'
import { notifyError } from '@/api/http'
import { auth } from '@/stores/auth'
import { useTableFill } from '@/composables/useTableFill'
import { useMediaQuery } from '@/composables/useMediaQuery'

const isMobile = useMediaQuery('(max-width: 768px)')

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)

const actions = [
  'FAQ_CREATE',
  'FAQ_CREATE_PUBLISHED',
  'FAQ_UPDATE',
  'FAQ_SUBMIT',
  'FAQ_PUBLISH',
  'FAQ_REJECT',
  'FAQ_OFFLINE',
  'FAQ_ROLLBACK',
  'FAQ_DELETE',
  'FAQ_IMPORT',
  'FAQ_BATCH_STATUS',
  'FAQ_BATCH_TAG',
  'APP_IP_POLICY_UPDATE',
  'APP_IP_POLICY_FORCE_OFF',
  'APP_CREATE',
  'APP_UPDATE',
  'APP_DELETE',
  'WEBHOOK_CREATE',
  'WEBHOOK_UPDATE',
  'WEBHOOK_DELETE',
  'TOKEN_CREATE',
  'TOKEN_UPDATE',
  'TOKEN_DELETE',
  'PHRASE_CREATE',
  'PHRASE_UPDATE',
  'PHRASE_DELETE',
  'PLATFORM_VIEW_FAQ'
]

const rows = ref<AuditRow[]>([])
const total = ref(0)
const loading = ref(false)
const filters = reactive({
  page: 1,
  size: 20,
  action: '',
  operator: '',
  from: '',
  to: '',
  tenant: ''
})

function formatTime(value?: string) {
  if (!value) return '—'
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

async function load(page = filters.page) {
  filters.page = page
  loading.value = true
  try {
    const params: Record<string, unknown> = {
      page: filters.page,
      size: filters.size,
      action: filters.action || undefined,
      operator: filters.operator.trim() || undefined,
      from: filters.from || undefined,
      to: filters.to || undefined
    }
    let result
    if (auth.hasPlatform) {
      params.tenantId = filters.tenant.trim() || undefined
      result = await platformApi.audit(params)
    } else {
      result = await tenantApi.audit(params)
    }
    rows.value = (result.records || []) as unknown as AuditRow[]
    total.value = result.total || 0
  } catch (error) {
    notifyError(error, '查询审计失败：')
  } finally {
    loading.value = false
  }
}

function reset() {
  filters.action = ''
  filters.operator = ''
  filters.from = ''
  filters.to = ''
  filters.tenant = ''
  load(1)
}

onMounted(() => load(1))
</script>
