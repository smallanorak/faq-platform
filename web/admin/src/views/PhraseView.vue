<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>常用语</h2>
        <p>开场白、兜底、转人工、结束语四类话术。同一场景只能启用一条；用户的问题没有命中任何 FAQ 时，回复兜底话术。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button @click="openTemplates">套用通用模板</el-button>
        <el-button @click="openImport">导入 CSV</el-button>
        <el-button type="primary" @click="openEditor()">新建话术</el-button>
      </div>
    </div>

    <div class="card">
      <el-table
        v-if="!isMobile"
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="还没有话术，点右上角新建"
      >
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="场景" width="110">
          <template #default="{ row }">{{ sceneLabel(row.scene) }}</template>
        </el-table-column>
        <el-table-column prop="title" label="标题" width="150">
          <template #default="{ row }">{{ row.title || '—' }}</template>
        </el-table-column>
        <el-table-column label="内容" min-width="260">
          <template #default="{ row }">
            <el-text line-clamp="2">{{ row.content }}</el-text>
          </template>
        </el-table-column>
        <el-table-column prop="sortNo" label="排序" width="72" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" effect="light">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="150">
          <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button link type="primary" @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
              <el-button link @click="openEditor(row)">编辑</el-button>
              <el-button link type="danger" @click="remove(row)">删除</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <!-- 手机端：话术正文在表格里被截断，卡片直接给两行正文 -->
      <div v-else v-loading="loading" class="mobile-cards">
        <div v-if="!rows.length" class="empty">还没有话术，点右上角新建</div>
        <article v-for="row in rows" :key="row.id" class="mobile-card">
          <div class="mobile-card-top">
            <el-tag size="small" effect="plain">{{ sceneLabel(row.scene) }}</el-tag>
            <el-tag :type="row.enabled ? 'success' : 'info'" effect="light" size="small">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
            <span class="muted mono">#{{ row.id }}</span>
          </div>
          <div class="mobile-card-title">{{ row.title || '未命名话术' }}</div>
          <div class="mobile-card-text line-2">{{ row.content }}</div>
          <div class="mobile-card-meta muted">排序 {{ row.sortNo }} · 更新 {{ formatTime(row.updatedAt) }}</div>
          <div class="row-actions mobile-card-actions">
            <el-button link type="primary" @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button link @click="openEditor(row)">编辑</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </div>
        </article>
      </div>
    </div>

    <el-dialog v-model="editorVisible" :title="editingId ? `编辑话术 #${editingId}` : '新建话术'" width="560px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="场景">
          <el-select v-model="form.scene">
            <el-option v-for="scene in scenes" :key="scene.value" :label="`${scene.text}（${scene.value}）`" :value="scene.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="标题">
          <el-input v-model="form.title" placeholder="便于列表辨认，可留空" />
        </el-form-item>
        <el-form-item label="话术内容" required>
          <el-input v-model="form.content" type="textarea" :rows="5" maxlength="2000" show-word-limit />
        </el-form-item>
        <div class="form-grid">
          <el-form-item label="排序">
            <el-input-number v-model="form.sortNo" controls-position="right" />
          </el-form-item>
          <el-form-item label="状态">
            <el-switch v-model="form.enabled" active-text="启用" />
          </el-form-item>
        </div>
        <el-form-item label="备注">
          <el-input v-model="form.remark" maxlength="255" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="templatesVisible" title="套用通用模板" width="760px">
      <el-alert type="info" :closable="false" show-icon>
        只补「该场景还没有任何记录」的场景，已有记录（哪怕停用）一律跳过，不会覆盖已改内容。
      </el-alert>
      <el-table :data="templates" style="margin-top: 14px" empty-text="模板加载中">
        <el-table-column label="场景" width="110">
          <template #default="{ row }">{{ sceneLabel(row.scene) }}</template>
        </el-table-column>
        <el-table-column prop="title" label="标题" width="150" />
        <el-table-column prop="content" label="内容" min-width="280" />
        <el-table-column label="本次动作" width="140">
          <template #default="{ row }">{{ usedScenes.has(row.scene) ? '已有记录，跳过' : '将新建并启用' }}</template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="templatesVisible = false">取消</el-button>
        <el-button type="primary" :loading="applying" @click="applyTemplates">套用</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="importVisible" title="导入话术（CSV）" width="760px">
      <div class="import-tools">
        <el-button link type="primary" @click="downloadTemplate">下载模板（.csv）</el-button>
        <el-upload :auto-upload="false" :show-file-list="false" accept=".csv" :on-change="readImportFile">
          <el-button link type="primary">选择 .csv 文件</el-button>
        </el-upload>
      </div>
      <p class="muted import-tip">
        第一行是表头 <span class="mono">scene,title,content,sortNo,enabled,remark</span>；
        title 与 content 必填，同场景同标题按更新处理；以 # 开头的行会被忽略。
      </p>
      <el-input
        v-model="importText"
        type="textarea"
        :rows="12"
        placeholder="scene,title,content,sortNo,enabled,remark"
      />
      <div v-if="importReport" class="import-report">
        <strong>{{ importReport.dryRun ? '校验结果' : '导入结果' }}：</strong>
        共 {{ importReport.total }} 行，新建 {{ importReport.created }}，更新 {{ importReport.updated }}，跳过
        {{ importReport.skipped }}{{ importReport.dryRun ? '（未写入数据库）' : '' }}
        <div v-if="importReport.warnings?.length" class="import-warnings">
          <div v-for="(warn, index) in importReport.warnings" :key="`w-${index}`">{{ warn }}</div>
        </div>
        <div v-if="importReport.errors?.length" class="import-errors">
          <div v-for="err in importReport.errors" :key="`${err.line}-${err.message}`" class="mono">
            第 {{ err.line }} 行：{{ err.message }}<span v-if="err.title">（{{ err.scene }} / {{ err.title }}）</span>
          </div>
        </div>
      </div>
      <template #footer>
        <el-button @click="importVisible = false">关闭</el-button>
        <el-button :loading="importing" @click="runImport(true)">校验</el-button>
        <el-button type="primary" :loading="importing" @click="runImport(false)">正式导入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { UploadFile } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { Phrase, PhraseImportReport, PhraseTemplate } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'
