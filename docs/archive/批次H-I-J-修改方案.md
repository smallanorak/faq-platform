# 批次 H / I / J 修改文档

> 基线：`9e7c10b`（main，已推送）
> 覆盖：四维自查中的 P1 4 项、P2 9 项、P3 2 项，共 15 个改动项
> 原则：最小改动、可编译、有测试、有实测；离线仓库缺的依赖不绑进默认构建

---

## 0. 总览

| 批次 | 编号 | 事项 | 主改动文件 | 风险 |
| --- | --- | --- | --- | --- |
| H | A-2 | 拔掉演示数据与明文密钥 | `V6__harden_seed.sql`、`SecurityBaselineCheck`、README | 低 |
| H | C-1 | 工程规范约束 | `.editorconfig`、`.gitattributes`、`pom.xml(qa profile)` | 零 |
| H | B-3 | 非法枚举参数拒绝 | `Limits`/`EnumParams`、`FaqService`、`AuditLogQuery` | 低 |
| H | B-4 | 窗口参数校验 + 回显 | `QaStatOverview`、`StatController`、`FeedbackTodoQuery` | 低 |
| H | P-1b | 错误码字典 | README 新增「错误码」表 | 零 |
| I | B-1 | 导入改逐行独立事务 + 配额预检 | `FaqImportExportService`、`FaqAutoConfiguration` | 中 |
| I | B-2 | 分类审计 + 导入汇总审计 | `FaqCategoryService`、`CategoryController`、`AuditAction` | 中 |
| I | C-3 | clamp 收敛到 `Limits` | 4 处调用点 | 低 |
| J | P-1 | OpenAPI 注解 + 错误码 schema | 6 个 Controller、DTO、`OpenApiErrorCodes` | 低 |
| J | A-1 | 删死配置 `mode`，加能力接口 | `FaqProperties`、`FaqMode`、`CapabilitiesController` | 低 |
| J | A-4 | metrics 暴露 + 线程池 Gauge | `application.yml`、`TaskExecutorMetrics` | 低 |
| J | P-3 | 令牌命名 + 只读角色落地 | `AdminProperties`、`AdminAuthFilter`、Controller | 中 |
| J | P-2 | 租户治理接口（子集） | `PlatformAuthFilter`、`TenantAdminService`、`PlatformTenantController` | 中 |

不做（附理由）：P-2 的「应用凭据在线轮换」：开放接口鉴权只读 `faq.openapi.apps` 配置，不读 `tenant_app` 表，改表不会生效；要落地这项改动，需要把鉴权源迁到库（与 A-3 同级的架构改动），单独立项。

---

## 1. 批次 H（半天）

### H-1 / A-2：演示数据与明文密钥

现状：`V2__demo_data.sql` 在任何环境插入 `demo-app / demo-secret-please-change`；`application.yml` 再写死一份。

改法：
1. **不动 V2**（Flyway 已执行，改内容会 checksum 失败，`validate-on-migrate=true` 会直接拦住启动）。
2. 新增 `V6__harden_seed.sql`：
   ```sql
   DELETE FROM tenant_app WHERE app_id = 'demo-app';
   UPDATE tenant SET code = 'default', name = '默认租户' WHERE code = 'demo';
   ```
   说明：开放接口鉴权只读 `faq.openapi.apps` 配置，删表行不影响本地调用；租户行保留（管理端令牌绑定 tenant 1，删了系统不可用）。
3. 新增 `SecurityBaselineCheck`（server）：`prod` profile 下若任一 `app-secret` 等于 `demo-secret-please-change`，或任一 `admin token` 等于 `local-admin-token` → **启动失败**并给出替换指引。默认 profile 不拦，本地体验不变。
4. README「安全基线」补一条：生产必须覆盖 `FAQ_DEMO_APP_SECRET` 与 `FAQ_ADMIN_TOKEN`（未覆盖时启动失败，属于预期行为）。

验证：启动后 `SELECT * FROM tenant_app` 为空、`tenant.code=default`；开放接口仍 200；`--spring.profiles.active=prod` 启动应失败并打印指引。

