<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>敏感词库</h2>
        <p>
          平台内置词库由迁移脚本维护，对所有租户生效且只读；本租户词条可在这里新增、修改与删除，动作选「白名单」可跳过平台内置词，避免误拦。
        </p>
      </div>
      <div class="toolbar">
        <el-button type="primary" @click="openCreate">新增词条</el-button>
        <el-button :loading="loading" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><div class="v">{{ summary.builtinTotal }}</div><div class="k">平台内置</div></div>
      <div class="kpi"><div class="v">{{ summary.mineTotal }}</div><div class="k">本租户自建</div></div>
      <div class="kpi"><div class="v">{{ summary.effectiveTotal }}</div><div class="k">当前生效</div></div>
      <div class="kpi"><div class="v">{{ activeVersionText }}</div><div class="k">词库版本</div></div>
    </div>

    <div class="card">
      <div class="toolbar">
        <el-radio-group v-model="scope" @change="reload">
          <el-radio-button value="builtin">平台内置</el-radio-button>
          <el-radio-button value="mine">本租户自建</el-radio-button>
        </el-radio-group>
        <el-select
          v-model="category"
          clearable
          placeholder="全部类别"
          style="width: 190px"
          @change="reload"
        >
          <el-option
            v-for="item in categories"
            :key="item.value"
            :label="`${item.label}（${summary.categoryCounts[item.value] ?? 0}）`"
            :value="item.value"
          />
        </el-select>
        <el-input
          v-model="keyword"
          placeholder="搜索词条"
          clearable
          style="width: 200px"
          @keyup.enter="reload"
          @clear="reload"
        />
        <el-button @click="reload">查询</el-button>
        <el-switch v-model="masked" active-text="脱敏显示" />
      </div>

      <el-table
        v-if="!isMobile"
        ref="tableRef"
        v-loading="loading"
        :data="rows"
        stripe

        :max-height="tableMax"
        empty-text="没有查到词条"
      >
        <el-table-column label="词条" min-width="260" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono">{{ masked ? mask(row.word) : row.word }}</span>
            <el-tag
              class="source-tag"
              size="small"
              :type="row.source === 'SYSTEM' ? 'info' : 'success'"
              effect="plain"
            >
              {{ row.source === 'SYSTEM' ? '平台内置' : row.source === 'IMPORT' ? '导入' : '手工' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="类别" width="120">
          <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column label="动作" width="96">
          <template #default="{ row }">
            <el-tag :type="actionTag(row.action)" effect="light">{{ actionLabel(row.action) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'" effect="light">
              {{ row.enabled ? '生效' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="scope === 'builtin'" text type="primary" @click="openWhitelist(row)">
                加白名单
              </el-button>
              <template v-else>
                <el-button text type="primary" @click="openEdit(row)">编辑</el-button>
                <el-button text type="danger" @click="removeWord(row)">删除</el-button>
              </template>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <!-- 手机端：5 列在 390 宽只看得见词条与类别，改逐条卡片 -->
      <div v-else v-loading="loading" class="mobile-cards">
        <div v-if="!rows.length" class="empty">没有查到词条</div>
        <article v-for="row in rows" :key="row.id" class="mobile-card">
          <div class="mobile-card-top">
            <el-tag :type="actionTag(row.action)" effect="light" size="small">{{ actionLabel(row.action) }}</el-tag>
            <el-tag :type="row.enabled ? 'success' : 'info'" effect="light" size="small">
              {{ row.enabled ? '生效' : '停用' }}
            </el-tag>
            <el-tag size="small" :type="row.source === 'SYSTEM' ? 'info' : 'success'" effect="plain">
              {{ row.source === 'SYSTEM' ? '平台内置' : row.source === 'IMPORT' ? '导入' : '手工' }}
            </el-tag>
          </div>
          <div class="mobile-card-title mono">{{ masked ? mask(row.word) : row.word }}</div>
          <div class="mobile-card-meta muted">
            {{ categoryLabel(row.category) }} · 更新 {{ formatTime(row.updatedAt) }}
          </div>
          <div class="row-actions mobile-card-actions">
            <template v-if="scope === 'builtin'">
              <el-button text type="primary" @click="openWhitelist(row)">加白名单</el-button>
            </template>
            <template v-else>
              <el-button text type="primary" @click="openEdit(row)">编辑</el-button>
              <el-button text type="danger" @click="removeWord(row)">删除</el-button>
            </template>
          </div>
        </article>
      </div>

      <div class="pager">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="total"
          :page-sizes="[20, 50, 100]"
          layout="total, sizes, prev, pager, next"
          background
          @current-change="loadWords"
          @size-change="reload"
        />
      </div>
    </div>

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="460px">
      <el-form label-width="76px">
        <el-form-item label="词条">
          <el-input
            v-model="form.word"
            :disabled="editing"
            maxlength="64"
            show-word-limit
            placeholder="例如：加微信"
          />
        </el-form-item>
        <el-form-item label="类别">
          <el-select v-model="form.category" style="width: 100%">
            <el-option v-for="item in categories" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="动作">
          <el-select v-model="form.action" style="width: 100%">
            <el-option label="拦截（直接拒答）" value="BLOCK" />
            <el-option label="打码（替换为 ***）" value="MASK" />
            <el-option label="告警（只记日志）" value="WARN" />
            <el-option label="白名单（豁免该词）" value="ALLOW" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="editing" label="启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <p class="dialog-hint">{{ dialogHint }}</p>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { SensitiveWord, SensitiveWordSummary } from '@/api/types'
import { notifyError } from '@/api/http'
import { useTableFill } from '@/composables/useTableFill'
import { useMediaQuery } from '@/composables/useMediaQuery'

const tableRef = ref()
const { tableMax } = useTableFill(() => tableRef.value)
const isMobile = useMediaQuery('(max-width: 768px)')

const categories = [
  { value: 'ILLEGAL', label: '违法违规' },
  { value: 'POLITICAL', label: '涉政敏感' },
  { value: 'PORN', label: '色情低俗' },
  { value: 'VIOLENCE', label: '暴力血腥' },
  { value: 'ABUSE', label: '威胁恐吓' },
  { value: 'INSULT', label: '辱骂侮辱' },
  { value: 'AD', label: '广告导流' },
  { value: 'PRIVACY', label: '隐私信息' }
]

const actionLabels: Record<string, string> = {
  BLOCK: '拦截',
  MASK: '打码',
  WARN: '告警',
  ALLOW: '白名单'
}

const scope = ref<'builtin' | 'mine'>('builtin')
const category = ref<string>('')
const keyword = ref('')
const masked = ref(false)
const loading = ref(false)
const saving = ref(false)
const rows = ref<SensitiveWord[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const summary = ref<SensitiveWordSummary>({
  builtinTotal: 0,
  categoryCounts: {},
  mineTotal: 0,
  effectiveTotal: 0,
  versions: []
})

const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const form = reactive({ word: '', category: 'AD', action: 'BLOCK', enabled: true })

const editing = computed(() => editingId.value !== null)
const dialogTitle = computed(() => (editing.value ? '编辑词条' : '新增词条'))
const dialogHint = computed(() =>
  form.action === 'ALLOW'
    ? '白名单词不会拦截、也不会打码；与平台内置词重叠时一并放行。'
    : '同租户重复词会被拒绝；「拦截」直接拒答，「打码」把命中词替换成 ***。'
)

const activeVersionText = computed(() => {
  const active = summary.value.versions.find((item) => item.status === 'ACTIVE')
  return active ? `${active.version} · ${active.wordCount} 条` : '—'
})

function categoryLabel(value: string) {
  return categories.find((item) => item.value === value)?.label || value
}

function actionLabel(value: string) {
  return actionLabels[value] || value
}

function actionTag(value: string) {
  if (value === 'BLOCK') return 'danger'
  if (value === 'MASK') return 'warning'
  if (value === 'ALLOW') return 'info'
  return 'success'
}

function mask(word: string) {
  if (!word) return ''
  return word.slice(0, 1) + '*'.repeat(Math.min(Math.max(word.length - 1, 1), 6))
}

function formatTime(value?: string) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

async function loadSummary() {
  try {
    summary.value = await tenantApi.sensitiveWordSummary()
  } catch (error) {
    notifyError(error, '加载词库概况失败：')
  }
}

async function loadWords() {
  loading.value = true
  try {
    const result = await tenantApi.sensitiveWords({
      scope: scope.value,
      category: category.value || undefined,
      keyword: keyword.value.trim() || undefined,
      page: page.value,
      size: size.value
    })
    rows.value = result.items || []
    total.value = result.total || 0
  } catch (error) {
    notifyError(error, '加载词条失败：')
  } finally {
    loading.value = false
  }
}

function reload() {
  page.value = 1
  loadWords()
}

async function loadAll() {
  await Promise.all([loadSummary(), loadWords()])
}

function openCreate() {
  editingId.value = null
  form.word = ''
  form.category = 'AD'
  form.action = 'BLOCK'
  form.enabled = true
  dialogVisible.value = true
}

function openEdit(row: SensitiveWord) {
  editingId.value = row.id
  form.word = row.word
  form.category = row.category
  form.action = row.action
  form.enabled = row.enabled
  dialogVisible.value = true
}

function openWhitelist(row: SensitiveWord) {
  editingId.value = null
  form.word = row.word
  form.category = row.category
  form.action = 'ALLOW'
  form.enabled = true
  dialogVisible.value = true
}

async function submit() {
  const word = form.word.trim()
  if (!word) {
    ElMessage.warning('词条不能为空')
    return
  }
  saving.value = true
  try {
    if (editingId.value === null) {
      await tenantApi.createSensitiveWord({ word, category: form.category, action: form.action })
      ElMessage.success('已新增')
      scope.value = 'mine'
    } else {
      await tenantApi.updateSensitiveWord(editingId.value, {
        category: form.category,
        action: form.action,
        enabled: form.enabled
      })
      ElMessage.success('已保存')
    }
    dialogVisible.value = false
    await loadAll()
  } catch (error) {
    notifyError(error, '保存失败：')
  } finally {
    saving.value = false
  }
}

async function removeWord(row: SensitiveWord) {
  try {
    await ElMessageBox.confirm(`删除后该词不再参与匹配，确认删除「${row.word}」？`, '删除词条', {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await tenantApi.deleteSensitiveWord(row.id)
    ElMessage.success('已删除')
    await loadAll()
  } catch (error) {
    notifyError(error, '删除失败：')
  }
}

onMounted(loadAll)
</script>

<style scoped>
.dialog-hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: var(--faq-font-xs);
  line-height: 1.6;
}

.source-tag {
  margin-left: var(--faq-space-2);
  vertical-align: middle;
}
</style>