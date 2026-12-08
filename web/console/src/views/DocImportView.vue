<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { UploadFile } from 'element-plus'
import { request } from '@/utils/request'
import { useRouter } from 'vue-router'

interface DraftItem {
  question: string
  answer: string
  source?: string
  checked?: boolean
}

interface Preview {
  total: number
  items: DraftItem[]
}

const router = useRouter()
const filename = ref('')
const content = ref('')
const strategy = ref('BY_BLANK')
const maxChars = ref(800)
const preview = ref<Preview | null>(null)
const loading = ref(false)

const selected = computed(() => (preview.value?.items || []).filter((item) => item.checked))

function onFile(file: File) {
  filename.value = file.name
  const reader = new FileReader()
  reader.onload = () => {
    content.value = String(reader.result || '')
    ElMessage.success(`已读取 ${file.name}，${content.value.length} 字`)
  }
  reader.readAsText(file, 'utf-8')
  return false
}

async function doPreview() {
  if (!content.value.trim()) {
    ElMessage.warning('请先选择文档或粘贴内容')
    return
  }
  loading.value = true
  try {
    const result = await request<Preview>({
      url: '/faq/doc/preview',
      method: 'post',
      data: { filename: filename.value, content: content.value, strategy: strategy.value, maxChars: maxChars.value }
    })
    result.items = result.items.map((item) => ({ ...item, checked: true }))
    preview.value = result
  } finally {
    loading.value = false
  }
}

async function commit() {
  if (!selected.value.length) {
    ElMessage.warning('至少勾选一条')
    return
  }
  loading.value = true
  try {
    const result = await request<{ created: number }>({
      url: '/faq/doc/commit',
      method: 'post',
      data: {
        items: selected.value.map((item) => ({ question: item.question, answer: item.answer, source: item.source }))
      }
    })
    ElMessage.success(`已入库 ${result.created} 条草稿`)
    router.push('/faq')
  } finally {
    loading.value = false
  }
}

async function removeItem(index: number) {
  preview.value?.items.splice(index, 1)
}
</script>

<template>
  <div>
    <h2 class="page-title">文档导入</h2>
    <p class="page-sub">上传或粘贴文档，选择切分策略；预览结果可编辑、可勾选，确认后全部落为待审核草稿。</p>

    <el-row :gutter="18">
      <el-col :span="9">
        <el-card>
          <template #header><b>1. 选择文档</b></template>
          <el-upload
            drag
            :auto-upload="false"
            :show-file-list="false"
            accept=".txt,.md,.markdown"
            :on-change="(f: UploadFile) => f.raw && onFile(f.raw)"
          >
            <div class="upload-text">拖入 txt / md 文件，或点击选择</div>
            <div class="upload-hint">最大 1MB；也可以直接粘贴到下方</div>
          </el-upload>
          <el-input
            v-model="content"
            type="textarea"
            :rows="8"
            placeholder="在此粘贴文档内容…"
            style="margin-top: 14px"
          />
          <el-divider />
          <el-form label-position="top">
            <el-form-item label="切分策略">
              <el-select v-model="strategy" style="width: 100%">
                <el-option label="按空行分段（最稳）" value="BY_BLANK" />
                <el-option label="按 Markdown 标题" value="BY_HEADING" />
                <el-option label="按字数切块" value="BY_LENGTH" />
                <el-option label="已是 Q/A 格式" value="QA_DIRECT" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="strategy === 'BY_LENGTH'" label="每块字数">
              <el-input-number v-model="maxChars" :min="200" :max="2000" :step="100" />
            </el-form-item>
          </el-form>
          <el-button type="primary" :loading="loading" style="width: 100%" @click="doPreview">开始拆解</el-button>
        </el-card>
      </el-col>

      <el-col :span="15">
        <el-card>
          <template #header>
            <div class="head">
              <b>2. 预览与确认</b>
              <span v-if="preview" class="sub">共解析 {{ preview.total }} 条，已勾选 {{ selected.length }} 条</span>
            </div>
          </template>
          <el-empty v-if="!preview" description="左侧选择文档后点击「开始拆解」" />
          <template v-else>
            <el-table :data="preview.items" max-height="520">
              <el-table-column width="46">
                <template #default="{ row }"><el-checkbox v-model="row.checked" /></template>
              </el-table-column>
              <el-table-column label="问题" min-width="180">
                <template #default="{ row }"><el-input v-model="row.question" size="small" /></template>
              </el-table-column>
              <el-table-column label="答案" min-width="260">
                <template #default="{ row }"><el-input v-model="row.answer" type="textarea" :rows="2" size="small" /></template>
              </el-table-column>
              <el-table-column width="60">
                <template #default="{ $index }"><el-button link type="danger" @click="removeItem($index)">移除</el-button></template>
              </el-table-column>
            </el-table>
            <div class="footer">
              <el-button :loading="loading" @click="doPreview">重新拆解</el-button>
              <el-button type="primary" :loading="loading" @click="commit">入库 {{ selected.length }} 条草稿</el-button>
            </div>
          </template>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.upload-text {
  font-size: 14px;
  color: #1f3a68;
}
.upload-hint {
  font-size: 12px;
  color: #9aa4b2;
  margin-top: 6px;
}
.head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.sub {
  color: #6b7280;
  font-size: 12px;
}
.footer {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 16px;
}
</style>
