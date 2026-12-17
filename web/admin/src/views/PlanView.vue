<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>套餐规则</h2>
        <p>周期订阅与按量付费规则。保存 QPS/FAQ 上限会同步该套餐存量租户，最多 60 秒缓存后生效。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openEditor()">新建套餐</el-button>
      </div>
    </div>

    <div class="card">
      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="还没有套餐，点右上角新建"
      >
        <el-table-column prop="code" label="编码" width="90" class-name="mono" />
        <el-table-column prop="name" label="名称" min-width="100" />
        <el-table-column label="模式" width="100">
          <template #default="{ row }">{{ row.billingMode === 'TIME' ? '周期订阅' : '按量付费' }}</template>
        </el-table-column>
        <el-table-column label="月费" width="90">
          <template #default="{ row }">{{ row.billingMode === 'TIME' ? yuan(row.priceCent) : '—' }}</template>
        </el-table-column>
        <el-table-column label="包含调用" width="95" align="right">
          <template #default="{ row }">{{ row.includedCalls > 0 ? row.includedCalls.toLocaleString() : '不限' }}</template>
        </el-table-column>
        <el-table-column label="包含 token" width="105" align="right">
          <template #default="{ row }">{{ row.includedTokens > 0 ? row.includedTokens.toLocaleString() : '不限' }}</template>
        </el-table-column>
        <el-table-column label="超额单价" width="170">
          <template #default="{ row }">
            <div v-if="row.overageCallsCent">{{ yuan(row.overageCallsCent) }}/千次</div>
            <div v-if="row.overageTokensCent">{{ yuan(row.overageTokensCent) }}/百万 token</div>
            <div v-if="!row.overageCallsCent && !row.overageTokensCent">—</div>
          </template>
        </el-table-column>
        <el-table-column label="QPS/FAQ" width="120">
          <template #default="{ row }">{{ row.maxQps }} / {{ row.maxFaq }}</template>
        </el-table-column>
        <el-table-column label="模型档位" width="150">
          <template #default="{ row }">
            <div v-if="row.allowStableModel">稳定档 ×{{ (row.stableTokenMultiplier || 200) / 100 }}</div>
            <div v-else class="muted">仅保底档</div>
            <div>{{ row.allowCustomModel ? '自有模型' : '不含自有模型' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="试用" width="70">
          <template #default="{ row }">{{ row.trialDays > 0 ? `${row.trialDays} 天` : '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'" effect="light">
              {{ row.status === 'ENABLED' ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEditor(row)">编辑</el-button>
            <el-button link @click="toggle(row)">{{ row.status === 'ENABLED' ? '停用' : '启用' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="editorVisible" :title="editingCode ? `编辑套餐 · ${editingCode}` : '新建套餐'" width="760px" destroy-on-close>
      <el-form label-position="top">
        <div class="form-grid">
          <el-form-item label="套餐编码" required>
            <el-input v-model="form.code" :disabled="!!editingCode" placeholder="PRO" />
          </el-form-item>
          <el-form-item label="套餐名称" required>
            <el-input v-model="form.name" placeholder="专业版" />
          </el-form-item>
          <el-form-item label="计费模式">
            <el-select v-model="form.billingMode">
              <el-option label="周期订阅（TIME）" value="TIME" />
              <el-option label="按量付费（TRAFFIC）" value="TRAFFIC" />
            </el-select>
          </el-form-item>
          <el-form-item label="订阅周期">
            <el-select v-model="form.period" :disabled="form.billingMode !== 'TIME'">
              <el-option label="月" value="MONTH" />
              <el-option label="年" value="YEAR" />
            </el-select>
          </el-form-item>
          <el-form-item label="月费（元）">
            <el-input-number
              v-model="yuanForm.price"
              :min="0"
              :precision="2"
              :step="1"
              controls-position="right"
            />
          </el-form-item>
          <el-form-item label="试用天数">
            <el-input-number v-model="form.trialDays" :min="0" :max="365" controls-position="right" />
          </el-form-item>
          <el-form-item label="包含调用数">
            <el-input-number v-model="form.includedCalls" :min="0" controls-position="right" />
          </el-form-item>
          <el-form-item label="包含 token 数">
            <el-input-number v-model="form.includedTokens" :min="0" controls-position="right" />
          </el-form-item>
          <el-form-item label="超额调用单价（元/千次）">
            <el-input-number
              v-model="yuanForm.overageCalls"
              :min="0"
              :precision="2"
              :step="0.1"
              controls-position="right"
            />
          </el-form-item>
          <el-form-item label="超额 token 单价（元/百万 token）">
            <el-input-number
              v-model="yuanForm.overageTokens"
              :min="0"
              :precision="2"
              :step="1"
              controls-position="right"
            />
          </el-form-item>
          <el-form-item label="QPS 上限">
            <el-input-number v-model="form.maxQps" :min="1" controls-position="right" />
          </el-form-item>
          <el-form-item label="FAQ 条数上限">
            <el-input-number v-model="form.maxFaq" :min="1" controls-position="right" />
          </el-form-item>
          <el-form-item label="自有模型">
            <el-switch v-model="form.allowCustomModel" />
          </el-form-item>
          <el-form-item label="平台稳定档">
            <el-switch v-model="form.allowStableModel" />
          </el-form-item>
          <el-form-item label="稳定档 token 倍率（200 = ×2）">
            <el-input-number
              v-model="form.stableTokenMultiplier"
              :min="100"
              :max="1000"
              :step="10"
              controls-position="right"
            />
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="form.status">
              <el-option label="启用" value="ENABLED" />
              <el-option label="停用" value="DISABLED" />
            </el-select>
          </el-form-item>
          <el-form-item label="展示排序">
            <el-input-number v-model="form.sortNo" controls-position="right" />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ editingCode ? '保存' : '创建' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { platformApi } from '@/api/platform'
import type { Plan } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)

const rows = ref<Plan[]>([])
const loading = ref(false)
const editorVisible = ref(false)
const editingCode = ref('')
const saving = ref(false)

const blank = (): Plan => ({
  code: '',
  name: '',
  billingMode: 'TIME',
  priceCent: 0,
  period: 'MONTH',
  includedCalls: 0,
  includedTokens: 0,
  overageCallsCent: 0,
  overageTokensCent: 0,
  maxQps: 20,
  maxFaq: 5000,
  allowCustomModel: false,
  allowStableModel: false,
  stableTokenMultiplier: 200,
  trialDays: 0,
  status: 'ENABLED',
  sortNo: 0
})

const form = reactive<Plan>(blank())

/** 界面上人民币统一按元录入与展示，入库仍是分，避免改动计费链路 */
const yuanForm = reactive({ price: 0, overageCalls: 0, overageTokens: 0 })

function yuan(cent: number) {
  return '¥' + ((cent || 0) / 100).toFixed(2)
}

function toYuan(cent: number) {
  return Math.round(cent || 0) / 100
}

function toCent(value: number) {
  return Math.round((value || 0) * 100)
}

async function load() {
  loading.value = true
  try {
    rows.value = (await platformApi.plans()) || []
  } catch (error) {
    notifyError(error, '加载套餐失败：')
  } finally {
    loading.value = false
  }
}

function openEditor(row?: Plan) {
  Object.assign(form, row ? { ...row } : blank())
  yuanForm.price = toYuan(form.priceCent)
  yuanForm.overageCalls = toYuan(form.overageCallsCent)
  yuanForm.overageTokens = toYuan(form.overageTokensCent)
  editingCode.value = row?.code || ''
  editorVisible.value = true
}

async function save() {
  const code = form.code.trim().toUpperCase()
  if (!code) return ElMessage.warning('套餐编码不能为空')
  if (!form.name.trim()) return ElMessage.warning('套餐名称不能为空')
  if (form.maxQps < 1 || form.maxFaq < 1) return ElMessage.warning('QPS 与 FAQ 上限必须大于 0')
  const payload: Plan = {
    ...form,
    code,
    name: form.name.trim(),
    priceCent: toCent(yuanForm.price),
    overageCallsCent: toCent(yuanForm.overageCalls),
    overageTokensCent: toCent(yuanForm.overageTokens),
    period: form.billingMode === 'TIME' ? form.period : null
  }
  saving.value = true
  try {
    if (editingCode.value) {
      await platformApi.updatePlan(editingCode.value, payload)
      ElMessage.success('套餐已更新')
    } else {
      await platformApi.createPlan(payload)
      ElMessage.success('套餐已创建')
    }
    editorVisible.value = false
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function toggle(row: Plan) {
  const next = row.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  const verb = next === 'ENABLED' ? '启用' : '停用'
  try {
    await ElMessageBox.confirm(`确认${verb}套餐「${row.name}」？停用后门户不再展示，不影响已订阅租户。`, `确认${verb}`, {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await platformApi.updatePlan(row.code, { ...row, status: next })
    ElMessage.success(`已${verb}`)
    await load()
  } catch (error) {
    notifyError(error)
  }
}

onMounted(load)
</script>

<style scoped>
.muted {
  color: var(--faq-text-tertiary);
}
</style>