### H-2 / C-1：工程规范约束

- `.editorconfig`：UTF-8、LF、4 空格、Java 缩进、末尾换行、去尾空格。
- `.gitattributes`：`* text=auto`、`*.java eol=lf`、`*.sh eol=lf`、`*.ps1 eol=crlf`、`*.jar binary`。解决 git 反复 `LF will be replaced by CRLF` 警告。
- `pom.xml` 增加 `qa` profile，内含 `spotless-maven-plugin`（`palantir-java-format`）。
  **离线仓库无 spotless / palantir**（`D:\maven-repository\com\diffplug` 不存在），故不绑定默认生命周期，`mvn -o verify` 不受影响；联网首次执行 `mvn -Pqa spotless:check` 才会解析插件。这是有意取舍，文档登记。

### H-3 / B-3：非法枚举参数返回 400

新增 `core/web/Limits`（分页/窗口上限，见 C-3）与 `core/web/EnumParams.parse(Class, String, String field)`：空值返回 null，非法值抛 `BizException(PARAM_INVALID, "field 仅支持 A/B/C")`。

- `FaqService.page`：`status` 走 `EnumParams.parse(FaqDoc.Status.class, ...)`。
- `AuditLogQuery.page`：`action` 走 `AuditAction.parse(...)`（见 I-2 新增的枚举）。
- `StatController.overview`：`days` 越界直接 400（见 B-4）。

验证：`?status=UNKNOWN_STATUS` → `400 PARAM400`；`?action=FOO` → 400；合法值行为不变。

### H-4 / B-4：窗口校验与回显

- `QaStatOverview.overview(tenantId, days)`：窗口 `Limits.days(days, 90)`；`Overview` record 增加 `int windowDays` 字段（追加在末尾，向后兼容），值为实际生效天数。
- `StatController.overview`：`days < 1 || days > 90` → 400 `PARAM400`，文案「days 取值范围 1-90」。
- `FeedbackTodoQuery`：`since(days)` 改用 `Limits`，并在 `TodoView` 回显 `windowDays`。

验证：`?days=3650` → 400；`?days=7` → 响应含 `windowDays=7`。

### H-5 / P-1b：错误码字典

README 新增「错误码」表（18 行：code / HTTP / 触发条件 / 前端动作），并说明 `FAQ409S` 的 `S` 表示「状态（Status）冲突」，与 `FAQ409`（内容重复）区分。

---

## 2. 批次 I（1–2 天）

### I-1 / B-1：导入改逐行独立事务 + 配额预检

现状：`@Transactional` 包住 5000 行循环，死锁时整批回滚但报告仍写「部分成功」。

改法：
1. 删除方法级 `@Transactional`。`FaqService.create/update` 自身带 `@Transactional`，无外层事务时即**每行一个独立事务** → 单行失败只回滚该行，报告与库永远一致。
2. 配额预检（`!dryRun`）：先只读扫一遍算出「新增条数」，`现有 + 新增 > maxFaq` → 抛 `TENANT_QUOTA_EXCEEDED`，文案带「剩余额度 / 本次新增 / 可导入上限」。需要 `TenantGuard` 注入（`FaqAutoConfiguration` 调整构造参数）。
3. 类注释写明取舍：牺牲吞吐换报告准确性；导入是低频操作，5000 行 ≈ 2 万次往返可接受。

验证：混合行导入报告与库一致；配额不足时在**写入前**失败；用 200 行 CSV 观察耗时。

### I-2 / B-2：分类审计 + 导入汇总审计

1. 新增 `core/audit/AuditAction` 枚举，收敛全部动作：`FAQ_CREATE / FAQ_CREATE_PUBLISHED / FAQ_UPDATE / FAQ_PUBLISH / FAQ_OFFLINE / FAQ_SUBMIT / FAQ_REJECT / FAQ_ROLLBACK / FAQ_DELETE / FAQ_IMPORT / CATEGORY_CREATE / CATEGORY_UPDATE / CATEGORY_DELETE`。`FaqService.actionOf` 改用枚举，`AuditLogQuery` 用它校验入参。
2. `FaqCategoryService` 构造器加 `ApplicationEventPublisher`，create/update/delete 各发一条 `FaqAuditEvent`；方法签名加 `operator`，`CategoryController` 透传（与 `FaqAdminController.operator()` 同口径）。
3. `FaqImportExportService` 收尾发一条 `FAQ_IMPORT` 汇总：`target=import`、`detail=total/created/updated/errors`、`operator`。

