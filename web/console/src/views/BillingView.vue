<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request } from '@/utils/request'
import { billStatusLabel, billStatusType, billingModeLabel, ledgerTypeLabel } from '@/utils/labels'
import { useMediaQuery } from '@/composables/useMediaQuery'

interface Plan {
  code: string
  name: string
  billingMode: string
  priceCent: number
  period: string
  includedCalls: number
  includedTokens: number
  overageCallsCent: number
  overageTokensCent: number
  maxQps: number
  maxFaq: number
  allowCustomModel: boolean
  trialDays: number
  allowStableModel: boolean
  stableTokenMultiplier: number
}
interface Subscription {
  planCode: string
  status: string
  startAt: string
  endAt: string
  autoRenew: boolean
  cancelAtPeriodEnd: boolean
  canceledAt?: string
}
interface CycleUsage {
  plan: Plan
  usedCalls: number
  usedTokens: number
  platformTokens: number
  stableTokens: number
  customTokens: number
  modelTier: string
  startAt: string
  endAt: string
}
interface Overview {
  subscription?: Subscription
  usage?: CycleUsage
  balanceCent: number
  channels: string[]
  mockEnabled: boolean
  paymentEnv: string
}
interface Bill {
  id: number
  period: string
  billingMode: string
  calls: number
  tokens: number
  amountCent: number
  paidCent: number
  status: string
  issuedAt?: string
}
interface Ledger {
  id: number
  type: string
  amountCent: number
  balanceAfterCent: number
  refType?: string
  refId?: string
  remark?: string
  createdAt: string
}
interface Order {
  outTradeNo: string
  scene: string
  channel: string
  amountCent: number
  refundCent?: number
  refundedAt?: string
  status: string
  payUrl?: string
  expireAt: string
  subject: string
  manual?: Record<string, string> | null
}
interface Notice {
  id: number
  noticeType: string
  level: string
  title: string
  content: string
  status: string
  createdAt: string
}

const overview = ref<Overview | null>(null)
const isMobile = useMediaQuery('(max-width: 768px)')
const plans = ref<Plan[]>([])
const bills = ref<Bill[]>([])
const ledger = ref<Ledger[]>([])
const tab = ref('plans')

const rechargeVisible = ref(false)
const rechargeForm = reactive({ amountYuan: 100, channel: '' })
const subscribeVisible = ref(false)
const subscribeForm = reactive({ planCode: '', months: 1, channel: '' })
const billCheckoutVisible = ref(false)
const billCheckoutForm = reactive({ billId: 0, period: '', amountCent: 0, channel: '' })
const order = ref<Order | null>(null)
const orderVisible = ref(false)
const notices = ref<Notice[]>([])
const unreadCount = computed(() => notices.value.filter((item) => item.status === 'UNREAD').length)

const channelOptions = computed(() => overview.value?.channels ?? [])
const subscribePlan = computed(() => plans.value.find((item) => item.code === subscribeForm.planCode))
const subscribeAmount = computed(() => (subscribePlan.value?.priceCent ?? 0) * (subscribeForm.months || 1))
const channelLabel = (channel: string) => {
  if (channel === 'MOCK') return '沙箱支付（仅开发）'
  if (channel === 'MANUAL') return '人工转账（对公）'
  if (channel === 'WECHAT') return '微信支付'
  if (channel === 'ALIPAY') return '支付宝'
  return channel
}

const canAutoRenew = computed(() => {
  const subscription = overview.value?.subscription
  const plan = overview.value?.usage?.plan
  return !!subscription && subscription.status === 'ACTIVE' && plan?.billingMode === 'TIME' && plan.priceCent > 0
})

function yuan(cent: number) {
  return '¥' + (cent / 100).toFixed(2)
}

/** 超大额度按「万」展示，避免 500000 这种数字占满一行 */
function wan(tokens: number) {
  if (!tokens) return '0'
  return `${(tokens / 10000).toLocaleString('zh-CN', { maximumFractionDigits: 1 })} 万`
}

/** token 单价按「元 / 百万 token」展示：库里存的是分，乘 100 万后才好和售价对齐 */
function perMillion(cent: number) {
  return '¥' + (cent / 100).toFixed(2)
}

/** 调用次数单价按「元 / 千次」展示 */
function perThousand(cent: number) {
  return '¥' + (cent / 100).toFixed(2)
}

