<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import type { UploadFile } from 'element-plus'
import { request } from '@/utils/request'
import { useMediaQuery } from '@/composables/useMediaQuery'

interface Word {
  id: number
  word: string
  category: string
  action: string
  source?: string
  enabled: boolean
  updatedAt?: string
}

interface Page {
  items: Word[]
  total: number
}

interface TemplateVersion {
  code: string
  name: string
  version: string
  wordCount: number
  status: string
}

interface TemplateView {
  total: number
  counts: Record<string, number>
  versions: TemplateVersion[]
}

interface CheckHit {
  word: string
  category: string
  action: string
}

interface CheckResult {
  decision: string
  sanitized: string
  blocked: number
  masked: number
  warned: number
  hits: CheckHit[]
}

const rows = ref<Word[]>([])
const total = ref(0)
const loading = ref(false)
const query = reactive({ page: 1, size: 20, category: '', keyword: '' })

const template = ref<TemplateView | null>(null)

/** 平台词库只读浏览：和本租户词条共用一套分页结构，scope=builtin 由后端固定看租户 0。 */
const builtinVisible = ref(false)
const builtinLoading = ref(false)
const builtinRows = ref<Word[]>([])
const builtinTotal = ref(0)
const builtinQuery = reactive({ page: 1, size: 20, category: '', keyword: '' })

const categories = [
  { value: 'ILLEGAL', label: '违法违规' },
  { value: 'POLITICAL', label: '涉政敏感' },
  { value: 'PORN', label: '色情低俗' },
  { value: 'VIOLENCE', label: '暴力恐怖' },
  { value: 'ABUSE', label: '辱骂攻击' },
  { value: 'INSULT', label: '侮辱词' },
  { value: 'AD', label: '广告导流' },
  { value: 'PRIVACY', label: '隐私信息' }
]
const actions = [
  { value: 'BLOCK', label: '拦截' },
  { value: 'MASK', label: '打码' },
  { value: 'WARN', label: '仅告警' },
  { value: 'ALLOW', label: '白名单放行' }
]

function categoryLabel(value: string) {
  return categories.find((c) => c.value === value)?.label || value
}

function actionLabel(value: string) {
  return actions.find((a) => a.value === value)?.label || value
}

const isMobile = useMediaQuery('(max-width: 768px)')
const createVisible = ref(false)
const createForm = reactive({ word: '', category: 'AD', action: 'BLOCK' })
const createFormRef = ref<FormInstance>()
const createRules: FormRules = {
  word: [
    { required: true, message: '请填写词条', trigger: 'blur' },
    { max: 64, message: '词条不超过 64 个字符', trigger: 'blur' }
  ]
}

const editVisible = ref(false)
const editForm = reactive({ id: 0, word: '', category: 'AD', action: 'BLOCK', enabled: true })

const importVisible = ref(false)
const importForm = reactive({ filename: '导入.txt', content: '', preview: true })
interface ImportResult {
  parsed: number
  imported: number
  skipped: number
  errors: string[]
  sample: string[]
}

const importResult = ref<ImportResult | null>(null)

const checkForm = reactive({ text: '' })
const checking = ref(false)
const checkResult = ref<CheckResult | null>(null)

const templateTotal = computed(() => template.value?.total ?? 0)
const templateVersions = computed(() => template.value?.versions ?? [])
const listedCategories = computed(() =>
  categories.filter((c) => (template.value?.counts?.[c.value] ?? 0) > 0)
)
const ownTotal = computed(() => total.value)

const decisionType = computed(() => {
  const decision = checkResult.value?.decision
  if (decision === 'BLOCK') return 'error'
  if (decision === 'MASK') return 'warning'
  if (decision === 'WARN') return 'info'
  return 'success'
})
const decisionText = computed(() => {
  const decision = checkResult.value?.decision
  if (decision === 'BLOCK') return '会被拦截'
  if (decision === 'MASK') return '会被打码'
  if (decision === 'WARN') return '仅记录告警'
  if (decision === 'PASS') return '未命中，正常放行'
  return ''
})

async function load() {
  loading.value = true
  try {
    const data = await request<Page>({ url: '/sensitive-words', method: 'get', params: query })
    rows.value = data.items
    total.value = data.total
  } finally {
    loading.value = false
  }
}

async function loadTemplate() {
  template.value = await request<TemplateView>({ url: '/sensitive-words/template', method: 'get' })
}

async function openBuiltin() {
  builtinVisible.value = true
  builtinQuery.page = 1
  await loadBuiltin()
}

