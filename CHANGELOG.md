# Changelog

本文件记录所有值得用户注意的变更。格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，
版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [0.6.3] - 2026-12-26

### Added

- 租户来源标识（V48）：`tenant.source` 取 `SELF` 自助注册 / `INVITE` 邀请开通 / `PLATFORM` 平台开通 / `DEMO` 演示账套，建 `idx_tenant_source` 索引；存量按「演示账套 → `DEMO`、无归属账号 → `PLATFORM`、其余 → `SELF`」回填。
- 平台端租户列表支持 `?source=` 按来源筛选，开通接口支持 `source`（省略为 `PLATFORM`，`DEMO` 拒绝接口创建），管理台租户页新增来源列、来源筛选与自助注册计数，开通时可选平台开通或邀请开通。

### Changed

- 管理台「租户管理」副标题补来源口径说明：自助注册由门户短信验证码注册写入，演示账套只读，外部真实用户查 `source='SELF'` 即可。

## [0.6.2] - 2026-12-26

### Fixed

- 根路径跳转不再丢前缀：`/faq/` 的 `Location` 由绝对路径 `/demo.html` 改为相对 `demo.html`，nginx 子路径部署下不再 404。
- 演示账号 `/me` 恢复可用：`me()` 在按 `tenant.owner_user_id` 查不到时回退到自服务租户；迁移 V47 补齐演示账套的 owner_user_id。
- FAQ 答案富文本入库前清洗：新增 `HtmlSanitizer`，在 FAQ 创建/更新/导入三条写入路径统一清除 `script/iframe/style` 等标签与内容、`on*` 事件属性、`javascript:`/`data:text/html` 伪协议，堵住存储型 XSS。
- 订单人工核销改为幂等：运营重复点核销返回已支付订单，不再报「订单状态为 PAID，不能核销」，也不会二次入账。

### Added

- 租户调用日志分页接口 `GET /api/v1/tenant/call-log`（按来源与时间区间过滤），配套 V47 加 `tenant + created_at`、`tenant + source` 两个索引，解决日志只能按 traceId 单查的问题。
- 平台运营可直调租户套餐 `PUT /api/v1/platform/billing/tenants/{tenantId}/plan`：线下收款、赠送或降档时直接写订阅并对齐租户配额，`planCode=FREE` 即降档回免费，写平台审计。

## [0.6.1] - 2026-12-25

### Added

- 门户公开接口 `GET /api/v1/console/auth/client-ip`：接入方在自己的服务器上调用即可拿到平台看到的出口 IP 与建议 CIDR（IPv4 补 `/32`、IPv6 补 `/128`），用于申请凭据时填 IP 白名单，不再靠猜或临时放开策略。
- 接入指南补充「系统自动注册」路径：对端系统用手机号 + 短信验证码完成控制台注册/登录 → 调 `client-ip` → 申请凭据 → 落库并使用，LiteERP 系统设置页已按此实现。

## [0.6.0] - 2026-12-18

### Changed

- 套餐与准入重构（2026-12-17）：TRIAL 试用与 PAYG 按量付费下线，注册即开通 FREE，不再有试用期；免费额度为 1,000 次生成 / 50 万 token / 500 条 FAQ / 5 QPS。
- token 超量计价单位由「分 / 千 token」改为「分 / 百万 token」，默认 400 分/百万，账单金额与真实成本对齐。
- BYOK 全档开放（FREE 限 1 个 Key），用自有模型时 token 只统计不计费，账单只算调用与容量；用量页把自有与平台 token 分开展示。
- 平台模型分「保底」「稳定」两档，稳定档 2 倍单价，门户可切档。
- 注册必须短信验证码，同一 IP 每日 2 次；短信改多通道池，按 priority 故障切换，单通道连续失败 5 次熔断 5 分钟。
- 新增只读演示账套 `demo/Demo@2026`，任何写操作返回 40301；数据库迁移 V41–V46。

- 门户视觉对齐（阶段一二三）：新建 `web/console/src/composables/useMediaQuery.ts` 与 `utils/labels.ts`、`utils/chart.ts`，门户与管理台共用同一套断点判断与枚举中文名；12 处 `el-col` 全部补 `:xs="24"` 断点，计费概览改等宽网格（560 以下两列、充值按钮整行），KPI 改固定四列、手机两列；弹窗/抽屉补 `max-width`。
- 门户列表手机端卡片化：FAQ、接入凭据、账单、流水、敏感词、未命中 Top 10 在 768 以下切成 `.mobile-cards`，与操作同屏，桌面仍渲染表格，两套 DOM 互斥。
- 门户登录页改左右分栏：≥1024 左深色主视觉（网格底 + 三条能力点 + 底部开放接口/私有化/MIT），右侧白底 360px 表单；窄屏合成居中卡片，圆角统一 12px。侧栏导航按「开始 / 接入 / 知识 / 账户」四组收拢。
- 门户交互补齐：FAQ 新增/编辑、凭据申请、敏感词新增补 `:rules` 校验；概览与用量统计改 `Promise.allSettled` + 失败提示条 + 重试按钮，单个接口挂掉不再整页空白；`AccessView.copy()` 增加 `execCommand` 回退与失败提示。
- 门户图表与打包：echarts 改 `echarts/core` 按需引入，`vendor-echarts` 1.03MB → 482KB；图例移到卡片头部用 HTML 渲染；`vite.config.ts` 的 `manualChunks` 由对象改为函数形式，与产出的 `vendor-vue / vendor-element / vendor-echarts / vendor-utils` 对齐。
- 门户可访问性与样式收口：全局 `:focus-visible` 焦点环、`::selection`、`prefers-reduced-motion` 降动效；去掉 `.stat-card:hover` 的伪可点反馈；工具栏样式收进全局 `.toolbar`（手机端输入占满、按钮平分两列），`index.html` 补 `theme-color` 与 `description`。