async function load() {
  const [o, p] = await Promise.all([
    request<Overview>({ url: '/billing/overview', method: 'get' }),
    request<Plan[]>({ url: '/billing/plans', method: 'get' })
  ])
  overview.value = o
  plans.value = p
  const channels = o.channels ?? []
  if (!channels.includes(rechargeForm.channel)) {
    rechargeForm.channel = channels[0] ?? ''
  }
  if (!channels.includes(subscribeForm.channel)) {
    subscribeForm.channel = channels[0] ?? ''
  }
}

async function loadBills() {
  const data = await request<{ items: Bill[] }>({ url: '/billing/bills', method: 'get' })
  bills.value = data.items
}

async function loadLedger() {
  const data = await request<{ items: Ledger[] }>({ url: '/billing/ledger', method: 'get' })
  ledger.value = data.items
}

async function loadNotices() {
  notices.value = await request<Notice[]>({ url: '/billing/notices', method: 'get' })
}

async function readNotice(row: Notice) {
  if (row.status === 'READ') return
  await request({ url: `/billing/notices/${row.id}/read`, method: 'post' })
  row.status = 'READ'
}

function download(url: string) {
  window.open(url, '_blank')
}

interface BillPaymentResult {
  billId: number
  amountCent: number
  paidCent: number
  balanceCent: number
  status: string
  paidNow: boolean
}

async function payBill(row: Bill) {
  const outstanding = Math.max(0, row.amountCent - (row.paidCent ?? 0))
  await ElMessageBox.confirm(
    `将从账户余额扣款 ${yuan(outstanding)}，确认支付账单 ${row.period}？`,
    '确认支付',
    { type: 'warning', confirmButtonText: '确认扣款', cancelButtonText: '取消' }
  )
  const result = await request<BillPaymentResult>({
    url: `/billing/bills/${row.id}/pay`,
    method: 'post'
  })
  if (result.paidNow) {
    ElMessage.success('账单已结清')
  } else {
    ElMessage.warning(`余额不足，已支付 ${yuan(result.paidCent)}，剩余 ${yuan(result.amountCent - result.paidCent)}`)
  }
  await Promise.all([load(), loadBills(), loadLedger()])
}

function openBillCheckout(row: Bill) {
  billCheckoutForm.billId = row.id
  billCheckoutForm.period = row.period
  billCheckoutForm.amountCent = Math.max(0, row.amountCent - (row.paidCent ?? 0))
  if (!channelOptions.value.includes(billCheckoutForm.channel)) {
    billCheckoutForm.channel = channelOptions.value[0] ?? ''
  }
  billCheckoutVisible.value = true
}

async function doBillCheckout() {
  if (!billCheckoutForm.channel) {
    ElMessage.warning('请选择支付通道')
    return
  }
  order.value = await request<Order>({
    url: `/billing/bills/${billCheckoutForm.billId}/checkout`,
    method: 'post',
    data: { channel: billCheckoutForm.channel }
  })
  billCheckoutVisible.value = false
  orderVisible.value = true
}

async function toggleAutoRenew(value: boolean | string | number) {
  const enabled = Boolean(value)
  await request({ url: '/billing/subscription/auto-renew', method: 'put', data: { enabled } })
  ElMessage.success(enabled ? '已开启自动续订' : '已关闭自动续订')
  await load()
}

async function toggleCancelAtPeriodEnd() {
  const cancel = !(overview.value?.subscription?.cancelAtPeriodEnd ?? false)
  if (cancel) {
    await ElMessageBox.confirm(
      '取消后当前周期仍可正常使用，到期不再续订并降为免费版。确认取消？',
      '到期取消订阅',
      { type: 'warning', confirmButtonText: '确认取消', cancelButtonText: '再想想' }
    )
  }
  await request({ url: '/billing/subscription/cancel', method: 'put', data: { cancel } })
  ElMessage.success(cancel ? '已设置到期取消' : '已恢复续订')
  await load()
}

async function doRecharge() {
  const cent = Math.round(Number(rechargeForm.amountYuan) * 100)
  if (cent < 100) {
    ElMessage.warning('最低充值 ¥1.00')
    return
  }
  if (!rechargeForm.channel) {
    ElMessage.warning('请选择支付通道')
    return
  }
  order.value = await request<Order>({
    url: '/billing/recharge',
    method: 'post',
    data: { amountCent: cent, channel: rechargeForm.channel }
  })
  rechargeVisible.value = false
  orderVisible.value = true
}

