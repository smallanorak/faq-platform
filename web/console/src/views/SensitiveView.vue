<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request } from '@/utils/request'

interface Word {
  id: number
  word: string
  category: string
  action: string
  enabled: boolean
  updatedAt?: string
}

interface Page {
  items: Word[]
  total: number
}

const rows = ref<Word[]>([])
const total = ref(0)
const loading = ref(false)
const query = reactive({ page: 1, size: 20, category: '', keyword: '' })

const createVisible = ref(false)
const createForm = reactive({ word: '', category: 'ILLEGAL', action: 'BLOCK' })

const importVisible = ref(false)
const importForm = reactive({ filename: '导入.txt', content: '', preview: true })
interface ImportResult {
  parsed: number
  imported: number
  skipped: number
  errors: number
}

const importResult = ref<ImportResult | null>(null)

const categories = [
  { value: 'ILLEGAL', label: '违法违规' },
  { value: 'POLITICS', label: '涉政敏感' },
  { value: 'PORN', label: '色情低俗' },
  { value: 'VIOLENCE', label: '暴力恐怖' },
  { value: 'AD', label: '广告导流' },
  { value: 'COMPETITOR', label: '竞品词' },
  { value: 'CUSTOM', label: '自定义' }
]
const actions = [
  { value: 'BLOCK', label: '拦截' },
  { value: 'MASK', label: '打码' },
  { value: 'WARN', label: '仅告警' }
]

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

async function create() {
  await request({ url: '/sensitive-words', method: 'post', data: createForm })
  ElMessage.success('已添加')
  createVisible.value = false
  createForm.word = ''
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

async function runImport(preview: boolean) {
  importResult.value = await request<ImportResult>({
    url: '/sensitive-words/import',
    method: 'post',
    data: { filename: importForm.filename, content: importForm.content, preview }
  })
  if (!preview) {
    ElMessage.success(`已导入 ${importResult.value.imported} 条`)
    importVisible.value = false
    await load()
  }
}

onMounted(load)
</script>

<template>
  <div>
    <h2 class="page-title">敏感词</h2>
    <p class="page-sub">平台模板词始终生效，且只披露类别与条数；这里维护你租户自己的补充词与白名单。</p>

    <el-card>
      <div class="toolbar">
        <el-input v-model="query.keyword" placeholder="搜索词条" clearable style="width: 220px" @keyup.enter="load" />
        <el-select v-model="query.category" placeholder="全部类别" clearable style="width: 140px" @change="load">
          <el-option v-for="c in categories" :key="c.value" :label="c.label" :value="c.value" />
        </el-select>
        <el-button @click="load">查询</el-button>
        <div style="flex: 1"></div>
        <el-button @click="importVisible = true">批量导入</el-button>
        <el-button type="primary" @click="createVisible = true">新增词条</el-button>
      </div>

      <el-table v-loading="loading" :data="rows" empty-text="还没有自定义敏感词">
        <el-table-column prop="word" label="词条" min-width="180" />
        <el-table-column label="类别" width="120">
          <template #default="{ row }">{{ categories.find((c) => c.value === row.category)?.label || row.category }}</template>
        </el-table-column>
        <el-table-column label="动作" width="100">
          <template #default="{ row }">{{ actions.find((a) => a.value === row.action)?.label || row.action }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150">
          <template #default="{ row }">
            <el-button link @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-model:current-page="query.page"
        :page-size="query.size"
        :total="total"
        layout="total, prev, pager, next"
        style="margin-top: 16px; justify-content: flex-end"
        @current-change="load"
      />
    </el-card>

    <el-dialog v-model="createVisible" title="新增敏感词" width="420px">
      <el-form label-position="top">
        <el-form-item label="词条"><el-input v-model="createForm.word" maxlength="64" /></el-form-item>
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

    <el-dialog v-model="importVisible" title="批量导入" width="560px">
      <el-form label-position="top">
        <el-form-item label="内容（每行一词，或 word,category,action）">
          <el-input v-model="importForm.content" type="textarea" :rows="8" placeholder="示例：&#10;赌博,ILLEGAL,BLOCK&#10;最便宜,MASK" />
        </el-form-item>
      </el-form>
      <el-alert v-if="importResult" type="info" :closable="false" style="margin-bottom: 10px">
        解析 {{ importResult.parsed }} 条，导入 {{ importResult.imported }} 条，跳过 {{ importResult.skipped }} 条，错误
        {{ importResult.errors }} 条
      </el-alert>
      <template #footer>
        <el-button @click="runImport(true)">仅预览</el-button>
        <el-button type="primary" @click="runImport(false)">确认导入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
</style>