- 品牌标识统一：管理台与自助门户共用同一份 `logo.svg`（64×64 圆角、`#2563eb → #1e3a8a` 渐变方块 + 白色字母 F），替换此前两端各写一套的内联 "F"/"FAQ" 方块；`index.html` 的 favicon 由 data-URI 改为引用该文件，登录页与布局头同一张图。
- 部署：nginx `/console/` 由 `alias /var/www/faq-console/` 改为 `proxy_pass http://127.0.0.1:8082/console/`。原配置指向 12-06 的一份静态副本，`build.sh` 从不更新它，导致门户改版后线上仍是旧包；改为反代后与 `/faq/` 同源同包，改完只需重新发布 jar。

- 管理台视觉统一：设计 token 收敛到 `web/admin/src/tokens.css`（字号 7 级、4 基数间距、4/8/12 圆角、3 级阴影、单主色四态、语义色三件套），登录页改为左右分栏，7 个页面批量去掉 hex 与小数 px；同时修掉原 `styles.css` 在非 scoped CSS 里写 `:deep()` 导致侧栏样式从未生效的问题。
- 管理台列表骨架：表格正文 14px、行高 45px，一屏可见行数提升约 50%；表头限高固定、分页条常驻；新增 `useTableFill` 按可视区实测高度并取整到整行，替换十个列表页写死的 `calc(100vh - 320px)`；统计页图表轴标签被裁与 2.5 类小数刻度修正。
- 管理台响应式：1280 以下侧栏自动收起为短标签导航（tooltip 给全名，手动收放不被自动逻辑覆盖），1100 以下 KPI 卡片转两列，768 以下侧栏改为抽屉、表格取消固定列改横向滚动、分页精简为总数 + 页码。
- 管理台窄屏收口：弹窗与抽屉的宽度来自组件 inline style，统一加 `max-width` 兜在视口内，768 以下弹窗贴顶、内容区自滚、页脚按钮留在屏内；卡片补 `min-width: 0`，修掉 390 宽下统计页被表格最小内容宽度撑出 28px、敏感词页分页撑出 5px 的问题；分页在窄屏把总数单独占一行。
- 管理台打包：统计页 echarts 改 `echarts/core` 按需引入（该路由 chunk 1041KB → 488KB），vue / element-plus / echarts 拆成独立 vendor chunk，echarts 仍随统计路由懒加载；改业务代码不再让浏览器重下依赖包。
- 管理台视觉精修：登录页左栏改深色主视觉（深蓝渐变 + 56px 网格 + 径向光，颜色走 `--faq-hero-*` token），右栏白底表单；控件统一 34px 高、6px 圆角（`--el-component-size` / `--el-border-radius-base`），卡片仍 12px；页面底改 `#f6f7f9`，卡片阴影收到 `0 1px 2px` 一档；表头降到 13px 并为卡片内筛选条补发丝线；KPI 改为标签在上、数字在下；顶栏角色标识由描边标签改为中性徽标；统计页图例移出画布，与卡片标题同基线；话术与审计表列宽收口，1440 / 1024 下不再出现半截「更新时间」。
- 前端守卫：新增 stylelint 配置（`.vue` 用 `postcss-html`、`**/*.css` 用 `postcss`），拦 `color-no-hex` 与小数 px，`npm run verify` 串联 typecheck / eslint / lint:css / build。
- 管理台手机端卡片：768 以下 FAQ、话术、未命中待办、负反馈、审计五类列表不再靠表格横向滚动——按 `useMediaQuery('(max-width: 768px)')` 切成卡片（`.mobile-cards / .mobile-card*` 通用类），一条记录一张卡，标签、正文摘要与操作同屏可见；审计把动作提到第一行（桌面表头第一列是时间，手机上动作和对象要横滑才看得到）；桌面仍用表格，两套 DOM 互斥渲染。
- 文档：README 增补「界面规范」一节并重拍四张管理台截图；`docs/管理台视觉调整方案-2026-12-13.md` 补落地记录与验收数据；`CONTRIBUTING.md` 的 CI 说明补上 stylelint，`docs/分支与发布流程.md` 补部署侧 Gitee 优先的拉取顺序。

### Added

