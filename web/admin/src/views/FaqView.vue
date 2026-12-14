<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>FAQ 管理</h2>
        <p>维护问题、答案、分类、标签与同义问法。状态流转按草稿 → 待审 → 已发布执行，发布后才会被召回。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button @click="openImport">批量导入</el-button>
        <el-button @click="exportCsv">导出 CSV</el-button>
        <el-button type="primary" @click="openEditor()">新建 FAQ</el-button>
      </div>
    </div>

    <div class="card">
      <div class="toolbar">
        <el-input
          v-model="filters.keyword"
          class="grow"
          placeholder="搜索问题或答案"
          clearable
          @keyup.enter="search"
          @clear="search"
        />
        <el-select v-model="filters.status" placeholder="全部状态" clearable style="width: 130px" @change="search">
          <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
        <el-select v-model="filters.categoryId" placeholder="全部分类" clearable style="width: 150px" @change="search">
          <el-option v-for="cat in categories" :key="cat.id" :label="cat.name" :value="cat.id" />
        </el-select>
        <el-select v-model="filters.tag" placeholder="全部标签" clearable style="width: 150px" @change="search">
          <el-option v-for="tag in tags" :key="tag.tag" :label="`${tag.tag} (${tag.count})`" :value="tag.tag" />
        </el-select>
        <el-button type="primary" plain @click="search">查询</el-button>
      </div>

      <div v-if="selected.length" class="bulk-bar">
        <span>已选 {{ selected.length }} 条</span>
        <div class="toolbar">
          <el-button size="small" @click="batchStatus('PENDING', '提交审核')">批量提交审核</el-button>
          <el-button size="small" @click="batchStatus('PUBLISHED', '发布')">批量发布</el-button>
          <el-button size="small" @click="batchStatus('OFFLINE', '下线')">批量下线</el-button>
          <el-button size="small" @click="tagDialog = true">批量打标签</el-button>
          <el-button size="small" type="danger" plain @click="batchDelete">批量删除</el-button>
          <el-button size="small" text @click="clearSelection">取消选择</el-button>
        </div>
      </div>

      <el-table
        v-if="!isMobile"
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        row-key="id"
        stripe
        :max-height="tableMax"
        empty-text="没有符合条件的 FAQ"
        @selection-change="onSelectionChange"
      >
        <el-table-column type="selection" width="44" />
        <el-table-column prop="id" label="ID" width="86" class-name="mono" />
        <el-table-column prop="question" label="问题" min-width="260">
          <template #default="{ row }">
            <div class="question-cell">{{ row.question }}</div>
            <div v-if="row.synonyms?.length" class="muted sub-line">
              同义问法 {{ row.synonyms.length }} 条
            </div>
          </template>
        </el-table-column>
        <el-table-column label="分类" width="120">
          <template #default="{ row }">{{ categoryName(row.categoryId) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)" effect="light">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="weight" label="权重" width="72" />
        <el-table-column label="标签" min-width="150">
          <template #default="{ row }">
            <el-tag v-for="tag in (row.tags || []).slice(0, 3)" :key="tag" size="small" effect="plain" class="tag-gap">
              {{ tag }}
            </el-tag>
            <span v-if="(row.tags || []).length > 3" class="muted"> +{{ row.tags.length - 3 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="260" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button link type="primary" @click="openEditor(row.id)">编辑</el-button>
              <el-button v-if="row.status === 'DRAFT'" link type="primary" @click="transition(row, 'submit', '提交审核')">
                提交审核
              </el-button>
              <el-button v-if="row.status === 'PENDING'" link type="success" @click="transition(row, 'publish', '发布')">
                发布
              </el-button>
              <el-button v-if="row.status === 'PENDING'" link type="warning" @click="transition(row, 'reject', '驳回')">
                驳回
              </el-button>
              <el-button v-if="row.status === 'PUBLISHED'" link type="warning" @click="transition(row, 'offline', '下线')">
                下线
              </el-button>
              <el-button v-if="row.status === 'OFFLINE'" link type="success" @click="transition(row, 'publish', '重新发布')">
                重新发布
              </el-button>
              <el-button link @click="openVersions(row)">版本</el-button>
              <el-button link type="danger" @click="removeFaq(row)">删除</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <!-- 手机端：表格 7 列在 390 宽只能横着拖，改成逐条卡片，主问题与动作都在首屏 -->
      <div v-else v-loading="loading" class="mobile-cards">
        <div v-if="!rows.length" class="empty">没有符合条件的 FAQ</div>
        <article v-for="row in rows" :key="row.id" class="mobile-card">
          <div class="mobile-card-top">
            <el-tag :type="statusType(row.status)" effect="light" size="small">{{ statusLabel(row.status) }}</el-tag>
            <span class="muted mono">#{{ row.id }}</span>
            <span class="muted">权重 {{ row.weight }}</span>
          </div>
          <div class="mobile-card-title">{{ row.question }}</div>
          <div v-if="row.answer" class="mobile-card-text line-2">{{ row.answer }}</div>
          <div class="mobile-card-meta muted">
            {{ categoryName(row.categoryId) }}
            <template v-if="row.synonyms?.length"> · 同义 {{ row.synonyms.length }} 条</template>
            <template v-if="row.tags?.length"> · {{ row.tags.slice(0, 3).join(' / ') }}</template>
          </div>
          <div class="row-actions mobile-card-actions">
            <el-button link type="primary" @click="openEditor(row.id)">编辑</el-button>
            <el-button v-if="row.status === 'DRAFT'" link type="primary" @click="transition(row, 'submit', '提交审核')">
              提交审核
            </el-button>
            <el-button v-if="row.status === 'PENDING'" link type="success" @click="transition(row, 'publish', '发布')">
              发布
            </el-button>
            <el-button v-if="row.status === 'PENDING'" link type="warning" @click="transition(row, 'reject', '驳回')">
              驳回
            </el-button>
            <el-button v-if="row.status === 'PUBLISHED'" link type="warning" @click="transition(row, 'offline', '下线')">
              下线
            </el-button>
            <el-button v-if="row.status === 'OFFLINE'" link type="success" @click="transition(row, 'publish', '重新发布')">
              重新发布
            </el-button>
            <el-button link @click="openVersions(row)">版本</el-button>
            <el-button link type="danger" @click="removeFaq(row)">删除</el-button>
          </div>
        </article>
      </div>

      <div class="pager">
        <span class="muted">共 {{ total }} 条</span>
        <el-pagination
          v-model:current-page="filters.page"
          v-model:page-size="filters.size"
          :total="total"
          :page-sizes="[10, 20, 50, 100]"
          layout="sizes, prev, pager, next, jumper"
          @current-change="load"
          @size-change="search"
        />
      </div>
    </div>

    <el-dialog v-model="editorVisible" :title="editingId ? `编辑 FAQ #${editingId}` : '新建 FAQ'" width="720px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="问题" required>
          <el-input v-model="form.question" maxlength="500" show-word-limit placeholder="用户提问时按这个匹配" />
        </el-form-item>
        <el-form-item label="答案" required>
          <el-input v-model="form.answer" type="textarea" :rows="6" placeholder="支持纯文本 / Markdown / 链接" />
        </el-form-item>
        <div class="form-grid">
          <el-form-item label="答案类型">
            <el-select v-model="form.answerType">
              <el-option label="纯文本" value="TEXT" />
              <el-option label="Markdown" value="MARKDOWN" />
              <el-option label="链接" value="LINK" />
            </el-select>
          </el-form-item>
          <el-form-item label="分类">
            <el-select v-model="form.categoryId" clearable placeholder="不归分类">
              <el-option v-for="cat in categories" :key="cat.id" :label="cat.name" :value="cat.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="标签">
            <el-input v-model="form.tagsText" placeholder="多个用英文或中文逗号分隔" />
          </el-form-item>
          <el-form-item label="权重">
            <el-input-number v-model="form.weight" :min="0" :max="100" controls-position="right" />
          </el-form-item>
          <el-form-item label="同义问法" class="span-2">
            <el-input v-model="form.synonymsText" placeholder="用户可能用这些说法提问，多个用逗号分隔" />
          </el-form-item>
        </div>
        <el-form-item v-if="!editingId">
          <el-checkbox v-model="form.publish">创建后立即发布（跳过审核流）</el-checkbox>
        </el-form-item>
        <el-alert
          v-if="editorMeta"
          type="info"
          :closable="false"
          :title="editorMeta"
        />
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveFaq">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="tagDialog" title="批量打标签" width="480px">
      <el-form label-position="top">
        <el-form-item label="标签">
          <el-input v-model="tagForm.tags" placeholder="如：财务,退款" />
        </el-form-item>
        <el-form-item label="操作方式">
          <el-radio-group v-model="tagForm.mode">
            <el-radio value="ADD">追加</el-radio>
            <el-radio value="REMOVE">移除</el-radio>
            <el-radio value="REPLACE">整体覆盖</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="tagDialog = false">取消</el-button>
        <el-button type="primary" @click="batchTags">执行</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="versionsVisible" :title="`版本历史 · FAQ #${versionsFaqId}`" size="640px">
      <div v-loading="versionsLoading">
        <el-empty v-if="!versionsLoading && !versions.length" description="还没有版本快照，发布后才会生成" />
        <div v-for="version in versions" :key="version.id" class="version-card">
          <div class="version-head">
            <strong>v{{ version.versionNo }}</strong>
            <el-tag size="small" effect="plain">{{ statusLabel(version.status) }}</el-tag>
            <span class="muted">{{ formatTime(version.createdAt) }}</span>
            <span class="muted">{{ version.operator }}</span>
            <el-button size="small" text type="primary" @click="rollback(version)">回滚到此版本</el-button>
          </div>
          <div class="version-question">{{ version.question }}</div>
          <div class="version-answer">{{ version.answer }}</div>
        </div>
      </div>
    </el-drawer>

    <el-dialog v-model="importVisible" title="导入 FAQ" width="760px">
      <div class="import-tools">
        <span class="muted">下载模板：</span>
        <el-button link type="primary" @click="downloadImportTemplate('csv')">CSV（多列，含标签与状态）</el-button>
        <el-button link type="primary" @click="downloadImportTemplate('txt')">TXT（每行 问题|答案）</el-button>
        <el-upload :auto-upload="false" :show-file-list="false" accept=".csv,.txt" :on-change="readImportFile">
          <el-button link type="primary">选择 .csv / .txt 文件</el-button>
        </el-upload>
      </div>
      <p class="muted import-tip">
        CSV：第一行是表头 <span class="mono">question,answer,answerType,tags,synonyms,weight,status</span>；
        TXT：每行一条 <span class="mono">问题|答案</span>，只切第一个竖线。
        两种格式都以 # 开头的行会被忽略。建议先点「校验」确认没有问题，再正式导入。
      </p>
      <div class="import-format">
        <span class="muted">解析格式：</span>
        <el-radio-group v-model="importFormat" size="small">
          <el-radio-button value="csv">CSV（多列）</el-radio-button>
          <el-radio-button value="txt">TXT（问题|答案）</el-radio-button>
        </el-radio-group>
        <span class="muted">选择文件后按扩展名自动切换</span>
      </div>
      <el-input
        v-model="importText"
        type="textarea"
        :rows="14"
        :placeholder="
          importFormat === 'txt'
            ? '怎么创建销售订单|在「销售」→「订单」里点新建，选客户和商品后保存。'
            : 'question,answer,answerType,tags,synonyms,weight,status'
        "
      />
      <div v-if="importReport" class="import-report">
        <strong>{{ importReport.dryRun ? '校验结果' : '导入结果' }}：</strong>
        共 {{ importReport.total }} 行，新增 {{ importReport.created }}，更新 {{ importReport.updated }}，跳过
        {{ importReport.skipped }}{{ importReport.dryRun ? '（未写入数据库）' : '' }}
        <div v-if="importReport.errors?.length" class="import-errors">
          <div v-for="err in importReport.errors" :key="`${err.line}-${err.message}`" class="mono">
            第 {{ err.line }} 行：{{ err.message }}<span v-if="err.question">（{{ err.question }}）</span>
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
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { UploadFile } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { Category, FaqItem, FaqVersion, ImportReport, TagCount } from '@/api/types'
import { errorMessage, notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'
import { useMediaQuery } from '@/composables/useMediaQuery'
const { tableMax } = useTableFill(() => tableRef.value)

// 768 以下换卡片列表：7 列表格在手机上一行只能看到一个半列
const isMobile = useMediaQuery('(max-width: 768px)')

const route = useRoute()

const statusOptions = [
  { value: 'DRAFT', label: '草稿' },
  { value: 'PENDING', label: '待审' },
  { value: 'PUBLISHED', label: '已发布' },
  { value: 'OFFLINE', label: '已下线' }
]

const rows = ref<FaqItem[]>([])
const total = ref(0)
const loading = ref(false)
const categories = ref<Category[]>([])
const tags = ref<TagCount[]>([])
const selected = ref<FaqItem[]>([])
const tableRef = ref()

const filters = reactive({
  page: 1,
  size: 20,
  status: '',
  keyword: '',
  categoryId: null as number | null,
  tag: ''
})

const editorVisible = ref(false)
const editingId = ref<number | null>(null)
const editingDoc = ref<FaqItem | null>(null)
const saving = ref(false)
const form = reactive({
  question: '',
  answer: '',
  answerType: 'TEXT',
  categoryId: null as number | null,
  tagsText: '',
  synonymsText: '',
  weight: 0,
  publish: false
})

const tagDialog = ref(false)
const tagForm = reactive({ tags: '', mode: 'ADD' })

const versionsVisible = ref(false)
const versionsLoading = ref(false)
const versionsFaqId = ref(0)
const versions = ref<FaqVersion[]>([])

const importVisible = ref(false)
const importText = ref('')
const importFormat = ref<'csv' | 'txt'>('csv')
const importReport = ref<ImportReport | null>(null)
const importing = ref(false)

const editorMeta = computed(() => {
  const doc = editingDoc.value
  if (!doc) return ''
  const parts: string[] = []
  if (doc.submittedBy) parts.push(`提交人 ${doc.submittedBy} · ${formatTime(doc.submittedAt)}`)
  if (doc.publishedBy) parts.push(`发布人 ${doc.publishedBy} · ${formatTime(doc.publishedAt)}`)
  return parts.join('　|　')
})

function statusLabel(status: string) {
  return statusOptions.find((item) => item.value === status)?.label || status
}

function statusType(status: string) {
  if (status === 'PUBLISHED') return 'success'
  if (status === 'PENDING') return 'warning'
  if (status === 'OFFLINE') return 'info'
  return ''
}

function categoryName(id: number | null) {
  if (!id) return '—'
  return categories.value.find((cat) => cat.id === id)?.name || `#${id}`
}

function formatTime(value?: string | null) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return date.toLocaleString('zh-CN', { hour12: false })
}

function splitList(value: string) {
  return (value || '')
    .split(/[,，]/)
    .map((item) => item.trim())
    .filter(Boolean)
}

async function loadMeta() {
  try {
    const [catList, tagList] = await Promise.all([tenantApi.categories(), tenantApi.tags()])
    categories.value = catList || []
    tags.value = tagList || []
  } catch (error) {
    notifyError(error, '加载分类或标签失败：')
  }
}

async function load() {
  loading.value = true
  try {
    const data = await tenantApi.listFaq({
      page: filters.page,
      size: filters.size,
      status: filters.status || undefined,
      keyword: filters.keyword || undefined,
      categoryId: filters.categoryId,
      tag: filters.tag || undefined
    })
    total.value = data.total || 0
    const pages = Math.max(1, Math.ceil(total.value / filters.size))
    if (filters.page > pages) {
      filters.page = pages
      loading.value = false
      return load()
    }
    rows.value = data.records || []
    selected.value = []
    await nextTick()
    tableRef.value?.clearSelection()
  } catch (error) {
    notifyError(error, '加载 FAQ 失败：')
  } finally {
    loading.value = false
  }
}

function search() {
  filters.page = 1
  load()
}

function onSelectionChange(value: FaqItem[]) {
  selected.value = value
}

function clearSelection() {
  tableRef.value?.clearSelection()
  selected.value = []
}

async function openEditor(id?: number) {
  editingId.value = id || null
  editingDoc.value = null
  form.question = ''
  form.answer = ''
  form.answerType = 'TEXT'
  form.categoryId = null
  form.tagsText = ''
  form.synonymsText = ''
  form.weight = 0
  form.publish = false
  if (id) {
    try {
      const doc = await tenantApi.getFaq(id)
      editingDoc.value = doc
      form.question = doc.question
      form.answer = doc.answer
      form.answerType = doc.answerType
      form.categoryId = doc.categoryId
      form.tagsText = (doc.tags || []).join(',')
      form.synonymsText = (doc.synonyms || []).join(',')
      form.weight = doc.weight
    } catch (error) {
      notifyError(error, '读取 FAQ 失败：')
      return
    }
  }
  editorVisible.value = true
}

async function saveFaq() {
  if (!form.question.trim()) return ElMessage.warning('问题不能为空')
  if (!form.answer.trim()) return ElMessage.warning('答案不能为空')
  const payload = {
    question: form.question.trim(),
    answer: form.answer.trim(),
    answerType: form.answerType,
    categoryId: form.categoryId || null,
    tags: splitList(form.tagsText),
    synonyms: splitList(form.synonymsText),
    weight: form.weight || 0,
    ...(editingId.value ? {} : { publish: form.publish })
  }
  saving.value = true
  try {
    if (editingId.value) {
      await tenantApi.updateFaq(editingId.value, payload)
      ElMessage.success('已保存')
    } else {
      await tenantApi.createFaq(payload)
      ElMessage.success(payload.publish ? '已创建并发布' : '已创建，当前为草稿')
    }
    editorVisible.value = false
    await Promise.all([load(), loadMeta()])
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}

async function transition(row: FaqItem, action: 'submit' | 'publish' | 'reject' | 'offline', label: string) {
  try {
    await ElMessageBox.confirm(`将 FAQ #${row.id}「${row.question}」${label}？`, `确认${label}`, { type: 'warning' })
  } catch {
    return
  }
  try {
    await tenantApi.transition(row.id, action)
    ElMessage.success(`${label}成功`)
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function removeFaq(row: FaqItem) {
  try {
    await ElMessageBox.confirm(
      `将软删 FAQ #${row.id}「${row.question}」。软删后不再被召回，历史调用日志仍可追溯。`,
      '删除 FAQ',
      { type: 'warning', confirmButtonText: '删除' }
    )
  } catch {
    return
  }
  try {
    await tenantApi.deleteFaq(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function batchStatus(status: string, label: string) {
  if (!selected.value.length) return
  try {
    await ElMessageBox.confirm(
      `将对 ${selected.value.length} 条 FAQ 执行「${label}」，状态不允许的条目会被跳过并列出原因。继续？`,
      `批量${label}`,
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    const result = await tenantApi.batchStatus(selected.value.map((row) => row.id), status)
    reportBatch(result.succeeded, result.failed.length, result.failed)
    clearSelection()
    await Promise.all([load(), loadMeta()])
  } catch (error) {
    notifyError(error)
  }
}

async function batchDelete() {
  if (!selected.value.length) return
  try {
    await ElMessageBox.confirm(
      `将软删 ${selected.value.length} 条 FAQ。软删后不再被召回，历史调用日志仍可追溯。`,
      '批量删除',
      { type: 'warning', confirmButtonText: '删除' }
    )
  } catch {
    return
  }
  const failed: { id: number; message: string }[] = []
  for (const row of selected.value) {
    try {
      await tenantApi.deleteFaq(row.id)
    } catch (error) {
      failed.push({ id: row.id, message: errorMessage(error) })
    }
  }
  reportBatch(selected.value.length - failed.length, failed.length, failed)
  clearSelection()
  await Promise.all([load(), loadMeta()])
}

function reportBatch(succeeded: number, failedCount: number, failed: { id: number; message: string }[]) {
  if (failedCount) {
    const lines = failed.slice(0, 5).map((item) => `#${item.id}：${item.message}`)
    if (failedCount > 5) lines.push(`… 其余 ${failedCount - 5} 条省略`)
    ElMessage.error({ message: `成功 ${succeeded} 条，失败 ${failedCount} 条\n${lines.join('\n')}`, duration: 6000 })
  } else {
    ElMessage.success(`成功 ${succeeded} 条`)
  }
}

async function batchTags() {
  const tagList = splitList(tagForm.tags)
  if (tagForm.mode !== 'REPLACE' && !tagList.length) return ElMessage.warning('先填标签')
  try {
    const result = await tenantApi.batchTags(selected.value.map((row) => row.id), tagList, tagForm.mode)
    reportBatch(result.succeeded, result.failed.length, result.failed)
    tagDialog.value = false
    tagForm.tags = ''
    clearSelection()
    await Promise.all([load(), loadMeta()])
  } catch (error) {
    notifyError(error)
  }
}

async function openVersions(row: FaqItem) {
  versionsFaqId.value = row.id
  versionsVisible.value = true
  versionsLoading.value = true
  versions.value = []
  try {
    versions.value = await tenantApi.versions(row.id)
  } catch (error) {
    notifyError(error, '加载版本失败：')
  } finally {
    versionsLoading.value = false
  }
}

async function rollback(version: FaqVersion) {
  try {
    await ElMessageBox.confirm(`将 FAQ #${versionsFaqId.value} 回滚到 v${version.versionNo}？`, '确认回滚', {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await tenantApi.rollback(versionsFaqId.value, version.id)
    ElMessage.success('已回滚')
    versionsVisible.value = false
    await load()
  } catch (error) {
    notifyError(error)
  }
}

async function exportCsv() {
  try {
    const response = await tenantApi.exportCsv()
    downloadBlob(response.data, `faq-export-${new Date().toISOString().slice(0, 10)}.csv`)
    ElMessage.success('已开始下载')
  } catch (error) {
    notifyError(error, '导出失败：')
  }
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

async function downloadImportTemplate(format: 'csv' | 'txt') {
  try {
    const response = await tenantApi.importTemplate(format)
    downloadBlob(response.data, `faq-import-template.${format}`)
  } catch (error) {
    notifyError(error, '下载模板失败：')
  }
}

async function readImportFile(file: UploadFile) {
  if (!file.raw) return
  importFormat.value = (file.name || '').toLowerCase().endsWith('.txt') ? 'txt' : 'csv'
  importText.value = await file.raw.text()
  importReport.value = null
  ElMessage.success(`已读取 ${file.name}（按 ${importFormat.value.toUpperCase()} 解析）`)
}

function openImport() {
  importText.value = ''
  importFormat.value = 'csv'
  importReport.value = null
  importVisible.value = true
}

async function runImport(dryRun: boolean) {
  if (!importText.value.trim()) {
    return ElMessage.warning('先选择 .csv / .txt 文件或贴入内容')
  }
  importing.value = true
  try {
    const report = await tenantApi.importCsv(importText.value, dryRun, importFormat.value)
    importReport.value = report
    if (dryRun) {
      ElMessage.success('校验完成')
    } else {
      ElMessage.success('导入完成')
      await Promise.all([load(), loadMeta()])
    }
  } catch (error) {
    notifyError(error)
  } finally {
    importing.value = false
  }
}

onMounted(async () => {
  await loadMeta()
  await load()
  const editId = route.query.edit
  if (editId) {
    const id = Number(editId)
    if (Number.isFinite(id) && id > 0) await openEditor(id)
  }
})
</script>

<style scoped>
.bulk-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin: 14px 0;
  padding: 10px 12px;
  border: 1px solid var(--faq-primary-border);
  border-radius: var(--faq-radius-md);
  background: var(--faq-primary-bg);
  font-size: var(--faq-font-sm);
}

.question-cell {
  font-weight: 500;
  color: var(--faq-text);
  overflow-wrap: anywhere;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.sub-line {
  margin-top: 3px;
  font-size: var(--faq-font-xs);
}

.tag-gap {
  margin-right: 4px;
}

.version-card {
  border: 1px solid var(--line);
  border-radius: var(--faq-radius-md);
  padding: 12px;
  margin-bottom: 10px;
}

.version-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: var(--faq-font-xs);
}

.version-question {
  margin-top: 8px;
  font-weight: 600;
}

.version-answer {
  margin-top: 6px;
  color: var(--muted);
  font-size: var(--faq-font-sm);
  white-space: pre-wrap;
  max-height: 160px;
  overflow: auto;
}

.import-tools {
  display: flex;
  gap: 14px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.import-format {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  margin: 4px 0 10px;
}

.import-tip {
  margin: 0 0 10px;
  font-size: var(--faq-font-xs);
}

.import-report {
  margin-top: 14px;
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: var(--faq-radius-md);
  background: var(--faq-bg-fill);
  font-size: var(--faq-font-sm);
}

.import-errors {
  margin-top: 8px;
  max-height: 180px;
  overflow: auto;
  padding: 8px;
  border: 1px solid var(--faq-danger-border);
  border-radius: var(--faq-radius-sm);
  background: var(--faq-danger-bg);
  font-size: var(--faq-font-xs);
}
</style>