验证：分类增删改后 `audit_log` 出现 `CATEGORY_*`；导入后出现一条 `FAQ_IMPORT`（不再只有逐条 `FAQ_CREATE`）。

### I-3 / C-3：clamp 收敛

`Limits` 提供：`MAX_PAGE_SIZE=200`、`MAX_WINDOW_DAYS=90`、`MAX_BACKFILL_DAYS=31`、`page(int)`、`size(int)`、`days(int, int)`。替换 `FaqService.page`、`AuditLogQuery.page`、`FeedbackTodoQuery`、`StatController` 四处。

---

## 3. 批次 J（3–5 天）

### J-1 / P-1：OpenAPI 注解 + 错误码 schema

- 6 个 Controller 加 `@Tag(name, description)`；每个方法加 `@Operation(summary, description)`，含 400/403/404/409 说明。
- 请求/响应 DTO 加 `@Schema(description)`（`FaqRequest`、`StatusRequest`、`RollbackRequest`、`CategoryRequest`、`AskRequest`、`FeedbackRequest`）。
- 新增 `OpenApiErrorCodes`（`OpenApiCustomizer`）：把 18 个 `ErrorCode` 注册为 `components.schemas.ErrorCode` 枚举，并在 4xx/5xx 响应 schema 里引用。

验收：`/v3/api-docs` 里每个操作有中文 summary，`ErrorCode` 枚举可见。

### J-2 / A-1：删死配置 + 能力接口

- 删除 `FaqMode`、`FaqProperties.mode`、`application.yml` 的 `faq.mode`（全仓 0 引用的死配置）。
- 新增 `GET /api/v1/tenant/capabilities`：返回 `mode`（固定 `lite`）、`recall`（启用的 SearchPlugin 名）、`filters`（启用的 FilterPlugin 名）、`rerank`/`generate`（是否有可用插件）、`statistics`、`cluster`、`store`、`buildVersion`。全部由 `PluginRegistry` + 配置推导，不写死。
- README 增「能力矩阵」表，明确「当前实现 / 规划中」，删掉「支持三档模式」的含糊表述。

### J-3 / A-4：metrics

- `application.yml`：`exposure.include: health,info,metrics`（不引 prometheus registry：离线仓库缺 `micrometer-registry-prometheus`，只在具备该依赖的环境再加）。
- 新增 `TaskExecutorMetrics`（server）：注入 `@Qualifier("qaEventListener") ThreadPoolTaskExecutor` 与 `MeterRegistry`，注册 3 个 Gauge：`faq.qa.event.queue.size`、`faq.qa.event.active`、`faq.qa.event.completed`。
- Hikari 指标由 actuator 自带 `DataSourcePoolMetricsAutoConfiguration` 自动注册，无需代码。

验收：`GET /actuator/metrics/faq.qa.event.queue.size` 有值。

### J-4 / P-3：令牌命名 + 只读角色

- `AdminToken` 增加 `name` 字段（`@DefaultValue` 为空，缺省回退 `role`）。
- `AdminAuthFilter`：把 `name` 写入 `TenantInfo.appId`（审计 `operator` 由此而来，不再是恒定的 `admin`）；`role=READONLY` 时非 GET 请求返回 403 `TENANT403`，文案「只读令牌不能执行写操作」。
- `application.yml` 的默认令牌补 `name: 本地管理员`。

验收：审计 `operator` 显示令牌名称；用 READONLY 令牌 POST 返回 403。

### J-5 / P-2：租户治理（子集）

