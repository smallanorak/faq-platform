<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>未命中待办</h2>
        <p>先把未命中的问法并入已有 FAQ 的同义问法；确认没有相近条目再转草稿新建，避免重复 FAQ。</p>
      </div>
      <div class="toolbar">
        <el-select v-model="days" style="width: 120px" @change="load">
          <el-option label="近 7 天" :value="7" />
          <el-option label="近 30 天" :value="30" />
          <el-option label="近 90 天" :value="90" />
        </el-select>
        <el-button @click="load">刷新</el-button>
      </div>
    </div>

    <div v-loading="loading">
      <div class="card">
        <div class="section-title">
          未命中的问题（按次数排序）
          <span class="muted summary-text">
            近 {{ days }} 天共 {{ totalMiss }} 次，涉及 {{ report.missed.length }} 种问法
            <template v-if="report.negative.length">；另有 {{ report.negative.length }} 条负反馈</template>
          </span>
        </div>
        <el-table v-if="!isMobile" :data="report.missed" stripe empty-text="这段时间没有未命中的问题">
          <el-table-column label="问题" min-width="320">
            <template #default="{ row }">
              <div>{{ row.question }}</div>
              <div v-if="variantsOf(row).length" class="muted variant-line">
                同组另有 {{ variantsOf(row).length }} 种写法：{{ variantsOf(row).slice(0, 2).join(' / ') }}
                <span v-if="variantsOf(row).length > 2"> 等</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column prop="count" label="次数" width="88" />
          <el-table-column label="最近一次" width="180">
            <template #default="{ row }">{{ formatTime(row.lastAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="190" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button link type="primary" @click="openSimilar(row.question)">找相似</el-button>
                <el-button
                  link
                  type="success"
                  :disabled="drafted.has(row.question)"
                  @click="draft(row.question)"
                >
                  {{ drafted.has(row.question) ? '已转草稿' : '转草稿' }}
                </el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>

        <!-- 手机端：一张卡片就是一条待补的问题，动作紧跟在问法下面 -->
        <div v-else class="mobile-cards">
          <div v-if="!report.missed.length" class="empty">这段时间没有未命中的问题</div>
          <article v-for="row in report.missed" :key="row.question" class="mobile-card">
            <div class="mobile-card-top">
              <el-tag size="small" effect="light" type="warning">{{ row.count }} 次</el-tag>
              <span class="muted">{{ formatTime(row.lastAt) }}</span>
            </div>
            <div class="mobile-card-title">{{ row.question }}</div>
            <div v-if="variantsOf(row).length" class="mobile-card-meta muted">
              同组另有 {{ variantsOf(row).length }} 种写法：{{ variantsOf(row).slice(0, 2).join(' / ') }}
              <span v-if="variantsOf(row).length > 2"> 等</span>
            </div>
            <div class="row-actions mobile-card-actions">
              <el-button link type="primary" @click="openSimilar(row.question)">找相似</el-button>
              <el-button
                link
                type="success"
                :disabled="drafted.has(row.question)"
                @click="draft(row.question)"
              >
                {{ drafted.has(row.question) ? '已转草稿' : '转草稿' }}
              </el-button>
            </div>
          </article>
        </div>
      </div>

      <div class="card">
        <div class="section-title">负反馈明细（用户点了「没用」）</div>
        <el-table v-if="!isMobile" :data="report.negative" stripe empty-text="这段时间没有负反馈">
          <el-table-column label="问题" min-width="300">
            <template #default="{ row }">{{ row.question || '（问题已缺失）' }}</template>
          </el-table-column>
          <el-table-column label="备注" min-width="200">
            <template #default="{ row }">{{ row.remark || '—' }}</template>
          </el-table-column>
          <el-table-column label="FAQ" width="100">
            <template #default="{ row }">
              {{ !row.faqId || row.faqId <= 0 ? '—' : `#${row.faqId}` }}
            </template>
          </el-table-column>
          <el-table-column label="时间" width="180">
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
        </el-table>

        <!-- 手机端：负反馈四项字段在 390 宽会被横向截断，同样改卡片 -->
        <div v-else class="mobile-cards">
          <div v-if="!report.negative.length" class="empty">这段时间没有负反馈</div>
          <article v-for="(row, i) in report.negative" :key="`${row.createdAt}-${i}`" class="mobile-card">
            <div class="mobile-card-top">
              <el-tag size="small" effect="light" type="danger">没用</el-tag>
              <span class="muted">{{ formatTime(row.createdAt) }}</span>
              <span v-if="row.faqId && row.faqId > 0" class="muted mono">FAQ #{{ row.faqId }}</span>
            </div>
            <div class="mobile-card-title">{{ row.question || '（问题已缺失）' }}</div>
            <div v-if="row.remark" class="mobile-card-meta muted">备注：{{ row.remark }}</div>
          </article>
        </div>
      </div>
    </div>

    <el-dialog v-model="similarVisible" title="相似的 FAQ" width="860px">
      <p class="muted similar-tip">
        待办问题：{{ similarQuestion }}。分数只是召回排序依据，不构成「可直接回答」的证明。
      </p>
      <el-empty v-if="!similarLoading && !hits.length" description="没有相近的 FAQ，转草稿新建一条更合适" />
      <el-table v-loading="similarLoading" :data="hits" empty-text="同租户已发布 FAQ 中没有相近条目">
        <el-table-column label="问题" min-width="260">
          <template #default="{ row }">#{{ row.faqId }} {{ row.question }}</template>
        </el-table-column>
        <el-table-column label="相似度" width="110">
          <template #default="{ row }">
            <span :class="scoreClass(row.score)">{{ scoreText(row.score) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="answerPreview" label="答案预览" min-width="240" show-overflow-tooltip />
        <el-table-column label="操作" width="150">
          <template #default="{ row }">
            <el-button size="small" :loading="addingId === row.faqId" @click="addSynonym(row)">并入同义问法</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="similarVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { MissedItem, SimilarHit, TodoReport } from '@/api/types'
import { notifyError } from '@/api/http'
import { useMediaQuery } from '@/composables/useMediaQuery'

const isMobile = useMediaQuery('(max-width: 768px)')

const days = ref(7)
const loading = ref(false)
const report = ref<TodoReport>({ missed: [], negative: [] })
const drafted = ref(new Set<string>())

const similarVisible = ref(false)
const similarLoading = ref(false)
const similarQuestion = ref('')
const hits = ref<SimilarHit[]>([])
const addingId = ref<number | null>(null)

const totalMiss = computed(() => report.value.missed.reduce((sum, item) => sum + (item.count || 0), 0))

function variantsOf(row: MissedItem) {
  return (row.variants || []).filter((variant) => variant !== row.question)
}

function formatTime(value?: string) {
  if (!value) return '—'
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function scoreText(score: number) {
  if (score >= 0.995) return '几乎一致'
  return score.toFixed(3)
}

function scoreClass(score: number) {
  if (score >= 0.6) return 'score-good'
  if (score >= 0.3) return ''
  return 'score-low'
}

async function load() {
  loading.value = true
  try {
    report.value = (await tenantApi.todo(days.value, 50)) || { missed: [], negative: [] }
  } catch (error) {
    notifyError(error, '加载待办失败：')
  } finally {
    loading.value = false
  }
}

async function draft(question: string) {
  try {
    const id = await tenantApi.draftFromMissed(question)
    drafted.value.add(question)
    ElMessage.success(`已生成草稿 #${id}，去「FAQ 管理」补充答案`)
  } catch (error) {
    notifyError(error)
  }
}

async function openSimilar(question: string) {
  similarQuestion.value = question
  similarVisible.value = true
  similarLoading.value = true
  hits.value = []
  try {
    hits.value = (await tenantApi.similar(question, 5)) || []
  } catch (error) {
    notifyError(error, '查找失败：')
  } finally {
    similarLoading.value = false
  }
}

async function addSynonym(hit: SimilarHit) {
  addingId.value = hit.faqId
  try {
    const result = await tenantApi.addSynonyms(hit.faqId, [similarQuestion.value])
    if (result.added === 0) {
      ElMessage.info('该问法已在这条 FAQ 的同义里')
    } else {
      ElMessage.success(`已加入 #${hit.faqId}，当前共 ${result.total} 条同义问法`)
      similarVisible.value = false
      await load()
    }
  } catch (error) {
    notifyError(error, '并入失败：')
  } finally {
    addingId.value = null
  }
}

onMounted(load)
</script>

<style scoped>
.summary-text {
  margin-left: 8px;
  font-weight: 400;
  font-size: var(--faq-font-xs);
}

.variant-line {
  margin-top: 3px;
  font-size: var(--faq-font-xs);
}

.similar-tip {
  margin: 0 0 12px;
  font-size: var(--faq-font-xs);
  line-height: 1.7;
}

.score-good {
  color: var(--faq-success);
  font-weight: 600;
}

.score-low {
  color: var(--faq-danger);
}
</style>