function openSubscribe(plan: Plan) {
  if (plan.billingMode === 'TRAFFIC') {
    ElMessage.info('按量付费按预存余额月结扣款，请先充值')
    rechargeVisible.value = true
    return
  }
  subscribeForm.planCode = plan.code
  subscribeVisible.value = true
}

async function doSubscribe() {
  if (!subscribeForm.channel) {
    ElMessage.warning('请选择支付通道')
    return
  }
  order.value = await request<Order>({
    url: '/billing/subscribe',
    method: 'post',
    data: { planCode: subscribeForm.planCode, months: subscribeForm.months, channel: subscribeForm.channel }
  })
  subscribeVisible.value = false
  orderVisible.value = true
}

async function simulatePay() {
  if (!order.value) return
  await request({ url: `/billing/orders/${order.value.outTradeNo}/mock-pay`, method: 'post' })
  ElMessage.success('沙箱支付成功')
  order.value = await request<Order>({ url: `/billing/orders/${order.value.outTradeNo}`, method: 'get' })
  await load()
}

async function syncOrder() {
  if (!order.value) return
  order.value = await request<Order>({
    url: `/billing/orders/${order.value.outTradeNo}/sync`,
    method: 'post'
  })
  await load()
}

onMounted(async () => {
  await Promise.all([load(), loadBills(), loadLedger(), loadNotices()])
})
</script>