- 门户概览环比：`TenantUsageQuery` 增加昨日基数（请求数、命中率、均耗时）与上月整月计费基数，概览四张卡各带一条「较昨日 / 较上月」副行；请求数与命中率升为好、耗时降为好，计费只给变化不给好坏。对比期为 0 时不编百分比，显示「对比期无数据」；差幅小于 0.1% 显示「与对比期持平」。
- 管理台账号密码登录：新增 `POST /api/v1/admin/auth/login|logout` 与 `GET /api/v1/admin/auth/me`，校验通过后签发一枚绑定租户的管理端令牌（`admin_token` 表，复用既有轮换、审计与多实例缓存失效机制），页面不再要求手填令牌；同一账号只保留一个会话，重新登录让旧会话失效。配置项 `faq.admin-login.*`（`FAQ_ADMIN_LOGIN_USERNAME/PASSWORD/TENANT_ID/ROLE/PLATFORM_TOKEN`），密码为空时入口自动关闭。可选 `PLATFORM_TOKEN` 用于一并下发平台治理令牌，登录后平台菜单也不用手填。
- 部署：nginx 旧入口 `/admin/` 改为 301 到 `/faq/admin/`。此前它反代后端并套 `expires 7d`，升级后浏览器还在用旧的 `index.html`，引用的资源已随构建改名而 404，表现为打开空白；`/faq/` 下补 `Cache-Control: no-cache`，HTML 每次回源验证。
- 门户登录注册：mock 短信通道（`faq.console.sms.mock-enabled=true`）下发码接口直接回显 `devCode` 并带 `mock=true`，前端以弹窗展示验证码，支持有效期倒计时、复制与一键填入表单；真实通道与生产 profile 不回显，避免把验证码暴露给调用方。
- 文档：README 新增「支持与交流」章节，写清 Star、Issue 该带什么信息（版本、`traceId`、复现步骤）、需求判定口径、定制范围、PR 门槛与商用许可；`CONTRIBUTING.md` 与 [`docs/分支与发布流程.md`](docs/分支与发布流程.md) 对齐单主干模型（`feat/* → main`，钩子改用 `core.hooksPath`），`.github/dependabot.yml` 目标分支由 `develop` 改为 `main`。
- 退款：平台侧 `POST /api/v1/platform/billing/orders/{outTradeNo}/refund` 与退款记录查询，支持充值退款回余额、账单退款回退已付；全额/部分退款，`payment_order.refund_cent` 与 `payment_refund` 留痕，订阅订单暂不支持自动退款。
- 渠道对账：`POST /api/v1/platform/billing/reconcile/channel`、差异列表与人工处理接口；逐笔查渠道，差异落 `payment_reconcile_diff`，不自动补账。
- 催缴通知：`BillingDunningJob` 生成订阅到期、订阅逾期、账单逾期、支付失败四类站内通知；门户新增通知列表与已读接口，按租户按日去重。
- 账单与余额流水 CSV 导出：`GET /api/v1/console/billing/bills/export`、`GET /api/v1/console/billing/ledger/export`，UTF-8 BOM。
- 产品定位文档：新增 [`docs/产品定位与业务形态.md`](docs/产品定位与业务形态.md)，说明从 FAQ 中台到面向全行业的 FAQ + 智能客服 AI 应用落地平台的演进、产品结构、三种落地方式、能力地图与优势边界；README 首屏与差异化表同步改写。
- 新增 [`docs/计费闭环-实现说明.md`](docs/计费闭环-实现说明.md)：记录日聚合补算、TIME/TRAFFIC 计费口径、账单状态机、余额扣款、宽限期、自动续订、套餐规则接口与上线检查；明确部分支付、自动续订余额不足仅告警、`billingMode` 可调整且已出账单不回溯重算等口径；README 与计费方案同步补充。

- 门户凭据自助：`GET/POST /api/v1/console/apps`、`POST /api/v1/console/apps/{appId}/rotate`、`PUT/DELETE /api/v1/console/apps/{appId}`。appId 与 secret 由服务端生成，明文只在申请/轮换的响应里出现一次；租户只来自会话，跨租户 appId 一律按不存在处理，默认每租户上限 3 个（`faq.console.max-apps-per-tenant`）。
- 开通引导：`GET /api/v1/console/onboarding` 回接入模式/套餐/试用到期/凭据数，`PUT /mode` 选模式，`PUT /complete` 标记完成（限租户 OWNER）。
- 核心 `GenerationGate` SPI：Pipeline 在生成前询问「该租户能否生成」，默认实现放行；`tenant` 模块提供 `TenantModeGate`，读 `tenant.mode`，带短 TTL 缓存，门户改模式时主动失效（`faq.tenant.mode-cache-ttl`）。
- 门户用量看板：`GET /api/v1/console/usage/overview|trend|top-missed`。今日指标走明细、本月计费口径走 `qa_stat_daily`，命中率与平均耗时剔除被拒绝请求；全部按会话租户取数。
- 新增 `faq-platform-billing` 模块（第 17 个 reactor 模块）：套餐、订阅、余额流水、账单与支付订单。核心新增 `PaymentGateway` SPI，内置 MANUAL（线下列转）与 MOCK（沙箱）两个实现。
- 门户计费接口：`GET /api/v1/console/billing/overview|plans|bills|bills/{id}|ledger|orders/{no}`、`POST /api/v1/console/billing/recharge|subscribe|orders/{no}/sync|orders/{no}/mock-pay`。金额一律用分，充值 1 元起，订阅仅 TIME 套餐、单次 1–36 个月。
- 支付回调与核销：`POST /api/v1/pay/notify/{channel}` 公开验签入口；`POST /api/v1/platform/billing/orders/{no}/confirm` 供运营核销线下转账。回调先记 `payment_notify_log`，再 CAS `PENDING→PAID`，只有 CAS 成功的那一次入账。
- 月结账单任务：每月 1 日 02:00 生成上月账单（`faq.billing.bill-job-enabled`），TRAFFIC 按千次/千 token 计费；TIME 月费已在订阅时预付，月结只对超出额度部分计费，金额为 0 不出账。重复执行不覆盖已有账单。
- 日聚合补齐计费字段：`QaStatAggregator` 从 `qa_call_log` 同步聚合 `billable_calls`（REJECTED 不计）、`prompt_tokens`、`completion_tokens`；新增 `POST /api/v1/platform/usage/rebuild?from=&to=` 按日期区间补算历史，单次最多 366 天。
- 余额消费闭环：`ledger_entry` 新增 `CONSUME` 扣费流水；账单支持余额支付与部分支付（`POST /api/v1/console/billing/bills/{id}/pay`，V27 新增 `bill.paid_cent`），余额不足转 `PARTIAL`，月结生成后自动尝试扣款，未结清账单会阻止新的生成。
- 平台套餐规则：`GET/POST /api/v1/platform/plan`、`PUT /api/v1/platform/plan/{code}`，运营可调整额度、单价、QPS/FAQ 上限、试用天数与启停；编码创建后不可改，更新后同步存量租户的 QPS/FAQ 上限。
- 到期宽限与自动续订：付费套餐到期后宽限 3 天（`faq.billing.grace-days`），超过后由每日任务降 FREE；开启 `auto_renew` 的订阅在到期前 3 天按余额自动扣月费并延长（`faq.billing.auto-renew-enabled|auto-renew-days|auto-renew-cron`），余额不足只告警。门户增加自动续订开关。
- 门户 FAQ 编辑：`GET/POST /api/v1/console/faq`、`GET/PUT/DELETE /api/v1/console/faq/{id}`、`POST /api/v1/console/faq/{id}/status`、`GET /api/v1/console/faq/categories`，复用租户 FAQ 状态机与分类树。
- 文档拆解入库：`POST /api/v1/console/faq/doc/preview|commit`，支持按空行/Markdown 标题/字数/Q&A 直读四种纯规则策略，预览可编辑，确认后统一落草稿并记 `FAQ_DOC_COMMIT` 审计。
- 自助门户前端（`web/console`，Vue3 + TS + Vite + Element Plus + Pinia + ECharts）：登录/注册、开通引导、概览、接入、FAQ、文档导入、模型、敏感词、用量、计费、设置共 11 个页面，hash 路由，产物直接落 `static/console/`。`GET /console` 302 到 `static/console/index.html`，与 `faq.console.enabled` 联动。
- 额度闸门：核心新增 `QuotaGate` SPI，`TenantModeGate` 在模式之外再问一次额度；billing 提供 `BillingQuotaGate`，TRAFFIC 余额为 0、TIME 超额且余额为 0 时拒绝生成，只降级生成、召回照常（`faq.billing.quota-gate-enabled`，默认开）。
- 支付补偿与对账：`PaymentMaintenanceJob` 每 2 分钟扫超过 5 分钟的 `PENDING` 单主动查单，顺带关闭已过期订单；每日 03:00 对账，统计充值缺流水、订阅缺流水、流水无已付订单、过期未关单四类差异并 WARN 输出（`faq.billing.payment-job-enabled`、`pending-sync-interval-ms`、`reconcile-cron`）。
- 微信/支付宝网关：`WeChatPaymentGateway`（APIv3 Native 下单/查单/回调验签+资源解密）与 `AlipayPaymentGateway`（电脑网站支付 RSA2 下单/查单/表单回调验签），配置全部读 `payment_channel_config`；未配置的通道不出现在 `channels()`，下单直接报「未配置或未启用」。
- 平台支付配置接口：`GET/PUT /api/v1/platform/payment-channel`、`DELETE /api/v1/platform/payment-channel/{id}`，apiKey 只写不读（列表回 `******`），留空表示沿用旧密文。
- 登录按 IP 限流：同一来源每分钟默认 10 次（`faq.console.login-per-ip-per-minute`），与账号级失败锁定叠加。
- 短信通道动态配置：`faq.console.sms.mock-enabled` 默认 true，只把场景/手机号/验证码打到日志；切 false 后走 `faq.console.sms.url` 的 JSON 网关（可配 Bearer token、签名、模板、超时）。投递失败会作废本次验证码，避免立即重发被冷却卡住。
- 试用到期降档：每天 01:30 把过期的 TRIAL 租户降到 FREE（`faq.billing.trial-expiry-enabled`、`trial-expiry-cron`），只改套餐/配额并清空到期时间，不删数据和余额。**该能力随 0.6.0 下线 TRIAL 一并停用，保留作历史记录。**
- 免费档额度改为调用与 token 双维度：V26 将 FREE 的 `included_tokens` 调整为 20 万（按约 2,000 token/次拟合 100 次），`BillingQuotaGate` 在任一额度触顶时拒绝生成。
- 试用到期提醒：`/api/v1/console/auth/me` 回 `trialEndsAt`，门户在到期前 7 天起展示剩余天数与升级入口。**该提示随 0.6.0 下线 TRIAL 一并移除。**
- `application-prod.yml`：生产 profile 默认关闭短信 mock、沙箱支付与 devCode 回显，并开启 Secure Cookie。