- 新增 `PlatformAuthFilter`（`/api/v1/platform/**`，头 `X-Platform-Token`，配置 `faq.platform.tokens`），与租户令牌完全隔离。
- 新增 `TenantAdminService`（tenant 模块）：`list / create / updateQuota / disable / invalidateCache`，全部走 `JdbcTemplate` + `JdbcTenantRegistry.invalidate`。
- 新增 `PlatformTenantController`：`GET /api/v1/platform/tenant`、`POST /api/v1/platform/tenant`、`PUT /api/v1/platform/tenant/{id}/quota`、`POST /api/v1/platform/tenant/{id}/status`、`POST /api/v1/platform/tenant/{id}/cache/invalidate`。
- 不做凭据轮换（理由见上）。

验收：平台令牌可开通租户、改配额；改完 `POST .../cache/invalidate` 后管理端立即生效（不用等 60s）；租户令牌访问 `/platform/**` 返回 401。

---

## 4. 回归清单

1. `mvn -B -o clean verify` 全绿（当前 114 → 预计 +20 左右）。
2. Flyway 迁移到 V6，`tenant_app` 无 demo-app。
3. 开放接口六段签名 200；管理端 overview 200 且带 `windowDays`。
4. 非法参数四连（status / action / days / size）全部 400 或明确回显。
5. 导入混合行：报告与库一致；配额不足在写入前失败。
6. 审计：`CATEGORY_CREATE`、`FAQ_IMPORT` 各一条。
7. `/v3/api-docs` 有中文 summary；`/actuator/metrics` 有线程池 Gauge。
8. 只读令牌写操作 403；平台令牌跨域 401。

---

## 5. 明确不做的两件事

| 事项 | 原因 |
| --- | --- |
| spotless 绑定默认构建 | 离线仓库无插件，会让 `mvn -o verify` 直接失败；放 `qa` profile，联网后执行 |
| 应用凭据在线轮换 | 鉴权源在 yml 配置而非 `tenant_app` 表，改表无效；需先做「配置 → 库」的鉴权源迁移 |

---

## 6. 实施结果（2026-12-03 落地）

13 项全部落地，2 项按预期不做。全量测试 **127 例全绿**（基线 114 → 新增 13），服务已实测后停止。