import { useMediaQuery } from '@/composables/useMediaQuery'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)
const isMobile = useMediaQuery('(max-width: 768px)')

const scenes = [
  { value: 'GREETING', text: '开场白' },
  { value: 'FALLBACK', text: '兜底' },
  { value: 'TRANSFER_HUMAN', text: '转人工' },
  { value: 'CLOSING', text: '结束语' },
  { value: 'SERVICE_HOURS', text: '服务时间' },
  { value: 'ORDER_STATUS', text: '订单进度' },
  { value: 'SHIPPING', text: '发货物流' },
  { value: 'REFUND', text: '退款退货' },
  { value: 'INVOICE', text: '发票开具' },
  { value: 'ACCOUNT', text: '账号登录' },
  { value: 'PRICE', text: '价格优惠' },
  { value: 'COMPLAINT', text: '投诉安抚' },
  { value: 'BUSY', text: '排队提示' }
]

const rows = ref<Phrase[]>([])
const loading = ref(false)
const editorVisible = ref(false)
const editingId = ref<number | null>(null)
const saving = ref(false)
const form = reactive({
  scene: 'GREETING',
  title: '',
  content: '',
  sortNo: 0,
  enabled: true,
  remark: ''
})

const templatesVisible = ref(false)
const templates = ref<PhraseTemplate[]>([])
const applying = ref(false)
const usedScenes = computed(() => new Set(rows.value.map((row) => row.scene)))

const importVisible = ref(false)
const importText = ref('')
const importReport = ref<PhraseImportReport | null>(null)
const importing = ref(false)

function sceneLabel(value: string) {
  return scenes.find((scene) => scene.value === value)?.text || value
}