### Fixed

- 门户本地签发凭据失败：`OpenApiAutoConfiguration` 原先只读 `faq.openapi.secret-key`，绕过了核心模块「未配置时用 `~/.faq-platform/dev-secret.key`」的本地开发主密钥回落，导致本地不配环境变量时新建/轮换凭据直接 400；改为未显式配置时复用 `SecretCipher` Bean，显式配置仍优先。
- 门户未知路径回落：补 catch-all 重定向，拼错地址或旧链接改为跳「概览」，不再停在空白壳子上。
- 门户趋势图收口：坐标区改 `containLabel` 按轴标签宽度留白，并强制显示末位日期；窄屏下当天日期不再被切掉或隐藏。
- 账单与流水导出补公式注入防护：`ConsoleBillingController` 自带的 `csv()` 只做引号转义，而备注、关联单号由用户填写，导出成 CSV 被 Excel 打开会执行 `=HYPERLINK(...)` 这类内容；改为走 `Csv.guard()`，并补 `ledgerExportGuardsFormulaInjection` 单测。
- CI 三个 job 恢复全绿：格式化门禁（25 个文件缺尾行换行）、`static/console` 与 `static/admin` 提交的是 Windows 构建产物（与 Linux 构建哈希不同），以及租户表清单漏登记 `tenant_model_probe_log`（V39 新增表带 `tenant_id` 却未进 `REGISTERED_TENANT_TABLES`，集成测试拦下）。
- `.gitattributes` 补齐前端源码 `eol=lf`，并把构建产物目录标记为 `-text`：Windows 上 CRLF 检出让 vite 产物内容哈希与 CI 不一致，本地重建即出现「产物与仓库不符」的假告警。修复后在 Windows 与 Linux 重建 `web/console`、`web/admin`，产物哈希完全一致。
- 修复真实环境保存渠道密钥报「未配置主密钥」：计费装配不再等待并不存在的 `SecretCipher` Bean，改为按 `faq.openapi.secret-key` 直接构造，并支持 `secret-key-previous` 灰度解密。
- 渠道 `available()` 现在要求私钥与平台证书路径真实可读，避免配置了占位路径却出现在门户可选通道里。
- 新增门户租户隔离集成测试：真实注册两个租户，验证 FAQ 与订单跨租户访问一律 404。
- 修复降档后被过期订阅覆盖：`currentPlan` 只认 `TRIAL/ACTIVE` 订阅，已 `EXPIRED` 的旧订阅不再把 FREE 租户算回试用套餐。
- 短信投递失败改为标记 `used=2`，不再删除记录：用户可立即重试，同时 IP 频控仍按失败记录计数，网关故障时不会被绕过。
- mock 短信启动时打 WARN；真实模式只接受 http/https 绝对地址，避免配成相对路径后到发送时才失败。
- 短信日志隐私：mock 模式手机号掩码，验证码默认不落日志；只有显式设置 `faq.console.sms.log-code=true` 才输出验证码。
- 真实短信不再只看 HTTP 2xx：解析响应体 `code`（可配置字段与成功值）和 `success`，HTTP 200 + 业务错误码会按失败处理并作废本次验证码。
- 试用降档任务不再硬编码 `TRIAL`：读取 `faq.billing.trial-plan`，与注册开通使用同一变量，避免配置漂移后扫不到租户。**0.6.0 起 TRIAL 已下线，该任务不再有可处理租户。**