<template>
  <div>
    <h2 class="page-title">计费与账单</h2>
    <p class="page-sub">订阅套餐按月预付，超出部分按量计费；余额可直接支付账单，不会自动清零。</p>

    <el-card v-if="notices.length" style="margin-bottom: 18px">
      <template #header>
        <div class="notice-head">
          <span>账单提醒<span v-if="unreadCount" class="notice-badge">{{ unreadCount }}</span></span>
          <span class="sub">到期、逾期与支付失败会在这里提示</span>
        </div>
      </template>
      <div v-for="item in notices" :key="item.id" class="notice-item" :class="{ unread: item.status === 'UNREAD' }">
        <div>
          <div class="notice-title">{{ item.title }}</div>
          <div class="sub">{{ item.content }} · {{ item.createdAt?.slice(0, 16).replace('T', ' ') }}</div>
        </div>
        <el-button v-if="item.status === 'UNREAD'" link type="primary" @click="readNotice(item)">标记已读</el-button>
        <span v-else class="sub">已读</span>
      </div>
    </el-card>

    <el-card style="margin-bottom: 18px">
      <div class="overview">
        <div>
          <div class="label">当前套餐</div>
          <div class="value">{{ overview?.usage?.plan?.name || '未开通' }}</div>
          <div v-if="overview?.subscription?.endAt" class="sub">到期 {{ overview.subscription.endAt.slice(0, 10) }}</div>
          <div v-else-if="overview?.usage?.plan?.code === 'FREE'" class="sub">免费档 · 额度按月重置，不可续订</div>
        </div>
        <div>
          <div class="label">本周期已用</div>
          <div class="value">{{ overview?.usage?.usedCalls ?? 0 }} 次</div>
          <div class="sub">{{ wan(overview?.usage?.usedTokens ?? 0) }} token（计费口径）</div>
        </div>
        <div>
          <div class="label">账户余额</div>
          <div class="value">{{ yuan(overview?.balanceCent ?? 0) }}</div>
          <div class="sub">可用于按量扣费与支付账单</div>
        </div>
        <div v-if="canAutoRenew">
          <div class="label">自动续订</div>
          <el-switch
            :model-value="overview?.subscription?.autoRenew ?? false"
            @change="toggleAutoRenew"
          />
          <div v-if="overview?.subscription?.cancelAtPeriodEnd" class="sub">
            已设置到期取消
            <el-link type="primary" :underline="false" @click="toggleCancelAtPeriodEnd">恢复</el-link>
          </div>
          <div v-else class="sub">到期前按余额扣月费</div>
          <el-link
            v-if="!overview?.subscription?.cancelAtPeriodEnd"
            type="danger"
            :underline="false"
            @click="toggleCancelAtPeriodEnd"
          >
            到期取消
          </el-link>
        </div>
        <el-button type="primary" @click="rechargeVisible = true">充值</el-button>
      </div>
    </el-card>

    <el-tabs v-model="tab">
      <el-tab-pane label="套餐" name="plans">
        <el-alert
          type="info"
          :closable="false"
          show-icon
          style="margin-bottom: 14px"
          title="模型通道三选一：平台保底（额度内不额外收费）/ 平台稳定（token 按 2 倍计入额度，稳定性优先）/ 自有模型（Key 自备，token 只统计不计费）。"
        />
        <div class="plan-grid">
          <el-card v-for="plan in plans" :key="plan.code" class="plan" :class="{ active: overview?.usage?.plan?.code === plan.code }">
            <div class="plan-name">{{ plan.name }}</div>
            <div class="plan-price">
              <template v-if="plan.billingMode === 'TRAFFIC'">按量计费</template>
              <template v-else>{{ yuan(plan.priceCent) }}<span class="unit">/{{ plan.period === 'YEAR' ? '年' : '月' }}</span></template>
            </div>
            <ul class="plan-list">
              <li v-if="plan.includedCalls">含 {{ plan.includedCalls.toLocaleString() }} 次请求</li>
              <li v-if="plan.includedTokens">含 {{ wan(plan.includedTokens) }} token</li>
              <li v-if="plan.overageCallsCent">
                {{ plan.billingMode === 'TRAFFIC' ? '单价' : '超出' }} {{ perThousand(plan.overageCallsCent) }}/千次
              </li>
              <li v-if="plan.overageTokensCent">
                {{ plan.billingMode === 'TRAFFIC' ? '单价' : '超出' }} {{ perMillion(plan.overageTokensCent) }}/百万 token
              </li>
              <li>QPS {{ plan.maxQps }} · FAQ 上限 {{ plan.maxFaq }}</li>
              <li>{{ plan.allowStableModel ? '平台稳定档可用（token ×2）' : '平台保底档' }}</li>
              <li>{{ plan.allowCustomModel ? '支持自有模型（token 不计费）' : '不支持自有模型' }}</li>
            </ul>
            <el-button v-if="plan.billingMode !== 'TRAFFIC' && plan.priceCent === 0" disabled style="width: 100%">
              免费档 · 注册即用，超额需升级
            </el-button>
            <el-button v-else :type="plan.billingMode === 'TRAFFIC' ? 'default' : 'primary'" style="width: 100%" @click="openSubscribe(plan)">
              {{ plan.billingMode === 'TRAFFIC' ? '按量使用' : '订阅' }}
            </el-button>
          </el-card>
        </div>
      </el-tab-pane>

      <el-tab-pane label="账单" name="bills">
        <div class="tab-actions">
          <el-button link type="primary" @click="download('/api/v1/console/billing/bills/export')">导出账单 CSV</el-button>
        </div>
        <el-table v-if="!isMobile" :data="bills" empty-text="还没有出账">
          <el-table-column prop="period" label="账期" width="120" />
          <el-table-column label="计费方式" width="120">
            <template #default="{ row }">{{ billingModeLabel(row.billingMode) }}</template>
          </el-table-column>
          <el-table-column prop="calls" label="调用次数" width="120" />
          <el-table-column label="token" width="120">
            <template #default="{ row }">{{ row.tokens.toLocaleString() }}</template>
          </el-table-column>
          <el-table-column label="金额" width="120">
            <template #default="{ row }">{{ yuan(row.amountCent) }}</template>
          </el-table-column>
          <el-table-column label="已付" width="120">
            <template #default="{ row }">{{ yuan(row.paidCent ?? 0) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="billStatusType(row.status)" size="small">{{ billStatusLabel(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="issuedAt" label="出账时间" min-width="170" />
          <el-table-column label="操作" width="200" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'ISSUED' || row.status === 'PARTIAL'"
                type="primary"
                link
                @click="payBill(row)"
              >
                余额支付
              </el-button>
              <el-button
                v-if="row.status === 'ISSUED' || row.status === 'PARTIAL'"
                type="primary"
                link
                @click="openBillCheckout(row)"
              >
                在线支付
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <div v-if="isMobile" class="mobile-cards">
          <div v-for="row in bills" :key="row.id" class="mobile-card">
            <div class="mobile-card-top">
              <span>{{ row.period }}</span>
              <el-tag :type="billStatusType(row.status)" size="small">{{ billStatusLabel(row.status) }}</el-tag>
            </div>
            <div class="mobile-card-title">{{ yuan(row.amountCent) }}</div>
            <div class="mobile-card-meta">
              已付 {{ yuan(row.paidCent ?? 0) }} · {{ billingModeLabel(row.billingMode) }}
            </div>
            <div class="mobile-card-meta">
              {{ row.calls.toLocaleString() }} 次 · {{ row.tokens.toLocaleString() }} token
            </div>
            <div class="mobile-card-actions">
              <el-button
                v-if="row.status === 'ISSUED' || row.status === 'PARTIAL'"
                type="primary"
                link
                @click="payBill(row)"
              >
                余额支付
              </el-button>
              <el-button
                v-if="row.status === 'ISSUED' || row.status === 'PARTIAL'"
                type="primary"
                link
                @click="openBillCheckout(row)"
              >
                在线支付
              </el-button>
            </div>
          </div>
          <el-empty v-if="!bills.length" description="还没有出账" :image-size="60" />
        </div>
      </el-tab-pane>

      <el-tab-pane label="流水" name="ledger">
        <div class="tab-actions">
          <el-button link type="primary" @click="download('/api/v1/console/billing/ledger/export')">导出流水 CSV</el-button>
        </div>
        <el-table v-if="!isMobile" :data="ledger" empty-text="还没有资金变动">
          <el-table-column prop="createdAt" label="时间" min-width="170" />
          <el-table-column label="类型" width="130">
            <template #default="{ row }">{{ ledgerTypeLabel(row.type) }}</template>
          </el-table-column>
          <el-table-column label="金额" width="120">
            <template #default="{ row }">{{ yuan(row.amountCent) }}</template>
          </el-table-column>
          <el-table-column label="余额" width="120">
            <template #default="{ row }">{{ yuan(row.balanceAfterCent) }}</template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" min-width="220" />
        </el-table>

        <div v-if="isMobile" class="mobile-cards">
          <div v-for="row in ledger" :key="row.id" class="mobile-card">
            <div class="mobile-card-top">
              <span>{{ ledgerTypeLabel(row.type) }}</span>
              <span>{{ row.createdAt }}</span>
            </div>
            <div class="mobile-card-title">{{ yuan(row.amountCent) }}</div>
            <div class="mobile-card-meta">余额 {{ yuan(row.balanceAfterCent) }}</div>
            <div v-if="row.remark" class="mobile-card-text">{{ row.remark }}</div>
          </div>
          <el-empty v-if="!ledger.length" description="还没有资金变动" :image-size="60" />
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="rechargeVisible" title="余额充值" width="420px">
      <el-form label-position="top">
        <el-form-item label="金额（元）">
          <el-input-number v-model="rechargeForm.amountYuan" :min="1" :max="1000000" :step="100" style="width: 100%" />
        </el-form-item>
        <el-form-item label="支付通道">
          <el-select v-model="rechargeForm.channel" style="width: 100%" placeholder="请选择支付通道">
            <el-option v-for="channel in channelOptions" :key="channel" :label="channelLabel(channel)" :value="channel" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rechargeVisible = false">取消</el-button>
        <el-button type="primary" @click="doRecharge">创建订单</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="billCheckoutVisible" title="在线支付账单" width="420px">
      <el-descriptions :column="1" border>
        <el-descriptions-item label="账期">{{ billCheckoutForm.period }}</el-descriptions-item>
        <el-descriptions-item label="待付金额">{{ yuan(billCheckoutForm.amountCent) }}</el-descriptions-item>
      </el-descriptions>
      <el-form label-position="top" style="margin-top: 12px">
        <el-form-item label="支付通道">
          <el-select v-model="billCheckoutForm.channel" style="width: 100%" placeholder="请选择支付通道">
            <el-option v-for="channel in channelOptions" :key="channel" :label="channelLabel(channel)" :value="channel" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="billCheckoutVisible = false">取消</el-button>
        <el-button type="primary" @click="doBillCheckout">创建支付订单</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="subscribeVisible" title="订阅套餐" width="420px">
      <el-form label-position="top">
        <el-form-item label="套餐"><el-input :model-value="subscribePlan?.name || subscribeForm.planCode" disabled /></el-form-item>
        <el-form-item label="时长（月）">
          <el-input-number v-model="subscribeForm.months" :min="1" :max="36" style="width: 100%" />
        </el-form-item>
        <el-form-item label="应付金额">
          <span class="amount">{{ yuan(subscribeAmount) }}</span>
          <span class="amount-hint">（{{ yuan(subscribePlan?.priceCent ?? 0) }}/月 × {{ subscribeForm.months }} 个月）</span>
        </el-form-item>
        <el-form-item label="支付通道">
          <el-select v-model="subscribeForm.channel" style="width: 100%" placeholder="请选择支付通道">
            <el-option v-for="channel in channelOptions" :key="channel" :label="channelLabel(channel)" :value="channel" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="subscribeVisible = false">取消</el-button>
        <el-button type="primary" @click="doSubscribe">创建订单</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="orderVisible" title="支付订单" width="480px">
      <el-descriptions v-if="order" :column="1" border>
        <el-descriptions-item label="订单号">{{ order.outTradeNo }}</el-descriptions-item>
        <el-descriptions-item label="商品">{{ order.subject }}</el-descriptions-item>
        <el-descriptions-item label="金额">{{ yuan(order.amountCent) }}</el-descriptions-item>
        <el-descriptions-item v-if="order.refundCent" label="已退款">{{ yuan(order.refundCent) }}</el-descriptions-item>
        <el-descriptions-item label="通道">{{ order.channel }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ order.status }}</el-descriptions-item>
        <el-descriptions-item label="失效时间">{{ order.expireAt }}</el-descriptions-item>
      </el-descriptions>
      <el-alert
        v-if="order?.manual"
        type="info"
        :closable="false"
        style="margin-top: 12px"
        title="人工转账：请按方案文档中的对公账户汇款，并在备注填写订单号；平台确认后自动入账。"
      />
      <template #footer>
        <el-button @click="orderVisible = false">关闭</el-button>
        <el-button
          v-if="order && order.status === 'PENDING' && order.channel === 'MOCK' && overview?.mockEnabled"
          type="success"
          @click="simulatePay"
        >
          模拟支付成功
        </el-button>
        <el-button @click="syncOrder">刷新状态</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 四块数据 + 充值按钮：自动折行，390 下按两列排，不再横向溢出 */
