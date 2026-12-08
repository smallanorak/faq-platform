<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>常用语</h2>
        <p>开场白、兜底、转人工、结束语四类话术。同一场景只能有一条启用记录，兜底话术会直接回复未命中用户。</p>
      </div>
      <div class="toolbar">
        <el-button @click="load">刷新</el-button>
        <el-button @click="openTemplates">套用通用模板</el-button>
        <el-button type="primary" @click="openEditor()">新建话术</el-button>
      </div>
    </div>

    <div class="card">
      <el-table v-loading="loading" :data="rows" stripe empty-text="还没有话术，点右上角新建">
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column label="场景" width="120">
          <template #default="{ row }">{{ sceneLabel(row.scene) }}</template>
        </el-table-column>
        <el-table-column prop="title" label="标题" width="170">
          <template #default="{ row }">{{ row.title || '—' }}</template>
        </el-table-column>
        <el-table-column label="内容" min-width="320">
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
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button link @click="openEditor(row)">编辑</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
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
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { Phrase, PhraseTemplate } from '@/api/types'
import { notifyError } from '@/api/http'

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

onMounted(load)
</script>