async function loadBuiltin() {
  builtinLoading.value = true
  try {
    const data = await request<Page>({
      url: '/sensitive-words',
      method: 'get',
      params: { ...builtinQuery, scope: 'builtin' }
    })
    builtinRows.value = data.items
    builtinTotal.value = data.total
  } finally {
    builtinLoading.value = false
  }
}

/** 平台词只读：命中平台词时给本租户加一条同名白名单即可豁免。 */
function whitelistFromBuiltin(row: Word) {
  builtinVisible.value = false
  createForm.word = row.word
  createForm.category = row.category
  createForm.action = 'ALLOW'
  createVisible.value = true
}

async function create() {
  const valid = await createFormRef.value?.validate().catch(() => false)
  if (!valid) return
  await request({ url: '/sensitive-words', method: 'post', data: createForm })
  ElMessage.success('已添加')
  createVisible.value = false
  createForm.word = ''
  await load()
}

function openEdit(row: Word) {
  editForm.id = row.id
  editForm.word = row.word
  editForm.category = row.category
  editForm.action = row.action
  editForm.enabled = row.enabled
  editVisible.value = true
}

async function saveEdit() {
  await request({
    url: `/sensitive-words/${editForm.id}`,
    method: 'put',
    data: { category: editForm.category, action: editForm.action, enabled: editForm.enabled }
  })
  ElMessage.success('已保存')
  editVisible.value = false
  await load()
}

async function toggle(row: Word) {
  await request({ url: `/sensitive-words/${row.id}`, method: 'put', data: { enabled: !row.enabled } })
  await load()
}

async function remove(row: Word) {
  await ElMessageBox.confirm(`删除「${row.word}」？`, '删除词条', { type: 'warning' })
  await request({ url: `/sensitive-words/${row.id}`, method: 'delete' })
  ElMessage.success('已删除')
  await load()
}

async function downloadTemplate(format: 'csv' | 'txt') {
  const response = (await request({
    url: '/sensitive-words/import-template',
    method: 'get',
    params: { format },
    responseType: 'blob'
  })) as unknown as { data: Blob }
  const url = URL.createObjectURL(response.data)
  const link = document.createElement('a')
  link.href = url
  link.download = `sensitive-words-template.${format}`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}

async function readImportFile(file: UploadFile) {
  if (!file.raw) return
  if (file.raw.size > 1024 * 1024) {
    ElMessage.warning('文件不能超过 1MB')
    return
  }
  importForm.content = await file.raw.text()
  importForm.filename = file.name || '导入.txt'
  importResult.value = null
}

async function runImport(preview: boolean) {
  if (!importForm.content.trim()) {
    ElMessage.warning('请先填写或选择导入内容')
    return
  }
  importResult.value = await request<ImportResult>({
    url: '/sensitive-words/import',
    method: 'post',
    data: { filename: importForm.filename, content: importForm.content, preview }
  })
  if (!preview) {
    ElMessage.success(`已导入 ${importResult.value.imported} 条`)
    importVisible.value = false
    importForm.content = ''
    await load()
  }
}

async function runCheck() {
  if (!checkForm.text.trim()) {
    ElMessage.warning('请先输入待检测文本')
    return
  }
  checking.value = true
  try {
    checkResult.value = await request<CheckResult>({
      url: '/sensitive-words/check',
      method: 'post',
      data: { text: checkForm.text }
    })
  } finally {
    checking.value = false
  }
}

onMounted(async () => {
  await Promise.all([load(), loadTemplate()])
})
</script>

