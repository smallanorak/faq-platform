# Changelog

本文件记录所有值得用户注意的变更。格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，
版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [Unreleased]

### Added

- JaCoCo 0.8.12 接入构建：各模块出覆盖率报告，server 模块聚合出全仓真实口径（行 82.8% / 分支 67.3%），`verify` 阶段按行 55% / 分支 45% 设门禁，只拦回退。
- 三个「零测试」关键类补测：`TenantContextFilter`（7 例）、`JdbcTenantRegistry`（7 例）、`TenantAdminService`（8 例）。
- `MemorySearchPlugin` 补测 11 例，模块行覆盖 54.2% → 89.7%。
- SPI 默认行为与租户隔离策略的契约测试：`PluginContractDefaultsTest`（5 例）、`RowIsolationStrategyTest`（6 例），`core.spi` 与 `tenant.isolation` 均由 18% / 25% 补到 100% 行。
- `V12__call_log_fallback_index.sql`：`qa_call_log` 增加 `(tenant_id, source, created_at)` 复合索引，支撑反馈待办的未命中问题聚合。

### Fixed

- 反馈待办「未命中问题」聚合走全表扫描：`source = 'FALLBACK'` 只能靠回表判断，优化器放弃 `idx_tenant_time`。补索引后单次查询由 71.4ms 降到 8.3ms（20 万行、单租户 4 万行、2031 条 FALLBACK 的实测口径）。
- WebHook 队列水位每次 scrape 发两条 `COUNT(1)`：改为一次 `GROUP BY status` 同时取 PENDING / FAILED，加 5 秒短缓存，一次 scrape 只查一次库。
- `/demo.html` 未受 `faq.admin-ui.enabled` 控制：关掉管理台后它仍返回 200，且内置演示凭据可直接签名调接口。现在两者一起收口。
- `faq.openapi.default-qps` 写死为 20，只能改 jar 内配置。改为 `FAQ_OPENAPI_DEFAULT_QPS`，默认值不变。
- 内存幂等存储在超过 1 万条时整表清空，会连带丢弃进行中的锁，导致同键请求重复处理。改为按「已完成优先、最早过期优先」淘汰。
- 新增 `prod` profile 启动校验：命中仓库内置的默认令牌 / 默认密钥直接拒绝启动，日志列出具体配置键。
- WebHook 投递改为原子占用（`PENDING → SENDING`）：发送前条件更新抢占，只有拿到该行的实例发 HTTP。此前两个实例会同时扫到同一条 `PENDING` 并各发一次，接入方收到重复回调。
- `SENDING` 超过租约（`max(60s, 超时×3)`）视为持有者崩溃，由调度任务回收成 `PENDING`；回收不清零 `attempts`，避免反复崩溃导致无限重试。
- 手工重投拒绝 `SENDING` 状态的记录（`FAQ409S`），避免和正在投递的实例争抢同一条记录。

### Planned

- 检索插件层面接入 Elasticsearch / 向量库
- `admin` 模块覆盖率（60.8% 行，当前最低点）

## [0.1.0] - 2026-12-04

第一个可被外部采用的版本：能起、能问、能管、能看、能测。

### Added

**问答主链路**

- 开放接口 `POST /openapi/v1/qa/ask`：签名校验 → 限流 → 同义词归一 → 召回 → 组装答案，
  返回 `source`（`FAQ` / `GENERATED` / `FALLBACK` / `REJECTED`）、命中列表、`traceId` 与 `costMs`
- `POST /openapi/v1/qa/feedback`：有用/无用评价进入待优化闭环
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

[Unreleased]: https://github.com/smallanorak/faq-platform/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/smallanorak/faq-platform/releases/tag/v0.1.0