### Changed

- 项目对外定位调整为「面向全行业的 FAQ + 智能客服 AI 应用落地平台」：明确知识层、对话层、商业层共用一套租户体系，不再表述为给 ERP/OA/工单补 FAQ 接口；README、产品定位文档、OpenAPI 描述、演示页、构建描述与仓库元信息同步更新。
- V27 迁移给 `bill` 补 `paid_cent`：余额支付支持部分扣款，需要单独记录已付金额。
- TIME 月结不再重复计 `SUBSCRIPTION` 月费：月费在订阅支付时已收，月结只结算超额。
- V23 迁移给 `payment_order` 补 `plan_code` / `period_months`：订阅单必须记住套餐与月数，回调重放才能激活正确订阅。
- V24 迁移给 `payment_channel_config` 补 `gateway_url` / `serial_no` / `private_key_path` / `platform_cert_path`：网关地址与证书只存路径，密钥仍只存 AES-GCM 密文。
- V25 迁移新增 `FREE` 免费套餐（每月 100 次生成、1 万 token、3 QPS、200 条 FAQ）；额度闸门对 FREE 用完即拒绝，即使账上还有余额也不放行，升级付费套餐后恢复。
- 订阅支付不加余额，直接激活订阅并对齐 `tenant.plan_code/max_qps/max_faq/expire_at`；否则 TIME 套餐会同时拥一笔可提现余额。
- 计费与支付配置新增 `faq.billing.*`（总开关、订单有效期、沙箱开关与收银台前缀、线下对公信息）；生产必须关闭 `mock-enabled`。商户号/密钥/证书仍只从 `payment_channel_config` 读取。

- 接入模式真正生效：`mode=FAQ` 时只走召回与兜底，不再调用生成；`BOT`/`BOTH` 才允许生成与闲聊。闸门读库异常一律放行，避免把问答打成大面积兜底。
- appId 校验放宽为小写字母/数字/下划线/中划线，门户签发的 `faq_` 前缀凭据可直接用于轮换、启停与删除。
- 门户轮换密钥后旧密钥立即失效；方案中的 24h 双活窗口需新增列，留待后续批次。

## [0.5.0] - 2026-12-06

### Added

- FAQ 条目有效期：`faq_item` 接通 `effective_from` / `effective_to`，未生效或已失效的已发布条目不进入召回索引，管理端创建/更新接口透传两字段。
- 重排插件 `faq-platform-rerank-openai`：OpenAI 兼容 `/embeddings` 计算余弦相似度重排，可选装配、默认关闭；开启需同时设 `faq.plugin.rerank.openai.enabled=true` 与 `faq.pipeline.steps.rerank=true`。
- 闲聊库：`faq_chitchat` 表与 `ChitchatPlugin` SPI，内置 JDBC 实现与管理接口，召回未命中时在兜底前尝试匹配，`AnswerResult.Source=CHITCHAT`。
- 关联问题推荐：`faq_related` 表与 `GET/PUT /api/v1/tenant/faq/{id}/related`，整体替换并校验同租户存在。
- 多轮问题改写：`QueryRewritePlugin` SPI 与 `llm-openai` 的 `OpenAiQueryRewritePlugin`，含历史的问题在生成前改写一次，失败沿用原问题。
- 文档导入：`POST /api/v1/tenant/faq/import-document`（multipart，txt/md），按空行分段；装配 LLM 时提炼 `Q:/A:` 问答对，无 LLM 退化为「首行作问题、整段作答案」，生成 DRAFT 草稿走既有审核发布。
- 审计动作补充：闲聊增删改、关联问题更新、文档导入。

### Changed

- 版本号 `0.4.0` → `0.5.0`。
- 能力矩阵补充 chitchat / related / document import / query rewrite / effective window 与 rerank-openai 的真实状态。

## [0.4.0] - 2026-12-05

### Added

- 每租户每日 token 配额：`tenant.daily_token_limit`（0 表示不限），生成前按当日已用 token 校验，额度用完走兜底并在答案末尾标注「今日生成额度已用完」，不返回错误码。平台端「租户管理」支持设置额度，管理台「生成设置」页展示当日用量与余量（`GET /api/v1/tenant/llm-usage`）。
- 终端挂件 `faq-widget.js`：10KB 内零依赖悬浮球，SSE 流式输出；支持同源代理（生产推荐，密钥不落前端）与直连签名（内网/演示）两种接入，`/widget-demo.html` 为同源演示页，`examples/widget-proxy/proxy.js` 为零依赖签名代理示例。
- 开放接口 CORS 白名单：`faq.openapi.cors-allowed-origins`（默认空 = 不开启），用于浏览器端挂件直连，预检请求在签名过滤器前短路放行。
- 语义召回插件 `faq-platform-vector-search`：OpenAI 兼容 `/embeddings` + 每租户内存向量索引，`order=1` 优先于 ES(5) 与内存(10)；embedding 服务不可用时自动回落到下一个召回插件。默认关闭，`FAQ_VECTOR_ENABLED=true` 并配 `base-url/api-key/model` 后生效。