<template>
  <div>
    <h2 class="page-title">敏感词</h2>
    <p class="page-sub">
      平台词库默认生效，租户可按需追加自己的行业词；命中动作支持拦截、打码、仅告警，白名单用于给平台词开例外。
    </p>

    <el-card class="template-card">
      <template #header>
        <div class="card-head">
          <span>平台词库</span>
          <el-tag size="small" type="success">始终生效</el-tag>
          <span class="muted">共 {{ templateTotal }} 条</span>
          <span v-for="v in templateVersions" :key="`${v.code}-${v.version}`" class="muted">
            {{ v.name }} {{ v.version }}（{{ v.wordCount }} 条，{{ v.status === 'ACTIVE' ? '启用' : '归档' }}）
          </span>
          <el-button v-if="templateTotal" size="small" @click="openBuiltin">查看词条</el-button>
        </div>
      </template>
      <div v-if="templateTotal" class="cat-grid">
        <div v-for="c in listedCategories" :key="c.value" class="cat-item">
          <span class="cat-name">{{ c.label }}</span>
          <span class="cat-count">{{ template?.counts?.[c.value] ?? 0 }}</span>
        </div>
      </div>
      <el-empty v-else description="未加载平台词库，请联系平台运营导入模板" :image-size="60" />
      <p class="muted hint">
        平台词库对所有租户始终生效，可点「查看词条」只读浏览；需要豁免时，加一条同名词并选「白名单放行」。本租户当前自定义词 {{ ownTotal }} 条。
      </p>
    </el-card>

    <el-drawer v-model="builtinVisible" title="平台词库（只读）" size="720px">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="平台词对所有租户始终生效；命中平台词时，在本租户词里加一条同名词并选「白名单放行」即可豁免。"
      />
      <div class="toolbar" style="margin-top: 14px">
        <el-input
          v-model="builtinQuery.keyword"
          placeholder="搜索词条"
          clearable
          style="width: 200px"
          @keyup.enter="loadBuiltin"
        />
        <el-select v-model="builtinQuery.category" placeholder="全部类别" clearable style="width: 140px" @change="loadBuiltin">
          <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
        </el-select>
        <el-button @click="loadBuiltin">查询</el-button>
        <div class="spacer"></div>
        <span class="muted">共 {{ builtinTotal }} 条</span>
      </div>
      <el-table v-loading="builtinLoading" :data="builtinRows" max-height="520" empty-text="没有匹配的词条">
        <el-table-column prop="word" label="词条" min-width="180" class-name="mono" />
        <el-table-column label="类别" width="110">
          <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column label="动作" width="110">
          <template #default="{ row }">
            <el-tag :type="row.action === 'BLOCK' ? 'danger' : row.action === 'ALLOW' ? 'success' : 'warning'" size="small">
              {{ actionLabel(row.action) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110">
          <template #default="{ row }">
            <el-button link type="primary" @click="whitelistFromBuiltin(row)">加白名单</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-model:current-page="builtinQuery.page"
        :page-size="builtinQuery.size"
        :total="builtinTotal"
        layout="total, prev, pager, next"
        class="pager-row"
        @current-change="loadBuiltin"
      />
    </el-drawer>

    <el-card style="margin-top: 16px">
      <div class="toolbar">
        <el-input v-model="query.keyword" placeholder="搜索词条" clearable style="width: 220px" @keyup.enter="load" />
        <el-select v-model="query.category" placeholder="全部类别" clearable style="width: 140px" @change="load">
          <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
        </el-select>
        <el-button @click="load">查询</el-button>
        <div class="spacer"></div>
        <el-button @click="importVisible = true">批量导入</el-button>
        <el-button type="primary" @click="createVisible = true">新增词条</el-button>
      </div>

      <el-table v-if="!isMobile" v-loading="loading" :data="rows" empty-text="本租户还没有自定义词条，平台词库已在生效">
        <el-table-column prop="word" label="词条" min-width="180" />
        <el-table-column label="类别" width="110">
          <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column label="动作" width="110">
          <template #default="{ row }">
            <el-tag :type="row.action === 'BLOCK' ? 'danger' : row.action === 'ALLOW' ? 'success' : 'warning'" size="small">
              {{ actionLabel(row.action) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="90">
          <template #default="{ row }">{{ row.source === 'IMPORT' ? '导入' : '手填' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180">
          <template #default="{ row }">
            <el-button link @click="openEdit(row)">编辑</el-button>
            <el-button link @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="isMobile" v-loading="loading" class="mobile-cards">
        <div v-for="row in rows" :key="row.id" class="mobile-card">
          <div class="mobile-card-top">
            <span class="mono">{{ row.word }}</span>
            <el-tag :type="row.action === 'BLOCK' ? 'danger' : row.action === 'ALLOW' ? 'success' : 'warning'" size="small">
              {{ actionLabel(row.action) }}
            </el-tag>
          </div>
          <div class="mobile-card-meta">
            {{ categoryLabel(row.category) }} · {{ row.source === 'IMPORT' ? '导入' : '手填' }} ·
            {{ row.enabled ? '启用' : '停用' }}
          </div>
          <div class="mobile-card-actions">
            <el-button link @click="openEdit(row)">编辑</el-button>
            <el-button link @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </div>
        </div>
        <el-empty v-if="!rows.length" description="本租户还没有自定义词条，平台词库已在生效" :image-size="60" />
      </div>
      <el-pagination
        v-model:current-page="query.page"
        :page-size="query.size"
        :total="total"
        layout="total, prev, pager, next"
        class="pager-row"
        @current-change="load"
      />
    </el-card>

    <el-card style="margin-top: 16px">
      <template #header>
        <div class="card-head"><span>试跑检测</span><span class="muted">按平台词库 + 本租户词 + 白名单实时匹配，不落库</span></div>
      </template>
      <el-input
        v-model="checkForm.text" type="textarea" :rows="3" maxlength="5000" show-word-limit
        placeholder="粘贴一段待发布的答案或用户提问，例如：加微信领取资料"
      />
      <div class="toolbar" style="margin-top: 10px">
        <el-button type="primary" :loading="checking" @click="runCheck">检测</el-button>
      </div>
      <div v-if="checkResult" class="check-result">
        <el-alert
          :type="decisionType" :closable="false" show-icon
          :title="`${decisionText}：拦截 ${checkResult.blocked} 条 · 打码 ${checkResult.masked} 条 · 告警 ${checkResult.warned} 条`"
        />
        <div v-if="checkResult.hits.length" class="hits">
          <el-tag
            v-for="(hit, idx) in checkResult.hits" :key="idx" size="small"
            :type="hit.action === 'BLOCK' ? 'danger' : hit.action === 'WARN' ? 'info' : 'warning'"
          >
            {{ hit.word }} · {{ categoryLabel(hit.category) }} · {{ actionLabel(hit.action) }}
          </el-tag>
        </div>
        <div v-if="checkResult.masked" class="sanitized">
          <span class="muted">打码后：</span>{{ checkResult.sanitized }}
        </div>
      </div>
    </el-card>

    <el-dialog v-model="createVisible" title="新增敏感词" width="420px">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-position="top">
        <el-form-item label="词条" prop="word"><el-input v-model="createForm.word" maxlength="64" /></el-form-item>
        <el-form-item label="类别">
          <el-select v-model="createForm.category" style="width: 100%">
            <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="命中动作">
          <el-select v-model="createForm.action" style="width: 100%">
            <el-option v-for="a in actions" :key="a.value" :label="a.label" :value="a.value" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" @click="create">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" :title="`编辑词条 ${editForm.word}`" width="420px">
      <el-form label-position="top">
        <el-form-item label="类别">
          <el-select v-model="editForm.category" style="width: 100%">
            <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="命中动作">
          <el-select v-model="editForm.action" style="width: 100%">
            <el-option v-for="a in actions" :key="a.value" :label="a.label" :value="a.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="editForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="importVisible" title="批量导入" width="560px">
      <div class="import-tools">
        <span class="muted">下载模板：</span>
        <el-button link type="primary" @click="downloadTemplate('csv')">CSV（含类别与动作）</el-button>
        <el-button link type="primary" @click="downloadTemplate('txt')">TXT（每行一词）</el-button>
      </div>
      <el-form label-position="top">
        <el-form-item label="内容（每行一词，或 word,category,action；# 开头为注释）">
          <el-input v-model="importForm.content" type="textarea" :rows="8" placeholder="示例：&#10;退款到账时间,AD,MASK&#10;最便宜" />
        </el-form-item>
        <el-form-item label="或从 txt / csv 文件读取（≤ 1MB，读取后可在上方继续编辑）">
          <el-upload :auto-upload="false" :show-file-list="false" accept=".csv,.txt" :on-change="readImportFile">
            <el-button>选择文件</el-button>
          </el-upload>
        </el-form-item>
      </el-form>
      <el-alert v-if="importResult" type="info" :closable="false" style="margin-bottom: 10px">
        解析 {{ importResult.parsed }} 条，导入 {{ importResult.imported }} 条，跳过 {{ importResult.skipped }} 条，错误
        {{ importResult.errors.length }} 条
      </el-alert>
      <template #footer>
        <el-button @click="runImport(true)">仅预览</el-button>
        <el-button type="primary" @click="runImport(false)">确认导入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.card-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.muted {
  color: var(--faq-text-tertiary);
  font-size: 12px;
}
.import-tools {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.cat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 10px;
}
.cat-item {
  display: flex;
  justify-content: space-between;
  padding: 10px 12px;
  background: var(--faq-bg-fill);
  border-radius: 6px;
}
.cat-name {
  color: var(--faq-text-secondary);
  font-size: 13px;
}
.cat-count {
  font-weight: 600;
  color: var(--faq-text);
}
.hint {
  margin: 12px 0 0;
}
.hits {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 10px;
}
.sanitized {
  margin-top: 10px;
  font-size: 13px;
  color: var(--faq-text);
}
</style>

