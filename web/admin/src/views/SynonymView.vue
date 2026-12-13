<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2>同义问法补全</h2>
        <p>从「已发布但别名不足」的 FAQ 里找缺口，候选来自真实未命中问法。只决定用户这么说是不是在问同一条，不在这里写答案。</p>
      </div>
      <div class="toolbar">
        <el-select v-model="maxSynonyms" style="width: 150px" @change="load">
          <el-option label="别名少于 3 条" :value="3" />
          <el-option label="别名少于 5 条" :value="5" />
          <el-option label="别名少于 8 条" :value="8" />
        </el-select>
        <el-select v-model="days" style="width: 120px" @change="load">
          <el-option label="近 7 天" :value="7" />
          <el-option label="近 30 天" :value="30" />
          <el-option label="近 90 天" :value="90" />
        </el-select>
        <el-button @click="load">刷新</el-button>
      </div>
    </div>

    <div v-loading="loading" class="card">
      <div class="section-title">
        缺口清单
        <span class="muted summary-text">
          共 {{ gaps.length }} 条；{{ withSuggestions }} 条能从近 {{ days }} 天未命中里找到候选说法
        </span>
      </div>

      <el-empty v-if="!loading && !gaps.length" description="没有别名不足的已发布 FAQ，这一项已经补齐" />
      <div v-for="gap in gaps" :key="gap.faqId" class="gap-card">
        <div class="gap-head">
          <div>
            <span class="mono muted">#{{ gap.faqId }}</span>
            <strong class="gap-question">{{ gap.question }}</strong>
          </div>
          <div class="toolbar">
            <span class="muted">现有别名 {{ gap.synonymCount }} 条</span>
            <el-button size="small" @click="goEdit(gap.faqId)">去编辑</el-button>
            <el-button size="small" type="primary" :loading="adoptingId === gap.faqId" @click="adopt(gap)">采纳</el-button>
          </div>
        </div>

        <div v-if="gap.suggestions.length" class="suggestions">
          <el-checkbox-group v-model="picked[gap.faqId]">
            <el-checkbox v-for="suggestion in gap.suggestions" :key="suggestion.question" :value="suggestion.question">
              {{ suggestion.question }}
              <span class="muted score-meta">
                {{ Math.round(suggestion.score * 100) }}%<template v-if="suggestion.asks > 1"> · 问过 {{ suggestion.asks }} 次</template>
              </span>
            </el-checkbox>
          </el-checkbox-group>
        </div>
        <div v-else class="muted no-suggestion">近期没有相关问法</div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { tenantApi } from '@/api/tenant'
import type { SynonymGap } from '@/api/types'
import { notifyError } from '@/api/http'

const router = useRouter()
const maxSynonyms = ref(3)
const days = ref(30)
const loading = ref(false)
const gaps = ref<SynonymGap[]>([])
const picked = reactive<Record<number, string[]>>({})
const adoptingId = ref<number | null>(null)

const withSuggestions = computed(() => gaps.value.filter((gap) => gap.suggestions?.length).length)

async function load() {
  loading.value = true
  try {
    gaps.value = (await tenantApi.synonymGaps(maxSynonyms.value, days.value, 30)) || []
    for (const key of Object.keys(picked)) delete picked[Number(key)]
    for (const gap of gaps.value) picked[gap.faqId] = []
  } catch (error) {
    notifyError(error, '加载同义问法缺口失败：')
  } finally {
    loading.value = false
  }
}

function goEdit(faqId: number) {
  router.push({ path: '/faq', query: { edit: String(faqId) } })
}

async function adopt(gap: SynonymGap) {
  const synonyms = picked[gap.faqId] || []
  if (!synonyms.length) return ElMessage.warning('先勾选要采纳的说法')
  adoptingId.value = gap.faqId
  try {
    const result = await tenantApi.addSynonyms(gap.faqId, synonyms)
    ElMessage.success(
      result.added
        ? `已新增 ${result.added} 条，该 FAQ 现有 ${result.total} 条同义问法`
        : '这些说法本来就已存在'
    )
    await load()
  } catch (error) {
    notifyError(error, '采纳失败：')
  } finally {
    adoptingId.value = null
  }
}

onMounted(load)
</script>

<style scoped>
.summary-text {
  margin-left: 8px;
  font-size: var(--faq-font-xs);
  font-weight: 400;
}

.gap-card {
  border: 1px solid var(--line);
  border-radius: var(--faq-radius-lg);
  padding: 14px;
  margin-bottom: 12px;
  background: var(--faq-bg-card);
}

.gap-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
  flex-wrap: wrap;
}

.gap-question {
  margin-left: 8px;
  font-size: var(--faq-font-base);
}

.suggestions {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--line);
}

.suggestions :deep(.el-checkbox) {
  display: flex;
  margin-right: 0;
  height: auto;
  padding: 3px 0;
}

.score-meta {
  margin-left: 4px;
  font-size: var(--faq-font-xs);
}

.no-suggestion {
  margin-top: 10px;
  font-size: var(--faq-font-xs);
}
</style>
