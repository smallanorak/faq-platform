import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'

/** 表格下方留给分页条、卡片内边距和页面底距的空间（分页条量不到时的兜底值） */
const FALLBACK_BOTTOM_GAP = 112
/** 卡片内边距 + 页面底部留白 */
const TAIL_GAP = 60
/** 窗口极小时保底高度，避免表格被压成一条（约三行 + 表头） */
const MIN_HEIGHT = 220

type TableInstance = { $el?: HTMLElement } | null | undefined

/** 行高按实际渲染取，带副标题的行会更高，取前几行的最大值更稳 */
function measureRow(el: HTMLElement) {
  const rows = Array.from(el.querySelectorAll<HTMLElement>('.el-table__body tr')).slice(0, 6)
  if (!rows.length) return 0
  return Math.max(...rows.map((row) => row.getBoundingClientRect().height))
}

/** 分页条在窄屏会折成两行，直接量它的实际高度，别再用常数赌 */
function measureBottomGap(el: HTMLElement) {
  const pager = el.parentElement?.querySelector<HTMLElement>('.pager')
  if (!pager) return FALLBACK_BOTTOM_GAP
  return pager.offsetHeight + TAIL_GAP
}

/**
 * 按可视区剩余空间给表格算 max-height。
 * 之前每个页面写死 calc(100vh - 320px)，带 KPI 卡片或多一排操作条的页面
 * 会算多了把表格顶出视口，底部正好卡在半行上；这里改成量一次表格的
 * 实际位置再扣掉底部固定块，页面多一个统计条也不用改常数。
 */
export function useTableFill(getTable: () => TableInstance) {
  const tableMax = ref<number>(MIN_HEIGHT)

  function measure() {
    const el = getTable()?.$el
    if (!el) return
    const rect = el.getBoundingClientRect()
    if (!rect.height) return
    // 用文档偏移量，避免页面已滚动时把 top 算成负值
    const top = rect.top + window.scrollY
    const available = window.innerHeight - top - measureBottomGap(el)

    // 高度取整到整数行，避免表格底部卡在半行上露出半条数据
    const headHeight = el.querySelector<HTMLElement>('.el-table__header-wrapper')?.offsetHeight ?? 44
    const rowHeight = measureRow(el)
    const fit = rowHeight
      ? headHeight + Math.max(3, Math.floor((available - headHeight) / rowHeight)) * rowHeight
      : available

    const next = Math.max(MIN_HEIGHT, Math.round(fit))
    if (Math.abs(next - (tableMax.value as number)) >= 2) tableMax.value = next
  }

  const schedule = () => {
    nextTick(() => measure())
  }

  let observer: ResizeObserver | undefined

  onMounted(() => {
    schedule()
    window.addEventListener('resize', schedule)
    const card = getTable()?.$el?.parentElement
    if (card && typeof ResizeObserver !== 'undefined') {
      // 表格上方出现批量操作条、KPI 卡片换行时卡片会变高，需要重算；
      // 表格自身高度变化不影响它自己的 top，所以这里不会来回震荡
      observer = new ResizeObserver(() => measure())
      observer.observe(card)
    }
  })

  onBeforeUnmount(() => {
    window.removeEventListener('resize', schedule)
    observer?.disconnect()
  })

  return { tableMax, measure: schedule }
}