### Changed

- `FaqService` 拆分：只读查询（分页、标签云、状态留痕、同义问法批量读取、导入查重）下沉到新的 `FaqQueryService`，写路径与状态流转留在 `FaqService`；对外方法签名与返回类型保持不变，调用方零改动。

## [0.3.0] - 2026-12-05

### Added

- 生成计量：`LlmPlugin.complete` 返回文本与 `LlmUsage`，`llm-openai` 解析流末尾的 `usage`（请求带 `stream_options.include_usage`，可用 `FAQ_LLM_REPORT_USAGE=false` 关闭）；`qa_call_log` 新增 `prompt_tokens` / `completion_tokens`（迁移 V17），非生成请求两列为 NULL，调用明细接口一并返回。
- 租户级系统提示词：`tenant.llm_system_prompt`（迁移 V17）与 `GET/PUT /api/v1/tenant/llm-settings`，管线每次生成前取一次，取值失败回落插件默认值；保存后本机立即生效，多实例最迟一个缓存周期。
- 生成插件 `faq-platform-llm-openai`：OpenAI 兼容协议（`POST {base-url}/chat/completions`），JDK HttpClient 实现，不引厂商 SDK；支持 SSE 增量输出，超时、失败、空结果统一降级为兜底答案。默认关闭，配置 `FAQ_LLM_ENABLED=true` 与 `--faq.pipeline.steps.generate=true` 后生效。
- 回答策略 `faq.pipeline.answer-strategy`：`faq-first`（默认，高分直出、有候选才生成）、`hybrid`（零候选也生成）、`llm-first`（一律生成，FAQ 仅作参考）。
- 多轮问答：新增 `SessionTurnStore` SPI 与 JDBC 实现（`qa_session_turn`，迁移 V16），按 `sessionId` 注入最近 N 轮历史，默认 3 轮；历史读写失败自动退化为单轮。
- 流式问答：`POST /openapi/v1/qa/ask/stream`（SSE，`start` / `delta` / `done` / `error` 四类事件），签名规则与 `/qa/ask` 一致，响应不签名。
- 兜底建议：`AnswerResult` 新增 `suggestion` 字段，兜底时带召回最高分那条标准问题原文，供前端渲染「你是不是想问…」。
- 能力矩阵新增 `streaming`，与 `generate` 一起反映当前实例真实可用的能力。
- 同义问法补全：`GET /api/v1/tenant/faq/synonym-gaps` 列出已发布但别名偏少的 FAQ，并用真实未命中问句生成候选（按相似度排序、带出现次数）；`POST /api/v1/tenant/faq/{id}/synonyms` 只追加不覆盖，单条上限 20 条。管理台新增第 11 个页签「同义问法」，勾选后批量采纳。
- 静态演示页（GitHub Pages）：用 500 条演示 FAQ 在浏览器内回放召回与阈值裁决，算法与 `memory-search` 插件一致，无需部署即可查看命中效果。
- Release 附件：`faq-platform-quickstart-0.3.0.zip`（服务端 jar、启动脚本、导入脚本与 500 条演示数据）与 `docker-compose-ghcr.yml`，由 `release.yml` 在打 tag 后自动构建并发布。
- 平台端用量视图补充生成口径：`GET /api/v1/platform/usage` 的租户行新增 `generated`、`promptTokens`、`completionTokens`，管理台「租户用量」增加生成次数与两列 token，便于按租户核对模型消耗。
- 管理台新增「生成设置」页签，直接读写当前租户的系统提示词，`available=false` 的部署只读并提示原因。

### Fixed

- 流式问答线程池改为有界队列（`faq.openapi.stream-threads` 默认 4，`faq.openapi.stream-queue` 默认 64）：队列满时立即回 `error` 事件说明排队已满，避免请求排到 60s 超时后拿到空响应。
- 流式问答处理异常时记录租户、traceId 与堆栈，之前只回通用错误文案，排障时无日志可查。

### Changed

- 版本号 `0.2.1` → `0.3.0`：生成、多轮、流式属于功能变更，按语义化版本升 minor。
- 全局系统提示词留空时回落插件内置默认值：yml 用环境变量占位后，空串不再把提示词整体覆盖掉。
- 召回打分重写：字符二元组 Jaccard → 「单字 IDF 加权余弦（0.55）+ 字符二元组 Dice（0.45）」，比较前统一做全角转半角、去标点空白、剔除「怎么办 / 如何 / 什么 / 可以 / 吗」等问句骨架词；归一化后完全相同的问句直接判为命中（标准问题 1.0、同义问法 0.98）。
- 默认阈值 `0.55` → `0.35`（`FAQ_PIPELINE_THRESHOLD`）。依据是跨类目负样本校准：0.35 时同主题改写召回 58.1%、跨主题误命中 0.3%，而 0.55 时召回仅 24.7%。
- 未命中问题的候选采集改按「最近被问」排序，只被问过一次的新说法不再被高频老问题挤出扫描窗口；同一问法的多次调用按归一化文本去重，只保留最高分，已经能答上的说法不再进入候选。
- 管理台「同义问法」页签默认展示别名少于 5 条的条目（接口默认仍为 3），缺口按候选数优先排序后再截断。
- 管理台补充 1024 / 768 断点：窄屏下页签单行横向滚动、表格横向滚动、弹窗与表单改为单列。
- 源码注释与 `sdk/faq-client/pom.xml` 改为陈述式，去掉版本对比与自评表述。
- 依赖补丁升级：Testcontainers `1.20.4` → `1.21.4`、JaCoCo `0.8.12` → `0.8.16`、ArchUnit `1.3.0` → `1.5.1`、Spotless `2.43.0` → `2.46.1`。
- Dependabot 规则收敛：Maven、GitHub Actions、Docker 三个生态统一排除主版本升级，跨大版本变更转为 issue 跟踪。