function formatTime(value?: string) {
  if (!value) return '—'
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

async function load() {
  loading.value = true
  try {
    rows.value = (await tenantApi.phrases()) || []
  } catch (error) {
    notifyError(error, '加载话术失败：')
  } finally {
    loading.value = false
  }
}

function openEditor(row?: Phrase) {
  editingId.value = row?.id || null
  form.scene = row?.scene || 'GREETING'
  form.title = row?.title || ''
  form.content = row?.content || ''
  form.sortNo = row?.sortNo || 0
  form.enabled = row ? row.enabled : true
  form.remark = row?.remark || ''
  editorVisible.value = true
}

async function save() {
  if (!form.content.trim()) return ElMessage.warning('话术内容不能为空')
  saving.value = true
  const payload = {
    scene: form.scene,
    title: form.title.trim(),
    content: form.content.trim(),
    sortNo: form.sortNo || 0,
    enabled: form.enabled,
    remark: form.remark.trim()
  }
  try {
    if (editingId.value) {
      await tenantApi.updatePhrase(editingId.value, payload)
      ElMessage.success('已保存')
    } else {
      await tenantApi.createPhrase(payload)
      ElMessage.success('已创建')
    }
    editorVisible.value = false
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function toggle(row: Phrase) {
  try {
    await tenantApi.togglePhrase(row.id, !row.enabled)
    ElMessage.success(row.enabled ? '已停用' : '已启用')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function remove(row: Phrase) {
  const label = row.title || sceneLabel(row.scene)
  try {
    await ElMessageBox.confirm(`将软删「${label}」，删除后不再生效。`, '删除话术', { type: 'warning' })
  } catch {
    return
  }
  try {
    await tenantApi.deletePhrase(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function openTemplates() {
  templatesVisible.value = true
  try {
    templates.value = (await tenantApi.phraseTemplates()) || []
  } catch (error) {
    notifyError(error, '加载模板失败：')
  }
}

async function applyTemplates() {
  applying.value = true
  try {
    const result = await tenantApi.applyPhraseTemplates()
    const suffix = result.skippedScenes?.length
      ? `，跳过 ${result.skippedScenes.map(sceneLabel).join('、')}`
      : ''
    ElMessage.success(`新建 ${result.created} 条${suffix}`)
    templatesVisible.value = false
    await load()
  } catch (error) {
    notifyError(error)
  } finally {
    applying.value = false
  }
}

function openImport() {
  importText.value = ''
  importReport.value = null
  importVisible.value = true
}

function downloadBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}

async function downloadTemplate() {
  try {
    const response = await tenantApi.phraseImportTemplate()
    downloadBlob(response.data, 'phrase-import-template.csv')
  } catch (error) {
    notifyError(error, '下载模板失败：')
  }
}

async function readImportFile(file: UploadFile) {
  if (!file.raw) return
  importText.value = await file.raw.text()
  importReport.value = null
  ElMessage.success(`已读取 ${file.name}`)
}

async function runImport(dryRun: boolean) {
  if (!importText.value.trim()) {
    return ElMessage.warning('先选择 .csv 文件或贴入 CSV 内容')
  }
  importing.value = true
  try {
    const report = await tenantApi.importPhrases(importText.value, dryRun)
    importReport.value = report
    if (dryRun) {
      ElMessage.success('校验完成')
    } else {
      ElMessage.success(`导入完成：新建 ${report.created}，更新 ${report.updated}`)
      await load()
    }
  } catch (error) {
    notifyError(error)
  } finally {
    importing.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.import-tools {
  display: flex;
  gap: 14px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.import-tip {
  margin: 0 0 10px;
  font-size: var(--faq-font-xs);
}

.import-report {
  margin-top: 14px;
  font-size: var(--faq-font-sm);
  line-height: 1.8;
}

.import-warnings {
  color: var(--faq-warning);
  margin-top: 6px;
}

.import-errors {
  color: var(--faq-danger);
  margin-top: 6px;
}
</style>