.overview {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--faq-space-4) var(--faq-space-6);
  align-items: start;
}
.overview > .el-button {
  justify-self: start;
  align-self: center;
}
@media (max-width: 560px) {
  .overview {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .overview > .el-button {
    grid-column: 1 / -1;
    width: 100%;
  }
}
.overview .label {
  color: var(--faq-text-tertiary);
  font-size: 12px;
}
.overview .value {
  font-size: 22px;
  font-weight: 600;
  color: var(--faq-text);
  margin-top: 6px;
}
.overview .sub {
  color: var(--faq-text-tertiary);
  font-size: 12px;
  margin-top: 4px;
}
.plan-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(210px, 1fr));
  gap: 16px;
}
.amount {
  font-size: 20px;
  font-weight: 700;
  color: var(--faq-primary);
}
.amount-hint {
  margin-left: 8px;
  color: var(--faq-text-tertiary);
  font-size: 12px;
}
.plan {
  border: 1px solid var(--faq-border);
  height: 100%;
}
.plan :deep(.el-card__body) {
  display: flex;
  flex-direction: column;
  height: 100%;
}
.plan :deep(.el-button) {
  margin-top: auto;
}
.plan.active {
  border-color: var(--faq-primary);
  box-shadow: 0 0 0 1px var(--faq-primary) inset;
}
.plan-name {
  font-size: 16px;
  font-weight: 600;
}
.plan-price {
  font-size: 24px;
  font-weight: 700;
  color: var(--faq-primary);
  margin: 10px 0;
}
.plan-price .unit {
  font-size: 12px;
  font-weight: 400;
  color: var(--faq-text-tertiary);
}
.plan-list {
  list-style: none;
  padding: 0;
  margin: 0 0 16px;
  color: var(--faq-text-secondary);
  font-size: 13px;
  line-height: 1.9;
  min-height: 120px;
}
.notice-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.notice-badge {
  display: inline-block;
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 8px;
  background: var(--faq-danger);
  color: var(--faq-bg-card);
  font-size: 11px;
  line-height: 16px;
}
.notice-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 0;
  border-bottom: 1px solid var(--faq-border-light);
  color: var(--faq-text-tertiary);
}
.notice-item:last-child {
  border-bottom: none;
}
.notice-item.unread .notice-title {
  color: var(--faq-text);
  font-weight: 600;
}
.notice-title {
  font-size: 14px;
}
.tab-actions {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 8px;
}
.notice-item .sub {
  font-size: 12px;
  color: var(--faq-text-tertiary);
  margin-top: 4px;
}
</style>