### Docs

- README 新增「生成、多轮与流式」章节，说明策略取舍、`sessionId` 语义与 SSE 事件格式；能力矩阵补充 `generate` / `streaming` 行的真实状态。
- README「测试与质量」按当前构建校准（433 例，行 80.4% / 分支 64.8%），新增 `llm-openai` 模块覆盖率。
- 接入指南补充流式问答与多轮 `sessionId` 语义，`GENERATED` 的展示建议改为「标注 AI 生成并保留来源」。
- README 新增「适合谁」与「三种角色的第一小时」，补充在线演示入口与快速启动包下载链接。
- README 新增「测试与质量」章节，用例数与覆盖率按当前构建校准；「已知限制」与「Roadmap」改为陈述式表述。
- 分支与发布流程、接入指南、benchmark、前端方案、演示部署与部署总览同步修订。
- 修正差异化表中「模型按租户装配」的表述：插件是实例级装配，租户级可覆盖的是系统提示词。
- 新增 `release.yml` 发布自动化：打 tag 后构建 jar、组装 quickstart 包并附 CHANGELOG 对应段落作为发布说明。

## [0.2.1] - 2026-12-05

### Added

- 未命中待办新增「找相似」：`GET /api/v1/tenant/faq/similar?question=&limit=`，将同一租户已发布的 FAQ 按相似度排序返回候选，包含分数、命中方式与答案摘要，便于在新建条目之前先判断能否合并到已有 FAQ 的同义问法。复用现有字符二元组召回，阈值置 0 后二次检索，不引入模型，也不新增依赖。
- 候选支持「并入同义问法」：读取详情、追加同义问法、整体更新，复用现有编辑接口。避免同一问题被反复建成多条重复 FAQ。
- 同一 FAQ 的标准问题与同义问法同时命中时按 `faqId` 去重，只保留最高分一条。

### Changed

- 未命中待办的引导文案调整为「先找相似，确认没有再转草稿」，与按钮顺序一致。
- 版本号 `0.2.0` → `0.2.1`，K8s 清单、SDK 示例与容量规划文档中的版本标注同步。

### Notes

- 相似度表示排序依据，不代表候选可以直接用于回答。低于 0.3 的候选在管理台标红，需人工判断。
- 召回插件单个失败不影响整体结果：按 order 继续尝试下一个，全部失败时返回空列表而非 500。

## [0.2.0] - 2026-12-04

第一个「可被外部安全试用」的版本：镜像可直接拉、根路径不再 404、能力矩阵与实现对齐，
并补上了一个真正可插拔的第二召回实现。

### 破坏性变更

- 管理端分页参数改为强校验：`page < 1`、`size < 1`、`size > 200` 返回 400。此前会静默返回空列表，调用方无法区分「没有数据」和「参数写错」。
- 开源协议由 Apache-2.0 改为 MIT（`LICENSE`、`NOTICE`、各 `pom.xml` 的 `licenses` 同步）。
- 项目版本号 `0.1.0-SNAPSHOT` → `0.2.0`。

### Added

**召回与插件**

- `faq-platform-plugin/es-search`：Elasticsearch 召回插件。REST 直连不引官方客户端，索引名 `前缀-t租户ID`，索引为空时首次查询自动全量导入，写操作事务提交后增量同步；ES 报错后进入 30 秒冷却期，`supports()` 返回 false，由 Pipeline 自动落到内存插件。
- 召回链路由「择一」改为「按 order 依次尝试」：前一个插件返回空或抛异常时尝试下一个（`PluginRegistry.searchCandidates`）。
- `docker/docker-compose-es.yml`：MySQL + ES + 应用的完整组合。

**架构与测试**

- ArchUnit 分层约束（`LayeringTest`）：`core` 不得依赖任何业务模块，`core.spi` 不得依赖 Web 容器与 JDBC 类型，违反即构建失败。
- `es-search` 8 个用例，用 JDK 自带 `HttpServer` 冒充 ES，不引入桩框架。
- 全仓 365 个用例（`core` 51、`tenant` 47、`faq` 43、`filter` 11、`memory-search` 17、`es-search` 8、`statistic` 51、`admin` 42、`openapi` 79、`server` 16）；其中 5 个 Testcontainers 集成用例在无 Docker 环境自动跳过。

**平台治理**

- traceId 反查调用明细：`GET /api/v1/tenant/call-log/{traceId}`、`GET /api/v1/platform/call-log/{traceId}`（后者跨租户，返回带 tenantId）。
- 平台端只读查看指定租户 FAQ：`GET /api/v1/platform/tenant/{tenantId}/faq[/{id}]`，每次查询写 `PLATFORM_VIEW_FAQ` 审计，不提供任何写操作。
- 审核流转留痕：`submitted_by/submitted_at`、`published_by/published_at`（`V15__faq_status_actors.sql`），详情接口返回提交人与发布人。
- 租户管理、未命中待办、管理令牌、租户用量四个页签；`AUDIT_ACTIONS` 补 `PLATFORM_VIEW_FAQ`。
- 租户级场景话术（开场白 / 兜底 / 转人工 / 结束语），兜底话术直接用于未命中回答。
- 平台端跨租户用量视图；管理令牌在线签发 / 轮换 / 停用。

**交付与运维**

- GHCR 镜像发布：`main` 每次合入推送 `ghcr.io/smallanorak/faq-platform:{latest,<sha>}`；新增 `docker/docker-compose-ghcr.yml`（不本地编译，40 秒起）。
- `scripts/demo-up.sh`：Linux/macOS 等价入口。
- `scripts/bench/Bench.java`：零依赖压测，复用 SDK 的签名实现；结果见 [docs/benchmark.md](docs/benchmark.md)。
- 管理台三张截图（FAQ 管理 / 未命中待办 / 租户管理）。
- MySQL 备份与两段式回滚脚本；Linux 裸机 systemd 部署物。
- `sdk/faq-client`：独立可复用的 Java 客户端工程（连接复用、退避重试、幂等键）。