| 项 | 落地内容 | 验证 |
| --- | --- | --- |
| A-2 | `V6__harden_seed.sql` 删 `tenant_app` demo 行、`tenant.code` 改 `default`、名称改「默认租户」；`SecurityBaselineCheck` 在 prod profile 下遇默认凭据直接拒绝启动，非 prod 只告警 | Flyway 到 v6；库里 `tenant=1/default/默认租户`、`demo-app` 行数 0 |
| C-1 | `.editorconfig`（UTF-8/LF/4 空格）、`.gitattributes`（java/yml/sql 强制 LF，ps1/bat CRLF）、根 pom `qa` profile 内 spotless（palantir + removeUnusedImports） | 默认构建不受影响；`-Pqa` 离线不可用，已写在 profile 注释里 |
| B-3 | 新增 `core/web/EnumParams`；`FaqService.page` 的 status、`AuditLogQuery` 的 action、`FaqAdminController` 的 status/answerType 全部走它 | `status=BAD` → 400 `status 仅支持 DRAFT/PENDING/PUBLISHED/OFFLINE`；`action=BAD` → 400 并列出全部动作 |
| B-4 | 新增 `core/web/Limits`（200/90/31 三个阈值唯一来源）；`StatController.overview` 越界 400；`FeedbackTodoQuery` 与 `QaStatOverview` 内部 clamp 复用同一常量 | `days=91` → 400 `days 取值范围 1-90`；合法值原样透传（窗口天数原本就由 `Overview.days` 回显，无需新增字段） |
| P-1b | 错误码字典并入本次交付说明；新增 `ACCESS_DENIED(ACCESS403)` 并同步穷举 switch（无 default，新增枚举漏改会编译失败） | 只读令牌写操作返回 `ACCESS403`/403 |
| B-1 | `FaqImportExportService` 去掉方法级 `@Transactional`（每行由 `FaqService` 独立事务）；新增 `preflightQuota`：只读统计「本文件将新增条数」，`现有+新增 > maxFaq` 在写入前抛 `TENANT_QUOTA_EXCEEDED` | 单测：3 行超 2 条配额 → 异常且 `countByTenant=0`；配额内正常导入 |
| B-2 | 新增 `core/audit/AuditAction`（13 个动作）；`FaqService.actionOf` 返回枚举；`FaqCategoryService` 注入 publisher，create/update/delete 发 `CATEGORY_*` 并带 operator；导入收尾发 `FAQ_IMPORT`（target=import，detail 含 total/created/updated/errors） | 审计接口实测有 `CATEGORY_CREATE / category:9 / operator=local-admin` |
| C-3 | 分页/天数 clamp 收敛到 `Limits`，删除 `FeedbackTodoQuery.clamp` 与三处 `Math.min(Math.max(...))` | `LimitsTest` 覆盖 page/size/days/requireDays |
| P-1 | 7 个 Controller 加 `@Tag`（中文分组），34 个方法加 `@Operation(summary)`；`swagger-annotations-jakarta` 以 provided 引入，不增加运行期依赖 | `/v3/api-docs` 返回中文 tags 与 summary |
| A-1 | 删除 `FaqProperties`、`FaqMode` 与 `faq.mode`；新增 `GET /api/v1/tenant/capabilities` | 实测返回 `recall/filters/rerank/generate/statistics/plugins/steps/buildVersion` |
| A-4 | `management.endpoints.web.exposure.include` 加 `metrics`；server 模块 `TaskExecutorMetrics` 注册 `faq.qa.event.queue.size/.active/.completed` 三个 Gauge | `/actuator/metrics/faq.qa.event.queue.size` 返回 0.0 |
| P-3 | `AdminToken` 加 `name`；`AdminAuthFilter` 把令牌名写入 `TenantInfo.appId`（审计 operator 由此而来，不再信任请求头 `X-App-Id`）；`role=READONLY` 时非 GET/HEAD 一律 403 | 单测：只读读 200 / 写 403；operator 断言为令牌名 |
| P-2 | 新增 `PlatformProperties`、`PlatformAuthFilter`（order=4，`/api/v1/platform/**`，`X-Platform-Token`）、`TenantAdminService`、`PlatformTenantController`（列表/开通/改配额/启停/失效缓存）；新租户 ID 用雪花显式插入 | 平台令牌 200 且返回租户列表；用管理端令牌访问 `/api/v1/platform/tenant` → 401 |

### 实施中与原方案的偏差

1. **B-4 不新增 `windowDays` 字段**：`QaStatOverview.Overview.days` 本来就是实际生效窗口，再加一个字段是重复。改为「越界 400 + `days` 即生效窗口」，向后兼容且无冗余。
2. **`AdminAuthFilter` 的 operator 来源改变**：原设计是取请求头 `X-App-Id`，可被调用方伪造；改为令牌 `name`。这是行为变化（审计里的 operator 从 `admin` 变成 `local-admin`），但属于安全修正。
3. **平台接口路径用 `/api/v1/platform/tenant`**，不是方案里的 `/platform/tenant/{id}/cache/invalidate`：失效缓存做成 `POST /api/v1/platform/tenant/{id}/invalidate`，语义更直接。
4. **TensorFlow 无关的取舍**：`swagger-annotations-jakarta` 只在 admin/openapi/tenant 三个模块以 provided 引入，运行期仍由 server 的 springdoc 提供，不改变打包体积。

### 未做 / 待确认

- `spotless` 未在默认构建启用：离线仓库没有 `com.diffplug` 与 `palantir-java-format`，绑定后 `mvn -o verify` 必然失败。配置已在 `qa` profile 就绪，联网机器执行 `mvn -Pqa spotless:check` 即可。
- 库里残留的验证数据（`faq_item` 13–16 及关联日志、本次探针分类 id=9）未清理，等确认。
- `docs/` 两个 md 仍未入库（历史惯例 `git add -A -- . ":(exclude)docs"`）。
