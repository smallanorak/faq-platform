<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { request } from '@/utils/request'
import { useMediaQuery } from '@/composables/useMediaQuery'

interface FaqItem {
  id: number
  question: string
  answer: string
  answerType: string
  categoryId?: number
  tags: string[]
  synonyms: string[]
  weight: number
  status: 'DRAFT' | 'PENDING' | 'PUBLISHED' | 'OFFLINE'
  effectiveFrom?: string
  effectiveTo?: string
}

interface PageResult {
  records: FaqItem[]
  total: number
  page: number
  size: number
}

const router = useRouter()
const isMobile = useMediaQuery('(max-width: 768px)')
const rows = ref<FaqItem[]>([])
const total = ref(0)
const loading = ref(false)
const query = reactive({ page: 1, size: 20, status: '', keyword: '' })

const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const form = reactive({
  question: '',
  answer: '',
  answerType: 'TEXT',
  tags: [] as string[],
  synonyms: [] as string[],
  weight: 0,
  publish: false
})

const statusLabel: Record<string, string> = {
  DRAFT: '草稿',
  PENDING: '待审核',
  PUBLISHED: '已发布',
  OFFLINE: '已下线'
}
const statusType: Record<string, 'info' | 'warning' | 'success' | 'danger'> = {
  DRAFT: 'info',
  PENDING: 'warning',
  PUBLISHED: 'success',
  OFFLINE: 'danger'
}

const rules: FormRules = {
  question: [
    { required: true, message: '请填写标准问题', trigger: 'blur' },
    { min: 2, message: '问题至少 2 个字', trigger: 'blur' }
  ],
  answer: [{ required: true, message: '请填写答案', trigger: 'blur' }]
}

async function load() {
  loading.value = true
  try {
    const data = await request<PageResult>({ url: '/faq', method: 'get', params: query })
    rows.value = data.records ?? []
    total.value = data.total
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  formRef.value?.clearValidate()
  Object.assign(form, {
    question: '',
    answer: '',
    answerType: 'TEXT',
    tags: [],
    synonyms: [],
    weight: 0,
    publish: false
  })
  dialogVisible.value = true
}

async function openEdit(row: FaqItem) {
  const detail = await request<{ item: FaqItem }>({ url: `/faq/${row.id}`, method: 'get' })
  const item = detail.item
  editingId.value = item.id
  formRef.value?.clearValidate()
  Object.assign(form, {
    question: item.question,
    answer: item.answer,
    answerType: item.answerType,
    tags: item.tags || [],
    synonyms: item.synonyms || [],
    weight: item.weight,
    publish: false
  })
  dialogVisible.value = true
}

async function save() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  const payload = { ...form }
  if (editingId.value) {
    await request({ url: `/faq/${editingId.value}`, method: 'put', data: payload })
    ElMessage.success('已保存')
  } else {
    await request({ url: '/faq', method: 'post', data: payload })
    ElMessage.success(payload.publish ? '已创建并发布' : '已保存草稿')
  }
  dialogVisible.value = false
  await load()
}

async function changeStatus(row: FaqItem, status: string) {
  await request({ url: `/faq/${row.id}/status`, method: 'post', data: { status } })
  ElMessage.success('状态已更新')
  await load()
}

async function remove(row: FaqItem) {
  await ElMessageBox.confirm('删除后不再参与召回，确认删除？', '删除 FAQ', { type: 'warning' })
  await request({ url: `/faq/${row.id}`, method: 'delete' })
  ElMessage.success('已删除')
  await load()
}

onMounted(load)
</script>

<template>
  <div>
    <h2 class="page-title">FAQ 管理</h2>
    <p class="page-sub">门户与后台共用同一套状态机：草稿 → 待审核 → 已发布。</p>

    <el-card>
      <div class="toolbar">
        <el-input v-model="query.keyword" placeholder="搜索问题或答案" clearable style="width: 240px" @keyup.enter="load" />
        <el-select v-model="query.status" placeholder="全部状态" clearable style="width: 130px" @change="load">
          <el-option v-for="(label, key) in statusLabel" :key="key" :label="label" :value="key" />
        </el-select>
        <el-button @click="load">查询</el-button>
        <div class="spacer"></div>
        <el-button @click="router.push('/faq/import')">从文档导入</el-button>
        <el-button type="primary" @click="openCreate">新增 FAQ</el-button>
      </div>

      <el-table v-if="!isMobile" v-loading="loading" :data="rows" empty-text="还没有 FAQ，先从文档导入或手动新增">
        <el-table-column prop="question" label="问题" min-width="260" />
        <el-table-column prop="answer" label="答案" min-width="320" show-overflow-tooltip />
        <el-table-column label="标签" min-width="130">
          <template #default="{ row }">
            <el-tag v-for="tag in row.tags" :key="tag" size="small" style="margin-right: 4px">{{ tag }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="statusType[row.status]" size="small">{{ statusLabel[row.status] }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="row.status === 'DRAFT'" link @click="changeStatus(row, 'PENDING')">提交审核</el-button>
            <el-button v-if="row.status === 'PENDING' || row.status === 'OFFLINE'" link type="success" @click="changeStatus(row, 'PUBLISHED')">
              发布
            </el-button>
            <el-button v-if="row.status === 'PUBLISHED'" link @click="changeStatus(row, 'OFFLINE')">下线</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="isMobile" v-loading="loading" class="mobile-cards">
        <div v-for="row in rows" :key="row.id" class="mobile-card">
          <div class="mobile-card-top">
            <el-tag :type="statusType[row.status]" size="small">{{ statusLabel[row.status] }}</el-tag>
            <span v-for="tag in row.tags" :key="tag" class="tag-plain">{{ tag }}</span>
          </div>
          <div class="mobile-card-title">{{ row.question }}</div>
          <div class="mobile-card-text">{{ row.answer }}</div>
          <div class="mobile-card-actions">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="row.status === 'DRAFT'" link @click="changeStatus(row, 'PENDING')">提交审核</el-button>
            <el-button
              v-if="row.status === 'PENDING' || row.status === 'OFFLINE'"
              link
              type="success"
              @click="changeStatus(row, 'PUBLISHED')"
            >
              发布
            </el-button>
            <el-button v-if="row.status === 'PUBLISHED'" link @click="changeStatus(row, 'OFFLINE')">下线</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </div>
        </div>
        <el-empty v-if="!loading && rows.length === 0" description="还没有 FAQ，先从文档导入或手动新增" :image-size="60" />
      </div>

      <el-pagination
        v-model:current-page="query.page"
        v-model:page-size="query.size"
        :total="total"
        layout="total, prev, pager, next"
        class="pager-row"
        @current-change="load"
      />
    </el-card>

    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑 FAQ' : '新增 FAQ'" width="680px">
      <el-form ref="formRef" :model="form" :rules="rules" label-position="top">
        <el-form-item label="标准问题" prop="question">
          <el-input v-model="form.question" maxlength="500" show-word-limit />
        </el-form-item>
        <el-form-item label="答案" prop="answer">
          <el-input v-model="form.answer" type="textarea" :rows="6" maxlength="20000" show-word-limit />
        </el-form-item>
        <el-row :gutter="12">
          <el-col :xs="24" :sm="12">
            <el-form-item label="标签（回车添加）">
              <el-select v-model="form.tags" multiple filterable allow-create default-first-option style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12">
            <el-form-item label="同义问法（回车添加）">
              <el-select v-model="form.synonyms" multiple filterable allow-create default-first-option style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item v-if="!editingId" label="创建后">
          <el-checkbox v-model="form.publish">直接发布（跳过审核）</el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
</style>