### Changed

- `GET /` 返回 302 到 `/demo.html`，与 `faq.admin-ui.enabled` 联动（关闭时两者都 404）。
- `/api/v1/tenant/capabilities` 增加 `embedding` 字段；`buildVersion` 读取构建产物而非硬编码。
- 召回阈值 / topK / 超时 / 敏感词 / 时间戳容差全部外置为环境变量。
- README 的能力矩阵、用例数与覆盖率口径按实测校准。
- CI 覆盖 `develop` 分支；`main` 推送镜像，其它分支只做本地冒烟。

### Fixed

- `mvn verify` 卡死：`FaqPlatformApplicationTests` 起完整上下文后 WebHook 扫描与统计聚合常驻，测试上下文缓存不关闭导致 surefire fork 无法退出。关闭两个调度后 `verify` 从 20 分钟不返回变为 98 秒。
- `/demo.html` 未受 `faq.admin-ui.enabled` 控制，关掉管理台后仍可打开且内置演示凭据可签名调接口。
- 反馈待办「未命中问题」聚合全表扫描：补 `(tenant_id, source, created_at)` 索引后单次查询 71.4ms → 8.3ms（20 万行实测）。
- WebHook 队列水位每次 scrape 两条 `COUNT(1)`，改为一次 `GROUP BY` + 5 秒缓存。
- WebHook 投递改为原子占用（`PENDING → SENDING`），消除多副本重复回调；租约超时回收不清零 `attempts`。
- `SENDING` 状态拒绝手工重投（`FAQ409S`）。
- 内存幂等存储在超过 1 万条时整表清空，会丢弃进行中的锁；改为「已完成优先、最早过期优先」淘汰。
- `faq.openapi.default-qps` 写死 20，改为 `FAQ_OPENAPI_DEFAULT_QPS`。
- 新增 `prod` profile 启动校验：命中仓库内置默认令牌 / 默认密钥直接拒绝启动。
- nonce key 双重前缀；分页越界；审计动作下拉缺 `PLATFORM_VIEW_FAQ`。

### Planned

- `ollama` / `bge-embedding` / `rerank` 三个插件实现与对应的 compose
- `admin` 模块覆盖率（当前最低点）
- Vue3 管理后台（方案 C）与 Starter 嵌入模式

## [0.1.0] - 2026-12-04

第一个可被外部采用的版本：能起、能问、能管、能看、能测。

### Added

**问答主链路**

- 开放接口 `POST /openapi/v1/qa/ask`：签名校验 → 限流 → 同义词归一 → 召回 → 组装答案，
  返回 `source`（`FAQ` / `GENERATED` / `FALLBACK` / `REJECTED`）、命中列表、`traceId` 与 `costMs`
- `POST /openapi/v1/qa/feedback`：有用/无用评价进入待优化列表
- 支持 `Idempotency-Key`，键空间按 `appId:endpoint:key` 隔离，重复请求回放首次结果并带 `Idempotent-Replay` 响应头

**多租户与安全**

- 全链路租户隔离：管理端按 `X-Admin-Token` 绑定租户，开放接口按 `appId` 绑定租户，所有租户表查询强制带 `TENANT_ID`
- 开放接口 HMAC-SHA256 签名（`appId\nmethod\npath\ntimestamp\nnonce\nbody`），nonce 防重放
- 接入凭据 AES-GCM 落库，支持主密钥灰度轮换（新密钥写入、旧密钥仍可解密）
- 平台端与租户端 Token 分离，管理操作写审计

**FAQ 运营**

- 分类树、FAQ CRUD、批量审核、标签体系、同义词、版本快照与回滚
- 统计概览（调用量、命中率、未命中问题 Top N）、审计检索
- WebHook：事件订阅、HMAC 签名投递（`sha256(timestamp + "." + body)`）、失败重试、一键重投
- 内置管理台 `admin.html`（零外部 CDN 依赖）

**可观测性与部署**

- Micrometer + Prometheus：`faq_qa_requests_total`、`faq_qa_latency_seconds`、`faq_webhook_delivery`，
  另含 JVM / Hikari / Tomcat 默认指标；`/actuator/health/liveness|readiness` 供探针使用
- 容器非 root 运行（uid 10001）、`HEALTHCHECK`、`JAVA_OPTS` 可覆盖
- `deploy/k8s/`：单副本最小清单，含 `securityContext`、启动/就绪/存活探针、资源限额
- `docker/docker-compose-lite.yml` 一键起 MySQL + 应用

**测试**

- Testcontainers 集成测试（MySQL 容器；无 Docker 时可指定 `FAQ_IT_JDBC_URL` 连外部库，两者都没有则整类跳过）
- 租户隔离 SQL 契约测试：扫描真实下发的 SQL，凡读租户表必须出现 `TENANT_ID`，白名单不超过 5 条
- WebHook 投递与重投、幂等键三条主链路的端到端测试
- CI 内置 MySQL 8.0 service，`mvn test` 即可复现上述用例

### Known Issues

- WebHook 投递扫描没有原子占用，多副本部署可能重复投递，当前固定单副本
- 集群模式（Redis 共享 nonce / 限流 / 缓存）需要显式开启，Lite 模式下仅适用单实例

[Unreleased]: https://github.com/smallanorak/faq-platform/compare/v0.5.0...HEAD
[0.5.0]: https://github.com/smallanorak/faq-platform/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/smallanorak/faq-platform/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/smallanorak/faq-platform/compare/v0.2.1...v0.3.0
[0.2.1]: https://github.com/smallanorak/faq-platform/compare/v0.2.0...v0.2.1
[0.2.0]: https://github.com/smallanorak/faq-platform/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/smallanorak/faq-platform/releases/tag/v0.1.0
