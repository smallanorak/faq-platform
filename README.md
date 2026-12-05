# FAQ Platform

[![build](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml/badge.svg)](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

**给 ERP / OA / 工单系统补一个能维护、能审核、能审计的 FAQ 问答接口。只要有 MySQL，2C4G 就能跑。**

底层是一个多租户、可插拔的 FAQ 问答中台：不做又一个智能客服页面，也不做 RAG 编排，而是把「问答能力」做成一个能被多个业务系统调用的 HTTP 接口——租户级数据 / 配置 / 索引 / 配额四层隔离，SPI 全链路可插拔，默认只依赖 MySQL，ES / 向量库 / LLM 都按插件叠加。

> **先看清能力边界，再决定要不要用。** 当前版本内置的召回是**字符二元组相似度 + 同义问法精确命中**：字面相近的问题能召回，换个说法的近义句大概率落到兜底话术，要靠人工维护同义问法补。`rerank` 与 `generate` 是插件位，默认关闭且**仓库内尚无实现**。所以这一版准确的自我描述是「字面匹配的 FAQ 检索与治理平台」：语义召回、向量检索、LLM 生成都需要自行实现 `SearchPlugin` / `EmbeddingPlugin` / `RerankPlugin` / `LlmPlugin`，编排与降级路径已经留好。不想读文档就启动后问实例自己：`GET /api/v1/tenant/capabilities`。

## 60 秒看到效果

有 Docker 时不用装 JDK，镜像已在 GHCR，本地不编译：

```bash
git clone https://github.com/smallanorak/faq-platform.git
cd faq-platform
docker compose -f docker/docker-compose-ghcr.yml up -d
```

约 40 秒后打开 `http://localhost:8080/`（根路径会跳到演示页）。

没有 Docker，用本机 JDK 17：

```bash
./scripts/demo-up.sh                                            # Linux / macOS
powershell -ExecutionPolicy Bypass -File scripts/demo-up.ps1    # Windows
```

脚本按需构建、启动服务并打开演示页。页面上输入问题就能走完整链路——签名、限流、召回、组装答案、提交反馈——不用 Postman，也不用手算 HMAC。签名在浏览器里用 WebCrypto 完成，仅用于本地演示。

![demo](docs/assets/demo.gif)

想部署一个公网可访问的演示站（一台 2C4G，含 500 条演示 FAQ 自动导入），见 [docs/部署在线演示.md](docs/部署在线演示.md)。

## 差异化

| 维度 | 常见开源方案 | FAQ Platform |
| --- | --- | --- |
| 定位 | RAG 应用编排 / IM 客服窗口 / 单点 FAQ 页面 | 面向业务系统的问答中台，可嵌入、可被多系统调用 |
| 租户 | 单租户或弱隔离 | 租户级数据 / 配置 / 索引 / 配额隔离；模型由 `LlmPlugin` 按租户装配 |
| FAQ 治理 | 只有问题 + 答案 | 标准问题 + 同义问法 + 版本快照 + 四态发布闸门（含提交人 / 发布人留痕）+ 负反馈闭环 |
| 部署 | 依赖重（向量库、大模型） | 默认只要 MySQL；ES / 向量库 / LLM 都按插件叠加，能力矩阵由 `/capabilities` 自证 |
| 接入 | 只有 HTTP 接口 | AppKey + HMAC 签名 + 防重放 + 限流；管理端与平台端两套令牌完全隔离 |

## 架构

```
平台层（租户、套餐、配额、全局插件、审计）
  └─ 租户层（分类、FAQ、同义词、模型配置、接入应用、统计）
       └─ 接入层（/openapi/v1：签名 → 防重放 → 租户上下文 → 限流）
            └─ 调度层（AnswerPipeline：过滤 → 召回 → 重排 → 阈值裁决 → 生成/兜底）
                 └─ SPI 插件层（Search / Rerank / Llm / Embedding / Filter）
                      └─ 存储层（MySQL + 可选 ES / 向量库 / Redis）
```

## 模块

| 模块 | 说明 | 当前状态 |
| --- | --- | --- |
| `faq-platform-core` | SPI、DTO、租户上下文、错误码、Pipeline、统一返回体与全局异常 | 已完成 |
| `faq-platform-tenant` | 租户请求头过滤器、隔离策略（行级） | 已完成 |
| `faq-platform-faq` | FAQ 增删改查、状态流转、同义问法、变更事件 | 已完成 |
| `faq-platform-filter` | 敏感词过滤插件 | 已完成（包含匹配，词库大时换 DFA） |
| `faq-platform-plugin/memory-search` | 内存召回（字符二元组相似度） | 已完成 |
| `faq-platform-plugin/es-search` | Elasticsearch 召回（REST 直连，索引按租户拆分，ES 不可用自动回退内存） | 已完成，默认关闭 |
| `faq-platform-statistic` | 调用日志、反馈落库、日聚合、审计查询 | 已完成 |
| `faq-platform-admin` | 租户端 FAQ 管理接口、能力查询、导入导出 | 已完成（含中文 OpenAPI 注解） |
| `faq-platform-openapi` | 签名校验、问答 / 反馈接口、接入凭据签发与加密 | 已完成 |
| `faq-platform-server` | 装配、配置、Flyway 迁移、actuator | 已完成 |
| `ollama-llm` / `bge-embedding` / `rerank` | 生成、向量化、重排插件 | 待实现 |

## 运行模式与能力

没有 `faq.mode` 开关（早期三档配置从未被读取，已删除）。**实例能力由「装配了哪些插件」+「pipeline 步骤开关」共同决定**，不再靠一份声明式的档位承诺。

| 能力 | 来源 | 当前状态 |
| --- | --- | --- |
| 召回（recall） | `SearchPlugin` 实现，内置 `memory`，可选 `es` | 可用 |
| 内容过滤（filters） | `FilterPlugin` 实现，内置 `sensitive-word` | 可用（`pipeline.steps.filter`） |
| 统计（statistics） | 调用日志、反馈落库、日聚合 | 可用 |
| 向量化（embedding） | `EmbeddingPlugin` 实现 | 接口已注册、Pipeline 未消费，`embedding=false` |
| 重排（rerank） | `RerankPlugin` 实现 | 未装配，`rerank=false` |
| 生成（generate） | `LlmPlugin` 实现 | 未装配，`generate=false` |

启动后直接问实例自己：

```bash
curl http://localhost:8080/api/v1/tenant/capabilities -H "X-Admin-Token: local-admin-token"
# {"recall":true,"filters":true,"rerank":false,"generate":false,"embedding":false,"statistics":true,
#  "plugins":["sensitive-word","memory"],"steps":{"filter":true,"rerank":false,"generate":false},
#  "buildVersion":"0.2.1"}
```

接入方判断「能不能做 RAG」不用猜文档，读这个接口即可；插件清单里带 `(disabled)` 后缀表示已装配但被开关关闭。

## 快速开始

> 六条路径（裸机 jar / Linux systemd / Docker 单容器 / Compose 单机与多实例 / K8s）的依赖矩阵、选型条件与常见坑，集中在 [deploy/README.md](deploy/README.md)。下面是最常用的四条。

### 1. Docker（推荐）

```bash
cd docker
docker compose -f docker-compose-lite.yml up -d --build
```

首次启动会执行 Flyway 建表（v1→v15）。种子数据只有一个默认租户（`code=default`，名称「默认租户」）与 3 条 FAQ；**不含任何应用凭据**——开放接口的 appId/appSecret 来自 `faq.openapi.apps` 配置，默认值只用于本地开发（见「安全基线」）。

### 2. 本地 Maven

```bash
# 需要 JDK17、Maven 3.8+、本地 MySQL 8.0（库名 faq_platform）
mvn -pl faq-platform-server -am clean package -DskipTests
java -jar faq-platform-server/target/faq-platform-server.jar
```

健康检查：`curl http://localhost:8080/actuator/health`

生产部署请加 `--spring.profiles.active=prod`：该 profile 会校验默认令牌与默认密钥，命中即拒绝启动，避免"忘了改默认值"上线。详见 [SECURITY.md](SECURITY.md)。

### 3. 本机直启脚本

```powershell
powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1          # 直接启动
powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1 -Rebuild # 先打包再启动
```

脚本会优先读取 `JAVA_HOME` / `MAVEN_HOME`，可用 `-Port 18080` 改端口。

### 4. 一键起 demo 站

```powershell
powershell -ExecutionPolicy Bypass -File scripts/demo-up.ps1
```

在 `start-local.ps1` 的基础上加了「等就绪 + 打开演示页」，适合对外演示或录屏。已有服务占用端口时直接复用，不会重复启动。

## 接口文档（Swagger UI）

服务起来后打开 `http://localhost:8080/swagger-ui.html`，55 条路径 / 69 个操作按租户侧 / 平台侧 / 开放接口三个下拉分组排列，组内共 17 个业务标签：

| 分组 | 路径前缀 | 鉴权 | 说明 |
|---|---|---|---|
| `admin-租户管理`（9 个标签） | `/api/v1/tenant/**` | `X-Admin-Token` | FAQ、分类、统计、反馈、审计、能力、常用语、WebHook、排障，47 条 |
| `platform-平台治理`（7 个标签） | `/api/v1/platform/**` | `X-Platform-Token` | 租户治理、接入凭据签发、令牌管理、跨租户审计/用量/排障/内容查看，20 条 |
| `openapi-外部接入` | `/openapi/**` | 四个签名头 | 给第三方系统的问答与反馈，2 条 |

用法：点右上角 **Authorize**，按分组填对应令牌（本地默认 `local-admin-token` / `local-platform-token`），之后该组所有接口自动带上请求头；页面刷新不丢。每个请求会显示服务端耗时。

两点限制要知道：

- 开放接口的 `X-Signature` 是 HMAC 签名，在页面上手算不现实，**联调用 `scripts/qa-demo.ps1` 或 `docs/接入指南-外部系统.md` 里的三语言示例**，Swagger 只用来看结构。
- 文档地址随 `springdoc.api-docs.enabled` 开关控制，生产环境建议关掉。

对应的 OpenAPI 规范文件：`/v3/api-docs/{admin-租户管理|platform-平台治理|openapi-外部接入}`，可直接喂给 `openapi-typescript` 或各类 SDK 生成器。

界面选型的完整对比（Swagger / 轻量单页 / 完整后台，含工作量拆解）见 `docs/前端方案-A-B-C.md`。

## 管理台页面（轻量单页）

随 jar 一起发布，无需 node、无需构建，打开即用：

```
http://localhost:8080/admin.html
```

> 不打算对外提供这个页面时，设 `FAQ_ADMIN_UI_ENABLED=false` 重启即可，`/admin.html` 直接 404，接口与 Swagger 不受影响。

登录时填两个令牌（可只填一个，各自的菜单才会出现；只存在本标签页 sessionStorage，关标签页即清）：

| 令牌 | 头 | 本地默认 | 解锁的功能 |
|---|---|---|---|
| 租户管理 | `X-Admin-Token` | `local-admin-token` | FAQ 管理 |
| 平台治理 | `X-Platform-Token` | `local-platform-token` | 接入凭据、管理令牌、租户用量 |

页面能力：

- **FAQ 管理**：状态 / 关键词 / 分类 / 标签四种条件组合筛选分页（关键词由服务端匹配问题与答案，标签下拉带使用次数）、新建/编辑（问题、答案、类型、分类、标签、同义词、权重、创建即发布）、按状态给可用的流转按钮（提交审核 / 发布 / 驳回 / 下线）、版本历史查看与回滚、勾选后批量提交审核 / 发布 / 下线 / 打标签 / 删除（逐条独立事务，部分成功会列出每条失败原因）、CSV 导出、CSV 导入（先校验再落库，错误行定位到行号）
- **常用语**：按场景维护固定话术（开场白 / 兜底 / 转人工 / 结束语），可停用、编辑、软删；同一场景最多一条启用，**兜底**那条会直接用于「没命中 FAQ」时的回答，不必改配置文件
- **接入凭据**：列表区分 DB / CONFIG 来源、签发（密钥自动生成、**只明文显示这一次**、可复制，可设应用级 QPS 与到期时间）、启停、轮换密钥、配额/到期调整、删除（仅 DB 行）、手动失效缓存
- **管理令牌**：在线签发只读/管理令牌（明文只显示一次）、轮换、停用、删除；给客户开只读账号不用再停一次服务
- **租户用量**：按租户看窗口内调用量、命中率、兜底与拦截次数、平均耗时、FAQ 存量；一次 `GET /api/v1/platform/usage?days=N` 拿全
- **键盘可达性**：页签是 `role="tab"` + `aria-selected`，弹窗是 `role="dialog" aria-modal`（打开即聚焦、Tab 在框内循环、Esc 关闭、关闭后焦点还原），提示条带 `aria-live`。过安全评审时这一项会被问

设计上有意保留的边界：

- **关键词走子串匹配**：`keyword` 同时匹配问题与答案，用 `LIKE '%x%'`，用不上索引，适合单租户千级 FAQ；上万级要换全文索引或搜索引擎插件。用户输入里的 `%`、`_` 按字面处理（转义符用 `!`，避免反斜杠在 MySQL 与 H2 语义不一致）。
- **导入是贴 CSV 文本**：不走文件选择器，避免再引一个上传接口；导出的文件可以直接贴回去。
- **无权限细分**：两个令牌都填就能看到两个菜单，没做角色互斥。真要分权得先有账号体系。
- **页面本身不鉴权**：`/admin.html` 是公开静态资源，谁都能打开，但没有令牌调不通任何接口。不想让它对外时设 `FAQ_ADMIN_UI_ENABLED=false`，该路径直接返回 404（页面仍在 jar 里，不占额外产物），也可以放在内网或网关后面。

三张实拍（1440 宽，默认演示数据）：

**FAQ 管理** —— 状态/关键词/分类/标签四种条件组合，按状态给流转按钮，批量与导入导出都在这一页。

![FAQ 管理](docs/assets/admin-faq.png)

**未命中待办** —— 按问法字面聚合兜底问题（同义说法不自动合并）。每条可以先点「找相似」看看有没有能合并的旧条目：同租户的已发布 FAQ 会按相似度排出来，确认后一键把这条问法并入它的同义问法，不用新建重复条目；确实没有才点「转草稿」。下面是点了「没用」的负反馈明细。

![未命中待办](docs/assets/admin-todo.png)

**租户管理** —— 开通、配额、启停，操作列四按钮单行不溢出；改配额会失效本实例缓存，多实例下其他节点等 TTL 过期。

![租户管理](docs/assets/admin-tenant.png)

## 调用示例

开放接口必须签名，签名串为 `appId\nmethod\npath\ntimestamp\nnonce\nbody`（六段，换行分隔），HMAC-SHA256 后转小写十六进制，放在 `X-Signature` 头。

- `method`：HTTP 方法，大写，如 `POST`
- `path`：请求路径，如 `/openapi/v1/qa/ask`；**不含查询串，不做尾部斜杠归一化**（`/x` 与 `/x/` 是两个不同的签名）
- `body`：原始请求体字节的 UTF-8 文本；GET 等无请求体时为空串

method 与 path 参与签名，是为了让一个签名只能用于它当时被签发的那个端点——只签 body 时，空 body 的请求可以把 A 端点的签名原样发到 B 端点，nonce 只能保证不重复，不能保证不跨端点。

`X-Timestamp` 支持 **秒（10 位）或毫秒（13 位）** Unix 时间戳，两种都可以，推荐毫秒；服务端统一按毫秒与服务器时间比对，默认容差 300 秒。签名串里使用的是**你发送的原始字符串**，不做单位换算——发什么就签什么。

```bash
# Windows PowerShell 一键演示（自动计算签名）
powershell -ExecutionPolicy Bypass -File scripts/qa-demo.ps1 -Question "怎么开通账号"
```

等价的 curl（签名需自行计算）：

```bash
# X-Timestamp 为毫秒；秒级（10 位）同样支持
curl -X POST http://localhost:8080/openapi/v1/qa/ask \
  -H "Content-Type: application/json" \
  -H "X-App-Id: demo-app" \
  -H "X-Timestamp: 1730000000000" \
  -H "X-Nonce: 9f2c1b7e" \
  -H "X-Signature: <按上面规则计算>" \
  -d '{"question":"怎么开通账号","topK":3}'
```

返回结构：

```json
{
  "code": "OK",
  "message": "success",
  "data": {
    "source": "FAQ",
    "answer": "请在 OA 系统「账号申请」页面提交工单……",
    "hits": [{"faqId": 1, "question": "如何申请账号", "score": 0.98, "matchedBy": "synonym"}],
    "traceId": "1948351276032634880",
    "costMs": 3
  },
  "traceId": "1948351276032634880"
}
```

**幂等（可选）**：加一个 `Idempotency-Key` 头（1–64 位，字符集 `[A-Za-z0-9._:-]`）后，同一个键只会真正处理一次。`/qa/ask` 与 `/qa/feedback` 都支持。

- 首次请求照常处理，响应头 `Idempotent-Replay: false`
- 同键重试直接回放首次结果：`data` 与首次一致（`data.traceId` 仍是首次那个，可以拿它去调 `/feedback`），外层 `traceId` 是本次链路，响应头 `Idempotent-Replay: true`
- 首次还没算完、结果没落库时又来同键请求 → `409 IDEMPOTENT409`，过一会儿用同一个键重试即可
- 首次处理抛异常（模型超时等）会立刻释放占位，同键可以直接重试，不用等过期
- 键按「应用 + 端点」隔离（`appId:endpoint:key`，endpoint 取 `ask` / `feedback`）：两个应用用同一串字面量互不影响，同一个应用在一次提问和一次反馈里用同一串也不会互相抵消
- 反馈没有返回体，回放时 `data` 为 `null`、`Idempotent-Replay: true`；作用是避免用户连点把负反馈放大成多条统计
- 结果保留 24h（`faq.openapi.idempotency-ttl`）
- 与 `X-Nonce` 无关：重试仍必须换 nonce，否则先被防重放拦掉。要"重新问一次"就换一个新键
- 存储跟 nonce/限流同一套开关：`faq.openapi.store=redis` 时是跨实例共享的（`faq:idem:*`）

### 现成客户端

两种拿法，按需要选：

**`sdk/faq-client`（推荐，JDK 17 + Jackson）** —— 独立的 Maven 工程，有坐标、有 DTO、有单测：

```bash
cd sdk\faq-client
mvn -o install
```

```xml
<dependency>
  <groupId>com.faqplatform</groupId>
  <artifactId>faq-client</artifactId>
  <version>0.2.1</version>
</dependency>
```

```java
try (FaqClient c = FaqClient.builder()
        .baseUrl("http://localhost:8080").appId(APP_ID).appSecret(SECRET).build()) {
    AskResult r = c.ask("怎么重置密码");
    c.feedback(r.traceId(), null, true, "答案有帮助");
}
```

**`examples/java-signature`（零依赖，单文件可跑）** —— 教学版，只用 JDK 自带 `HttpClient` 与 `javax.crypto`，正则解析响应，适合先读懂签名契约再决定要不要引依赖：

```bat
cd examples\java-signature
run.cmd "怎么重置密码"
```

两者签名算法、重试策略、错误封装完全一致。哪些错误该重试、重试时 nonce 必须换而幂等键不能换、`AUTH401` 这些真实返回码，写在 `examples/java-signature/README.md`；SDK 的构建与 Maven Central 发布流程写在 `sdk/faq-client/README.md`。

> SDK 尚未发布到 Central，现在只能 `mvn install` 到本地仓库或私有 Nexus。

## 管理端接口

管理端身份**只认令牌**：令牌与租户在 `faq.admin.tokens` 绑定，租户身份不再来自请求头。请求头 `X-Tenant-Id` 仅做一致性校验，与令牌不一致直接 403。

```bash
curl "http://localhost:8080/api/v1/tenant/faq?page=1&size=20" -H "X-Admin-Token: local-admin-token"
```

**FAQ 维护与审核流**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/faq?page=1&size=20&status=PUBLISHED&keyword=退款&categoryId=3&tag=财务` | 分页查询；四个过滤条件均可选、可组合，`keyword` 同时匹配问题与答案，`tag` 按**整标签**匹配（`财务` 不会命中 `财务会计`） |
| GET | `/api/v1/tenant/faq/{id}` | 详情（含同义问法） |
| POST | `/api/v1/tenant/faq` | 新增（`publish=true` 直接发布并生成 v1 快照） |
| PUT | `/api/v1/tenant/faq/{id}` | 修改内容（**不改变发布/审核状态**） |
| DELETE | `/api/v1/tenant/faq/{id}` | 软删除（释放问题指纹，可重建同名问题） |
| POST | `/api/v1/tenant/faq/{id}/status` | 统一状态流转，body `{"status":"PENDING"}` |
| POST | `/api/v1/tenant/faq/{id}/submit` | 提交审核 DRAFT → PENDING |
| POST | `/api/v1/tenant/faq/{id}/publish` | 发布 PENDING/OFFLINE → PUBLISHED |
| POST | `/api/v1/tenant/faq/{id}/reject` | 驳回 PENDING → DRAFT |
| POST | `/api/v1/tenant/faq/{id}/offline` | 下线 PUBLISHED → OFFLINE |
| GET | `/api/v1/tenant/faq/tags` | 标签云：`[{tag,count}]`，按使用次数倒序、同次数按名称排序 |
| POST | `/api/v1/tenant/faq/batch/status` | 批量流转，body `{"ids":[1,2,3],"status":"PUBLISHED"}`；单次最多 200 条 |
| POST | `/api/v1/tenant/faq/batch/tags` | 批量打标签，body `{"ids":[1,2],"tags":["财务"],"mode":"ADD"}`，`mode` 取 `ADD`/`REMOVE`/`REPLACE` |

状态机：`DRAFT → PENDING/PUBLISHED`、`PENDING → PUBLISHED/DRAFT`、`PUBLISHED → OFFLINE`、`OFFLINE → PENDING/PUBLISHED`；其余流转返回 `409 FAQ409S`。

**流转留痕**：`submit` 写 `submitted_by`（令牌 `name`，与审计 `operator` 同口径）与 `submitted_at`，`publish` 写 `published_by` 与 `published_at`；`GET /faq/{id}` 把这四个字段一并返回（V15 加的列），管理台编辑弹窗直接显示「提交人 … | 发布人 …」。

> 这里叫「审核四态」，实际是一道**发布闸门**，不是双人复核：状态机不校验提交人与发布人是否不同，同一个 `TENANT_ADMIN` 令牌可以把 `DRAFT → PENDING → PUBLISHED` 一口气走完，留痕里两个名字会是同一个。要真做双人复核，得先有「人」这一层实体与角色（现在库里只有令牌），勉强拼一个判断条件只会得到一个能被同一个令牌绕过的假闸门——所以只把「谁提交、谁发布」如实记下来，让同一个人全程操作这件事在界面上看得见。

**幂等**：目标状态与当前状态相同时直接返回成功（HTTP 200），不写版本、不发变更事件、不重复审计。前端重复点击「发布」不会产生 v2/v3 空快照。

**批量语义**：批量的每个 id 各走一次独立的 `FaqService` 调用，拥有各自的事务、审计与索引事件——第 3 条因状态机不合法失败时，前 2 条已经真实生效，不会整体回滚。响应是部分成功语义：`{"total":6,"succeeded":5,"failed":[{"id":9,"message":"不允许从 DRAFT 流转到 OFFLINE"}]}`，HTTP 仍是 200。`ids` 会去重保序，空数组、非法状态、单标签含英文逗号（与分隔符冲突）均返回 400。

**令牌与角色**：`faq.admin.tokens[].name` 会写进审计的 `operator`（请求头 `X-App-Id` 不再参与身份判定）；`role: READONLY` 的令牌只允许 `GET/HEAD`，其余方法返回 `403 ACCESS403`。

**版本与回滚**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/faq/{id}/versions?limit=20` | 版本列表（每次发布/回滚生成一条） |
| GET | `/api/v1/tenant/faq/{id}/versions/{version}` | 单个版本快照 JSON |
| GET | `/api/v1/tenant/faq/{id}/diff?from=1&to=2` | 字段级差异 |
| POST | `/api/v1/tenant/faq/{id}/rollback` | 回滚，body `{"version":1}`，恢复内容并置为已发布 |

**分类 / 统计 / 反馈 / 审计 / 导入导出 / 能力**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/capabilities` | 能力矩阵：召回/过滤/重排/生成/嵌入/统计 + 已装配插件 + 步骤开关 + 构建版本。`embedding` 现在恒为 `false`——`EmbeddingPlugin` 已注册进 `PluginRegistry` 并被披露，但没接入主链路，向量召回仍由 `SearchPlugin` 自持 |
| GET | `/api/v1/tenant/category` | 分类扁平列表 |
| GET | `/api/v1/tenant/category/tree` | 分类树 |
| POST/PUT | `/api/v1/tenant/category`、`/api/v1/tenant/category/{id}` | 新增/修改（防自挂与循环，body `{"parentId":null,"name":"账号","sortNo":0}`，写操作记审计） |
| DELETE | `/api/v1/tenant/category/{id}` | 删除（有子分类或仍被 FAQ 引用时拒绝，软删并记审计） |
| GET | `/api/v1/tenant/stat/overview?days=7` | 调用量、命中率、兜底率、Top 未命中问题、负反馈数；`days` 取 **1–90**，越界 400，响应里的 `days` 即实际生效窗口 |
| POST | `/api/v1/tenant/stat/aggregate?from=2026-12-01&to=2026-12-03` | 历史区间补算聚合行：只作用于令牌绑定租户，串行执行，单次最多 31 天，`to` 不得晚于今天，重复调用幂等 |
| GET | `/api/v1/tenant/stat/trend?days=7` | 按日趋势数组，日期连续（无数据的日期也返回全 0），最后一天固定是今天；历史日期有聚合行就读 `qa_stat_daily`，缺聚合行的回退明细，今天永远走明细 |
| GET | `/api/v1/tenant/stat/top?days=7&limit=10&source=FAQ` | 高频问题（`questions`）与高命中 FAQ（`topFaqs`，左连 `faq_item` 取问题文本）；`source` 可选 `FAQ`/`FALLBACK`/`GENERATED`/`REJECTED`，空表示全部 |
| GET | `/api/v1/tenant/feedback/todo?days=7&limit=20` | 反馈待办：未命中问题 + 负反馈明细 |
| GET | `/api/v1/tenant/faq/similar?question=…&limit=5` | 为未命中问题找最接近的已发布 FAQ：阈值放到 0 再跑一次召回，按 `faqId` 去重后返回 `faqId`/`question`/`score`/`matchedBy`/`answerPreview`。分数只表示相对排序，不表示可以直接回答 |
| POST | `/api/v1/tenant/feedback/draft` | 一键转草稿，body `{"question":"…"}` |
| GET | `/api/v1/tenant/audit?page=1&size=20&action=FAQ_PUBLISH` | 审计日志；`action` 取值见下方「审计动作」，非法值 400 |
| GET | `/api/v1/tenant/call-log/{traceId}` | 按 traceId 反查一条调用明细：提问原文、来源、最高分、命中的 FAQ、耗时、反馈结论；只查得到本租户的记录，跨租户返回 404。`traceId` 长度 1–64，空或超长 400 |
| GET | `/api/v1/tenant/webhook` | WebHook 订阅列表；`secret` 只回掩码（前 4 + `****` + 后 4，按解密后的明文算），明文只在创建/轮换时由调用方自己持有 |
| POST | `/api/v1/tenant/webhook` | 新建订阅，body `{"url":"https://example.com/hook","secret":"<16–128 位>","events":"faq.published,feedback","enabled":true,"remark":"…"}`；`url` 只收 http/https 且 ≤500 字符，`events` 出现未知值 400 |
| PUT/DELETE | `/api/v1/tenant/webhook/{id}` | 修改 / 软删订阅；`PUT` 是部分更新，未传的字段保持原值，传 `secret` 即轮换 |
| GET | `/api/v1/tenant/webhook/{id}/deliveries?page=1&size=20&status=FAILED` | 投递记录分页，`status` 可选 `PENDING`（含等待重试）/ `SUCCESS` / `FAILED` |
| POST | `/api/v1/tenant/webhook/{id}/test` | 同步投递一条 `webhook.test`，返回 `{ok,responseCode,costMs,error}`；**不入库、不占重试配额**，用于接之前先验连通与签名 |
| POST | `/api/v1/tenant/webhook/{id}/deliveries/{deliveryId}/retry` | 手工重投一条未成功的投递记录：重置为 `PENDING`、`attempts=0`、清空 `responseCode/lastError`，交给下一轮扫描（≤15s）发出；记录 ID 与 `X-FAQ-Delivery` 不变，对方仍可据此幂等。已成功返回 `409 FAQ409S`，不属于本订阅或不存在返回 `404`，写审计 `WEBHOOK_RETRY` |
| GET | `/api/v1/tenant/faq/export` | 导出全量 CSV（带 BOM，文件名 `faq-{tenantId}-{date}.csv`，多租户下载不互相覆盖） |
| POST | `/api/v1/tenant/faq/import?dryRun=true` | 导入 CSV，`Content-Type: text/plain`；默认 dry-run |

```bash
# 导入预览（不落库）
curl -X POST "http://localhost:8080/api/v1/tenant/faq/import?dryRun=true" \
  -H "X-Admin-Token: local-admin-token" -H "Content-Type: text/plain; charset=utf-8" \
  --data-binary "@faq.csv"
```

CSV 表头固定为 `question,answer,answerType,tags,synonyms,weight,status`；`tags`/`synonyms` 用 `|` 分隔，已存在的问题按内容更新（不改状态），单行失败不影响其他行，错误按行号返回。

导入语义有三条是刻意这么设计的：

1. **逐行独立事务**：整批不包在一个大事务里。5000 行中途失败时，前面的行已经真实入库——报告说你导成功了 3200 行，库里就正好是 3200 行。查重改为导入前**一次批量预取**该租户的问题指纹（`FaqService.idsByQuestion`），把原来的 N 次 `findIdByQuestion` 压成 1 次；写入仍是逐行走 `FaqService`，保留审计、事件与索引刷新。再往下要提速就得绕开 service 自写 `addBatch`，代价是丢掉这些副作用，不值得（实测 4 行 28–44ms）。
2. **写入前配额预检**：先算「本批新增条数 + 现有条数」是否超 `max_faq`，超了在**第一行落库之前**就返回 `TENANT429`，不会出现"导到一半才发现配额不够"的半截数据。
3. **`dryRun` 默认 true**：只解析与校验，不写库；要真导必须显式 `?dryRun=false`。

导入收尾会写一条 `FAQ_IMPORT` 审计（成功/失败行数），逐行操作本身不再单独刷审计，避免 5000 行把审计表写爆。

> `PUT /faq/{id}` 是**全量覆盖**：未传的 `tags` / `synonyms` 会被清空，只改答案时请把原有字段一并带上。

**审计动作**（31 个，由 `AuditAction` 枚举驱动，写与查共用同一份定义）：

`FAQ_CREATE`、`FAQ_CREATE_PUBLISHED`、`FAQ_UPDATE`、`FAQ_PUBLISH`、`FAQ_OFFLINE`、`FAQ_SUBMIT`、`FAQ_REJECT`、`FAQ_ROLLBACK`、`FAQ_DELETE`、`FAQ_IMPORT`、`FAQ_BATCH_STATUS`、`FAQ_BATCH_TAG`、`FAQ_TAG_UPDATE`、`CATEGORY_CREATE`、`CATEGORY_UPDATE`、`CATEGORY_DELETE`、`APP_CREATE`、`APP_UPDATE`、`APP_DELETE`、`TOKEN_CREATE`、`TOKEN_UPDATE`、`TOKEN_DELETE`、`WEBHOOK_CREATE`、`WEBHOOK_UPDATE`、`WEBHOOK_DELETE`、`WEBHOOK_RETRY`、`PHRASE_CREATE`、`PHRASE_UPDATE`、`PHRASE_DELETE`、`PHRASE_TEMPLATE_APPLY`、`PLATFORM_VIEW_FAQ`

`PLATFORM_VIEW_FAQ` 只在平台端调 `/api/v1/platform/tenant/{tenantId}/faq` 时写入——平台能看租户内容这件事本身要留痕，否则「只读」就成了一条没人知道的旁路。

### WebHook 回调

业务系统不必轮询——订阅后平台把变更推过去。设计上有三条硬约束：

1. **不在业务事务里发 HTTP**。事件先按订阅落 `webhook_delivery` 的 `PENDING` 行，业务事务提交后 `WebhookDeliveryJob` 再扫表投递（每 15s 一轮、单轮 20 条）。下游挂了、慢了、超时了都拖不住审核和提问，事件也不会因为事务回滚而误发（`@TransactionalEventListener(AFTER_COMMIT)`）。
2. **重试是有上限的退避**。失败后 `attempts+1`，按 30s / 2m / 10m / 1h / 6h 退避，累计 5 次仍失败置 `FAILED` 并留 `lastError`。`PENDING` 表示还在队列里，不是丢了。
3. **签名可离线复算**。`X-FAQ-Signature: sha256=<hex>`，签名串是 `timestamp + "." + body` 的 HMAC-SHA256（小写 hex），密钥就是订阅时的 `secret`。时间戳进了签名，对方校验时可以顺带做 5 分钟重放窗口。

订阅的事件值：`faq.created`、`faq.updated`、`faq.published`、`faq.offline`、`faq.deleted`、`feedback.negative`、`feedback.positive`；写 `feedback` 等于收两类反馈，写 `*` 等于全收。请求体是统一包络：

```json
{"event":"faq.published","tenantId":1,"occurredAt":"2026-12-03T15:16:56.139Z",
 "data":{"faqId":44,"changeType":"PUBLISHED"}}
```

`data` 按事件不同：FAQ 类是 `{faqId, changeType}`，反馈类是 `{traceId, appId, faqId, useful, remark}`。`X-FAQ-Delivery` 是投递记录 ID，重试时不变，对方可以据此做幂等。

失败记录不必等退避走完、也不必手工改库：管理台「WebHook」→「投递记录」里对非 `SUCCESS` 的行点「重投 / 立即重试」，或直接调 `POST /{id}/deliveries/{deliveryId}/retry`。它只把记录重置成待投递，HTTP 由下一轮扫描发出——重投是运维动作，不该让管理端请求线程卡在下游超时上。注意重投复用原 `X-FAQ-Delivery`，所以对方按这个头做过幂等的话，重投会被识别为同一条事件而不是新事件。

```bash
# 先建订阅，再点一次测试，确认网络与签名都对
curl -X POST http://localhost:8080/api/v1/tenant/webhook \
  -H "X-Admin-Token: local-admin-token" -H "Content-Type: application/json" \
  -d '{"url":"https://example.com/faq-hook","secret":"webhook-secret-0123456789","events":"faq.published,feedback"}'
curl -X POST http://localhost:8080/api/v1/tenant/webhook/1/test -H "X-Admin-Token: local-admin-token"
```

> `faq.webhook.enabled=false` 时订阅接口照旧可用，但事件只入队不投递——本地和压测环境用它把外呼关掉。订阅的 `secret` 自 V10 起与接入凭据共用同一把主密钥做 AES-256-GCM 加密入库（`v1:` 前缀，列扩到 `VARCHAR(512)`）；主密钥 `FAQ_APP_SECRET_KEY` 没配时只能明文存并在启动日志里告警，密文损坏则投递直接失败而不是拿乱码去签名。管理台「WebHook」页能完成订阅的增删改、测试投递、投递记录查看与失败记录一键重投。
>
> 主密钥轮换走灰度：新密钥配到 `faq.openapi.secret-key`，旧密钥临时配到 `faq.openapi.secret-key-previous`。解密先试当前密钥，失败才回落旧密钥；**加密永远用当前密钥**。因此启动日志打出「已启用上一把主密钥（灰度解密）」后，老密文照常可用，逐个 `PUT` 轮换掉订阅密钥与接入凭据，再把 `secret-key-previous` 去掉即可收尾。接入凭据与 WebHook 共用这一对配置。

### 常用语（场景话术）

「没命中 FAQ 时回一句什么」以前只能改配置 `faq.pipeline.fallback-answer`：全局一条、所有租户共用、改完还要重启。V14 起按租户入库，管理台「常用语」页签可直接维护。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/phrase` | 列表（不含已删），按排序号返回 |
| POST | `/api/v1/tenant/phrase` | 新建，body `{"scene":"FALLBACK","title":"默认兜底","content":"没找到相关答案，已为你转人工","sortNo":0,"enabled":true,"remark":""}` |
| PUT | `/api/v1/tenant/phrase/{id}` | 全量更新 |
| PUT | `/api/v1/tenant/phrase/{id}/enabled?enabled=false` | 启停 |
| DELETE | `/api/v1/tenant/phrase/{id}` | 软删 |
| GET | `/api/v1/tenant/phrase/templates` | 通用模板预览（四场景各一条，不落库） |
| POST | `/api/v1/tenant/phrase/templates/apply` | 一键套用模板 |

**通用模板**：四个场景各有一条中性文案（不绑定行业、不写死联系方式），管理台「套用通用模板」先弹窗预览再落库，落库后就是普通的可改记录。套用规则只有一条：**该场景一条未删记录都没有才创建**——已有记录（哪怕停用、哪怕被改过）一律跳过，所以它不会覆盖你自己写的文案，重复点也不会造重复数据。返回 `{"created":3,"skippedScenes":["FALLBACK"]}`。

模板只解决"从零开始不知道写什么"，不解决"新租户自动拥有话术"：开通租户时不会自动插数据，需要管理员点一次（或调一次 `apply`）。

场景枚举四个：`GREETING`（开场白）、`FALLBACK`（兜底）、`TRANSFER_HUMAN`（转人工）、`CLOSING`（结束语）。其中**只有 `FALLBACK` 目前被问答链路消费**：没命中 FAQ 时 `AnswerPipeline` 先取本租户启用的兜底话术，取不到才回落 `faq.pipeline.fallback-answer`；取话术本身抛异常也只记一条 warn 后回落，不会把"查不到话术"变成"问答失败"。其余三个场景是给外部渠道（H5 客服、企微、坐席台）取文案用的数据，本平台的问答接口不会自动把它们拼进答案，开放接口这一版也没有暴露。

**同一租户同一场景最多一条启用**，由业务层校验——软删加启停的组合没法用一个唯一索引表达，这种约束写进 DDL 只能靠生成列之类的技巧，不值得。再启用一条会返回 400 并提示"该场景已有启用的话术，请先停用再启用本条"。

兜底话术每次问答都要读，因此按租户做了 **30 秒 TTL 缓存**，任何写操作清掉本租户缓存。多实例下其他实例最多滞后一个 TTL，这是已知限制：要强一致得接 Redis 广播，或者把 `TenantPhraseService.DEFAULT_CACHE_TTL_MS` 改小（改成 0 等于不走缓存、每次问答都查一次库）。

## 平台端接口（跨租户治理）

平台端使用**独立令牌** `X-Platform-Token`（配置 `faq.platform.tokens`），与租户令牌互不通用：用 `X-Admin-Token` 打 `/api/v1/platform/**` 返回 401，用平台令牌打 `/api/v1/tenant/**` 同样 401。平台令牌不绑定租户——治理本身就要跨租户。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/tenant` | 租户列表（不含已删） |
| POST | `/api/v1/platform/tenant` | 开通租户，body `{"code":"acme","name":"Acme","maxFaq":5000,"maxQps":20}`；ID 由雪花生成、`code` 全局唯一、配额必须 > 0 |
| PUT | `/api/v1/platform/tenant/{id}/quota` | 改配额，body `{"maxFaq":8000,"maxQps":50}`，改完立即失效本实例租户缓存 |
| PUT | `/api/v1/platform/tenant/{id}/status?enabled=false` | 启停租户（停用后由租户守卫拦截请求） |
| POST | `/api/v1/platform/tenant/{id}/invalidate` | 手动失效本实例租户缓存；多实例下其他实例仍要等 `cache-ttl` |

管理台「租户管理」页签调的就是这五个接口，无需再 curl。

> **`id` 在 JSON 里是字符串，不是数字**：租户 ID 由雪花生成，19 位，超出 JavaScript 的 `Number.MAX_SAFE_INTEGER`（2^53-1）。按数字下发会被前端静默舍入成另一个 ID，后续 PUT/DELETE 全部打到不存在的租户上。所以 `TenantRow.id` 用 `@JsonSerialize(using = ToStringSerializer.class)` 序列化为字符串，Java 侧仍是 `Long`。调用方拼接路径时直接当字符串用即可。

**管理端令牌在线管理**（V13 起落库，`admin_token` 只存 SHA-256 摘要，明文只在签发/轮换响应里出现一次）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/token` | 令牌列表，只回 `name/tenantId/role/enabled/remark/时间`，不含摘要与明文 |
| POST | `/api/v1/platform/token` | 签发，body `{"name":"cs-readonly","tenantId":1,"role":"READONLY","remark":"客服只读"}`；`name` 唯一（软删后可同名重建），`role` 取 `TENANT_ADMIN`/`READONLY` |
| PUT | `/api/v1/platform/token/{id}` | 改 `name/role/enabled/remark`（不含明文，换密钥请用 rotate） |
| POST | `/api/v1/platform/token/{id}/rotate` | 轮换，返回新明文，旧令牌立即失效 |
| DELETE | `/api/v1/platform/token/{id}` | 软删 |

防呆：**不允许停用或吊销最后一个启用中的 `TENANT_ADMIN`**（400 明确提示），避免把管理台锁死；`READONLY` 令牌不参与该判断。恢复路径是把软删的同名令牌重新建出来——启动时 `seed()` 会复活该行并写入新的摘要。

**跨租户用量视图**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/usage?days=7` | 按租户聚合窗口内调用量：`total/faqHits/fallbacks/rejected/hitRate/avgCostMs` + `faqCount`（`faq_item` 未删存量）。数据直查 `qa_call_log`，含当天，不依赖日聚合任务 |

`hitRate` 的分母剔除了 `rejected`（被过滤器拦截的请求不该算"没答上"），所以 `faqHits + fallbacks + rejected` 才是 `total`。

**接入应用凭据**（外部系统调用 `/openapi/**` 的 appId 与密钥）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/app` | 数据库应用 + 配置文件应用合并列表，密钥一律掩码（密文行显示 `v1:cipher`），带 `maxQps` 与 `expiresAt` |
| POST | `/api/v1/platform/app` | 签发，body `{"appId":"crm-portal","tenantId":2,"name":"CRM 门户","secret":"<≥16位>","enabled":true,"maxQps":30,"expiresAt":"2027-01-01T00:00:00Z"}`；`maxQps` / `expiresAt` 可省略；密钥 AES-256-GCM 加密入库，响应只回掩码 |
| PUT | `/api/v1/platform/app/{appId}` | 改租户/名称/启停、调 `maxQps`（0 取消应用级覆盖）、设 `expiresAt`（`clearExpiresAt=true` 清成永不过期），或传 `secret` 轮换（旧密钥立即失效）；`appId` 不可改 |
| DELETE | `/api/v1/platform/app/{appId}` | 软删，历史调用日志仍可按 appId 追溯 |
| POST | `/api/v1/platform/app/{appId}/invalidate` | 手动失效本实例凭据缓存 |

**跨租户审计检索**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/audit?tenantId=1&action=FAQ_PUBLISH&operator=local-admin&from=2026-12-01&to=2026-12-03&page=1&size=20` | 全部租户的审计流水。`tenantId` 省略即全部租户（租户侧同名接口缺租户号时返回空页，不会越权）；`action` 必须是枚举值，非法 400；`operator` 子串匹配；`from`/`to` 是日期闭区间（`to` 含当天 23:59:59），起止颠倒 400；平台级操作（开通租户、签发凭据）的 `tenantId` 为 `null` |

**跨租户排障（按 traceId 反查）**

客户报障时手里只有一串 traceId（前端提示文案或浏览器控制台里那个）。聚合数字回答不了「这一次到底发生了什么」，所以给了按 traceId 取单条明细的通道：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/call-log/{traceId}` | 跨租户取一条调用明细，响应带 `tenantId`：`question`（提问原文）、`source`、`topScore`、`hitFaqId`/`hitFaqQuestion`、`costMs`、`createdAt`，以及该次调用**最新一条**反馈的 `useful`/`remark`。查不到 404 |

> 这条通道能看到租户的提问原文，是平台侧最敏感的只读能力，靠平台令牌保管与网络边界控制。租户侧对应接口 `GET /api/v1/tenant/call-log/{traceId}` 有租户隔离，越界 404。

**平台只读查看租户内容**

平台运营以前只能看到「这个租户有 8 条 FAQ」这类数字，内容本身看不到，排查「客户说某条答案不对」时只能让对方截图。现在可以只读查看，但只给了看：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/tenant/{tenantId}/faq?page=1&size=20&status=PUBLISHED&keyword=密码` | 该租户的 FAQ 分页，参数与租户侧列表一致；不需要该租户的任何令牌 |
| GET | `/api/v1/platform/tenant/{tenantId}/faq/{id}` | 单条详情，含 `submittedBy/submittedAt/publishedBy/publishedAt` 留痕 |

三条边界是明确的：

1. **只读**。这两个接口所在 Controller 没有任何写方法，平台不能替客户改内容——那是一条不该存在的权限。
2. **不是 impersonation**。不签发临时租户令牌、不把请求伪装成租户操作，只在响应里带上 `tenantId`；审计 `operator` 仍是平台令牌的 `name`。
3. **留痕**。每次查询都写一条 `PLATFORM_VIEW_FAQ` 审计（列表记 `faq:*` 与查询条件，详情记 `faq:{id}`），事后能查出谁在什么时候看了哪个租户的什么。


```bash
curl -X POST http://localhost:8080/api/v1/platform/app \
  -H "X-Platform-Token: local-platform-token" -H "Content-Type: application/json" \
  -d '{"appId":"crm-portal","tenantId":1,"name":"CRM 门户","secret":"crm-portal-secret-2026","maxQps":30}'
```

凭据解析规则：**表优先、配置文件兜底**。表里存在的 appId 以表为准（停用后不会被 yml 里的同名应用复活），表里查不到才读 `faq.openapi.apps`。命中结果缓存 `faq.openapi.credential-cache-ttl`（默认 60s），停用/轮换的最长生效延迟就是这个值，平台端写操作会立即失效本实例缓存。

**配额与到期**：限流配额优先级是「应用 `max_qps` → 租户 `max_qps` → `faq.openapi.default-qps`」，应用级为 0 表示不覆盖，所以历史数据行为不变；响应头 `X-RateLimit-Limit` 回显的是实际生效的配额。`expires_at` 到期后该 appId 直接按不可用处理（401，不回落配置文件），缓存条目也不会被"续命"过期时间之外。

> **外部系统怎么接**：见 [`docs/接入指南-外部系统.md`](docs/接入指南-外部系统.md)（租户归属决策、三种语言的签名示例、错误矩阵、重试与限流、上线检查清单）。

> **平台端令牌与接入凭据是两套东西**：`X-Platform-Token` 只治理平台接口，`appId + appSecret` 只调开放接口。平台令牌泄露不等于外部系统通行证泄露。

```bash
curl http://localhost:8080/api/v1/platform/tenant -H "X-Platform-Token: local-platform-token"
```

> **凭据在线轮换已支持**：`PUT /api/v1/platform/app/{appId}` 传新 `secret` 即完成轮换，旧密钥在下一次缓存过期（或调用 `invalidate` 后）失效。V7 之前的库内明文密钥会在下次轮换时转成密文，`tenant_app.app_secret` 列保留但不再写入。

## 接口契约

OpenAPI 3 文档由 Controller 自动扫描生成，17 个 Controller 全部带中文 `@Tag`、69 个方法全部带 `@Operation(summary)`，接入方看 Swagger 即可，不必对着代码猜。三种鉴权怎么填见上文「接口文档（Swagger UI）」。

- Swagger UI：`http://localhost:8080/swagger-ui.html`
- 分组 JSON：`/v3/api-docs/admin-租户管理`、`/v3/api-docs/platform-平台治理`、`/v3/api-docs/openapi-外部接入`
- 全量 JSON：`/v3/api-docs`

生产环境建议设置 `springdoc.api-docs.enabled=false` 关闭。

## 错误码字典

所有错误都是同一个信封：`{"code":"...","message":"...","traceId":"..."}`。`code` 与 HTTP 状态码的映射只有一处实现（`ErrorCodeStatus`，穷举 switch，新增枚举漏改会编译失败）。

| code | HTTP | 含义 | 典型触发 |
| --- | --- | --- | --- |
| `OK` | 200 | 成功 | — |
| `PARAM400` | 400 | 参数校验失败 | 枚举取值非法、`days` 越界、日期颠倒、CSV 格式错 |
| `IMPORT400` | 400 | 导入失败 | 首行不是表头、超过 5000 行、`weight` 非整数 |
| `TENANT400` | 400 | 缺少租户上下文 | 令牌未绑定租户 |
| `NOTFOUND404` | 404 | 资源不存在 | 路径不存在 |
| `FAQ404` | 404 | FAQ 不存在 | id 不存在或已删除 |
| `METHOD405` | 405 | 方法不支持 | 响应带 `Allow` 头 |
| `FAQ409` | 409 | 同租户下已存在相同问题 | 归一化后问题重复 |
| `FAQ409S` | 409 | 当前状态不允许该操作 | 非法状态流转（目标状态与当前相同则幂等成功，不报此错） |
| `IDEMPOTENT409` | 409 | 相同 `Idempotency-Key` 的请求正在处理中 | 首次结果还没落库，稍后用同一个键重试 |
| `AUTH401` | 401 | 签名/令牌校验失败 | 缺令牌、签名错、平台与租户令牌混用 |
| `AUTH402` | 401 | 时间戳超出窗口 | 默认 ±300s |
| `AUTH403` | 401 | 重复的 nonce | 同一签名重放 |
| `ACCESS403` | 403 | 当前角色无权执行 | `READONLY` 令牌发写请求 |
| `TENANT403` | 403 | 租户已禁用/已过期 | 租户 `DISABLED` 或过 `expire_at` |
| `TENANT429` | 429 | 租户配额已用尽 | FAQ 条数达 `max_faq`（导入会在写入前预检并失败） |
| `RATE429` | 429 | 请求过于频繁 | 超 `max_qps` |
| `PAYLOAD413` | 413 | 请求体超过 1MB | 验签之前拦截 |
| `PLUGIN503` | 503 | 插件不可用 | 预留状态码，当前无抛出点：没有可用召回插件时按兜底回答，不报错 |
| `SYS500` | 500 | 系统异常 | 只有真正未预期异常才出现 |



## 构建注意

Windows 上重新打包前**必须先停掉正在运行的服务**：`java -jar` 会持有 `faq-platform-server.jar`，`spring-boot:repackage` 覆盖它时抛 `PluginExecutionException`（Maven 只提示看帮助文档，真正原因被吞掉）。表现为 `mvn test` 一切正常、`package` 在 server 模块失败，且 `target` 下的 jar 还是上一次的时间戳。

## 已验证环境

| 项 | 版本 |
| --- | --- |
| JDK | 17.0.17 |
| Maven | 3.8.1 |
| MySQL | 26.10.0（utf8mb4 / utf8mb4_0900_ai_ci） |
| Spring Boot | 3.3.5 |

已验证路径：Flyway 自动迁移（v1→v10）→ 签名问答命中（FAQ 直出）→ 无签名拒绝 401 → 敏感词拦截 → 新增 FAQ 即时可召回 → 下线后兜底 → 反馈与调用日志落库 → 跨租户查询为空 → **管理端无令牌 401 / 跨租户 403 / 重复问题 409 / 编辑不改发布状态 / 超出 max_qps 返回 429 / 租户禁用后两侧均 403** → **批次 B**：审核流 `DRAFT→PENDING→PUBLISHED`、非法流转 409 `FAQ409S`、发布生成 v1 快照、编辑后下线再发布生成 v2、`diff` 返回字段差异、回滚恢复 v1 内容并置为已发布、分类树/防循环、统计概览（命中率 0.83，Top 未命中问题）、审计日志按动作过滤、CSV 导出、导入 dry-run 与正式导入、`/v3/api-docs` 与 Swagger UI 可访问 → **批次 C**：V5 建 `qa_stat_daily`、聚合任务写入当天统计行（37/29/6/0/2，与明细一致）、概览接口在聚合前后数字不变、无 Redis 时应用正常启动（`store=memory`）、Redis 双实现与聚合幂等由单测覆盖 → **批次 D**：秒级/毫秒级时间戳均被接受、5 类客户端错误不再返回 500、聚合覆盖判定改为「活跃日期是否都有聚合行」、聚合任务滚动重算今天+最近 2 天（实测补出 12-01 与 12-02 两行：1/1/0/0/0/100、1/0/1/0/0/120）、`store=Redis` 回退 memory 并告警且开放接口正常 200、`store=redis` 无 StringRedisTemplate 时启动失败 → **批次 E**：2MB 请求体 → 413 `PAYLOAD413`（上限 1MB，鉴权前拦截）、1KB 无签名请求仍 401、被拦截问题落库为 `[已拦截] 长度=15` 而非原文 → **批次 F**：签名改为六段（含 method/path），新签名 200、旧五段签名 401、跨端点 401、跨方法 401；traceId 改为雪花 ID（实测 18 位，node 位与 `FAQ_INSTANCE_ID=1` 一致，可从 ID 还原生成时间到秒）；`scripts/qa-demo.ps1` 与管理端接口同步可用 → **批次 G**：移除空模块 `faq-platform-importer`；`weight` 越界按 `[0,100]` 边界收敛（创建 `weight=500` 落库为 100），召回排序里权重只做 ≤1% 微调；埋点改为 `qa-event` 线程池异步落库（请求返回后数据最终一致，`jcmd` 可见 `qa-event-1` 线程常驻）；内存索引改为按 faqId 增量更新（改一条 FAQ 后立即提问命中新内容、旧文本不再精确命中，无需重启重建）；`POST /stat/aggregate` 补算 3 天返回 `days=3 rows=3`，跨度 32 天/起止颠倒/未来日期均 400，无令牌 401，补算后明细 71 行 / 聚合 `total=71`、`rejected=3` 三方一致；新增 filter 6、memory-search 6、admin 14 个用例 → **批次 H/I/J**：Flyway 到 v6（`demo-app` 凭据行删除、租户 `code=default` 名称「默认租户」）；`days=91` / `status=BAD` / `action=BAD` 全部 400 且文案列出可选值；`/api/v1/tenant/capabilities` 返回 `recall=true, filters=true, rerank=false, generate=false, plugins=[sensitive-word, memory]`；`/actuator/metrics/faq.qa.event.queue.size` 返回 0.0；平台令牌访问 `/api/v1/platform/tenant` 200、管理端令牌访问同一路径 401；建分类后审计出现 `CATEGORY_CREATE / category:9 / operator=local-admin`；`/v3/api-docs` 带中文 tags 与 summary → **收尾批次**：Hikari 六项连接池参数全部环境变量化、状态流转幂等（重复发布返回 200 且不生成新版本、不发事件）、导出文件名带租户 ID（`faq-{tenantId}-{date}.csv`）、补齐 9 个嵌套 public record 的 Javadoc；测试升到 128 例 → **接入凭据批次（本轮）**：Flyway 到 v7（`tenant_app` 加 `app_secret_cipher`）；平台令牌签发 `crm-portal` 后库里 `app_secret` 为 NULL、密文 71 字符且 `v1:` 前缀；用新凭据真实签名调问答返回 200 `source=FAQ`；停用后 401（不被配置文件同名应用兜底）；轮换后新密钥 200、旧密钥 401；管理端令牌打 `/api/v1/platform/app` 401；审计出现 `APP_CREATE` / `APP_UPDATE(status=DISABLED)` / `APP_UPDATE(secret=rotated)`，operator 为 `local-platform`；`/v3/api-docs` 里 ask/feedback 各带 4 个 header 参数；配置文件凭据 `demo-app` 回归仍 200。测试升到 158 例 → **界面方案 A（本轮）**：Swagger UI 分三组（`admin-租户管理` 22 条 / `platform-平台治理` 7 条 / `openapi-外部接入` 2 条，合计 31）；补 `platform-token` 鉴权定义，9 个 Controller 全部标注 `@SecurityRequirement`，Authorize 填一次令牌该组自动带上；`persist-authorization` 刷新不丢、`display-request-duration` 显示耗时、顶部搜索框；带令牌实调 `capabilities` 与 `/api/v1/platform/app` 均 200；开放接口四个头仍 required → **管理台方案 B（本轮）**：`admin.html` 随 jar 发布（`/admin.html`），双令牌登录（sessionStorage）、FAQ 列表按状态分页 + 页内过滤、新建/编辑含分类与标签、状态流转按钮按状态出现、版本历史与回滚、CSV 导入（先校验后落库）与导出、凭据签发（密钥只明文显示一次）/启停/轮换/删除/失效缓存；实测页面签发 `ui-test-app` 后用真实 HMAC 签名调 `/openapi/v1/qa/ask` 返回 200 `source=FAQ`；DB 行显示 `v1:cipher`、CONFIG 行显示掩码且无删除按钮；脚本 `node --check` 通过，浏览器实机走通新建与签发全流程 → **管理台页面开关（本轮）**：`FAQ_ADMIN_UI_ENABLED=false` 启动后 `/admin.html` 返回 404、`/swagger-ui/index.html` 与 `/api/v1/tenant/faq` 仍 200；默认启动页面 200；新增 3 个 filter 单测。测试升到 161 例 → **功能缺口第 1 批（本轮）**：GET /api/v1/tenant/faq 支持 keyword（同时匹配问题与答案）+ categoryId，管理台搜索框改为服务端查询（400ms 防抖）、分类下拉联动（实测 keyword 命中 3 条 / 100% 只命中 1 条证明 % 被转义 / 仅答案命中 1 条 / DRAFT 组合 1 条 / 不存在的分类 0 条）；导入查重改为一次批量预取（4 行 28–44ms，created 2 / updated 1 / 错误行定位到 line 5）；Flyway 到 v8（`tenant_app` 加 `max_qps`、`expires_at`），应用级配额 maxQps=1 时 X-RateLimit-Limit=1、同一秒第二次 429；设 `expiresAt` 为过去时间后签名请求 401，clearExpiresAt=true 后立即恢复 200；管理台凭据表新增「配额 / 到期」列与「配额/到期」调整弹窗。测试升到 172 例 → **功能缺口第 2 批（本轮）**：批量审核与标签体系——`tag=财务` 命中 3 条（唯一 / 首 / 中三种位置）、`tag=财` 命中 0 条（整标签匹配）、标签云 top 为 `财务=4`、批量发布 5/5、批量 ADD 标签 5/5、批量下线 5 成功 1 失败（`不允许从 DRAFT 流转到 OFFLINE`）、空 ids / 非法 status / 标签含英文逗号均 400、审计 `FAQ_BATCH_STATUS=2 FAQ_BATCH_TAG=1 FAQ_TAG_UPDATE=5`；内置浏览器实机走通标签下拉（带次数）、勾选出批量条、批量打标签弹窗、REPLACE 清空 → **跨租户审计检索与统计深化（本轮）**：平台端 `/api/v1/platform/audit` 全量 112 条且记录带 `tenantId`、`tenantId=1` 过滤零越界、`action=FAQ_BATCH_TAG` 3 条、`operator=platform` 子串 16 条、`from/to=今天` 与全量一致、分页 p1/p2 不重叠、起止颠倒 400、非法 action 400 且文案列出 19 个可选值、admin 令牌打平台审计 401；租户端 `/stat/trend?days=7` 返回 7 个连续日期且末点是今天（today total=81 / faqHits=71 / fallbacks=7 / rejected=3）、`days=0` 与 `days=999` 均 400、`/stat/top?limit=2&source=FALLBACK` 只回兜底问题、平台令牌打租户统计 401 → **WebHook 回调（本轮）**：建订阅后列表里 secret 回掩码 `webh****6789`，`ftp://` 地址 / 9 位 secret / 未知事件一律 400；发布一条 FAQ 后由投递任务在 20–35s 内（默认初始延迟 20s + 15s 扫描间隔）把 `faq.published` 推到本地接收端（`X-FAQ-Event`、`X-FAQ-Timestamp`、`X-FAQ-Signature` 齐备），用订阅 secret 对 `timestamp + "." + body` 重算 HMAC-SHA256 与头部签名逐字符一致，报文里 `faqId` 正确；`/deliveries` 显示 `SUCCESS / attempts=1 / responseCode=200`；`/test` 返回 `ok=true, code=200, costMs≈5`；改指不可达端口后记录停在 `PENDING / attempts=1` 且 `lastError` 有内容（等待退避重试）；审计 `WEBHOOK_CREATE` 计数与操作数一致，清理后订阅归零 → **WebHook 管理台页与 secret 加密（本轮）**：`admin.html` 新增「WebHook」页（列表 / 新建 / 编辑 / 测试 / 投递记录 / 删除），浏览器实机走通：建订阅只勾 `faq.published`（取消「全部（*）」后子项才可勾）→ 列表显掩码 `2497****0b9c` → 测试投递 toast `投递成功：HTTP 200，耗时 8ms` → 投递记录 `SUCCESS / 1 次 / 200` 且状态筛选生效 → 编辑时密钥留空备注可改（`已保存`）→ 删除二次确认后列表回空态；库里 `tenant_webhook.secret` 为 `v1:` 前缀 67 字符密文、不含明文，PUT 后重新加密，列表掩码按解密后的明文算（`whse****6547`），`/test` 能解密后签名成功（接收端复算通过）→ **开放接口幂等键（本轮）**：不带键两次提问 traceId 不同；带同一个 `Idempotency-Key` 第二次响应头 `Idempotent-Replay: true`、`data` 与首次逐字段一致（`traceId` / `costMs` 原样回放）、外层 traceId 是本次链路；`bad key`（含空格）与 65 位键 400 `PARAM400`、`ok.key:1_2-3` 放行；处理中撞键 409、失败释放占位均由单测覆盖 → **主密钥灰度轮换、反馈幂等、投递一键重投（本轮）**：临时应用 `rot-517561` 用密钥 A 签发后库里 `app_secret_cipher` 为 `v1:` 95 字符、接口只回掩码；换密钥 B 并把 A 配到 `secret-key-previous` 重启，启动日志出现「已启用上一把主密钥（灰度解密）」两条（OpenAPI 与 WebHook 各一条），A 加密的凭据仍能签名提问 200、A 加密的订阅 `secret` 仍能解密并签名投递（`ok=true, code=200`）；`PUT` 轮换后密文重写、新密钥 200、旧密钥 `401 AUTH401`；`/qa/feedback` 不带键两次投递 2 次、同键两次只投递 1 次且 `Idempotent-Replay: true`、同一串键在 ask 与 feedback 上互不影响；把一条已成功的投递记录改成 `FAILED` 后调 `/retry` 返回 `PENDING/attempts=0` 且记录 ID 不变，20s 内扫描重新投递成功（`attempts=1`），接收端对同一 `X-FAQ-Delivery=10` 收到两次，审计留痕 `WEBHOOK_RETRY / webhook:8 / delivery=10`，已成功记录重投 `409 FAQ409S`、跨订阅/不存在 `404 NOTFOUND404`；Swagger 重算为 42 个 path / 52 个操作（租户 39、平台 11、开放 2），10 个业务分组；`secret-key-previous` 与 `secret-key` 填成同一把时只记一条 WARN 并忽略，不谎报灰度 → 测试升到 244 例 → **0.2.1 收敛**：管理端分页参数强校验（`page < 1`、`size` 不在 1–200 一律 400 `PARAM400`，响应带字段名）、`GET /` 302 到 `/demo.html`（管理台关闭时两者都 404）、es-search 作为第二个召回实现（ES 故障自动让位内存插件）、ArchUnit 分层约束、GHCR 镜像发布，测试升到 **367 例**。

测试规模：**367 个用例**（core 51、tenant 47、faq 43、filter 11、memory-search 17、es-search 8、statistic 51、admin 42、openapi 79、server 18），`mvn -B clean verify` 全绿；server 里 5 个 Testcontainers 集成用例在无 Docker 的机器上自动跳过。覆盖率（JaCoCo 聚合口径）：**行 80.1%、分支 64.4%**。

**错误映射（实测）**：请求体 JSON 非法 400 `PARAM400`、参数取值非法 400、路径不存在 404 `NOTFOUND404`、方法不支持 405 `METHOD405`（带回 `Allow` 头）、未暴露的 actuator 端点 404；只有真正未预期的异常才返回 500 `SYS500`。`X-Timestamp` 秒级与毫秒级均被接受，秒级超窗同样拒绝。

**已知问题**

- Flyway 10.10 会打印 `MySQL 26.10 is newer than this version of Flyway ... latest supported 8.1` 警告，迁移本身执行正常。生产环境建议用 MySQL 8.0 / 8.4 LTS，或等 Flyway 支持 26.x 后升级 `flyway.version`。
- MySQL 26.x 对 `TINYINT(1)` 的显示宽度已弃用，迁移日志有 `Integer display width is deprecated` 警告，不影响使用；`TINYINT(1)` 仍被 Connector/J 映射为布尔。
- MySQL 26.x 把 `GENERATED` 列为保留字，用作列名会报 1064，故聚合表列名为 `generated_count`（与 `faq_item` 保持一致）。
- 多实例相关代码（Redis nonce/限流、索引失效广播）只有单测与静态核对，`docker-compose-cluster.yml` 未端到端跑过；镜像构建与单容器运行已实测（非 root、healthy、`/actuator/prometheus` 可抓）。
- 版本快照只记录「发布时」的内容，草稿的编辑不产生版本；回滚会生成一个新版本而不是移动指针。
- 聚合任务每 5 分钟滚动重算「今天 + 最近 `backfill-days` 天」（默认 2），当天的概览接口仍读明细，跨零点后才有聚合收益；历史区间是否走聚合表按「凡是有明细的日期是否都已有聚合行」判定，缺任何一天都整体回退明细（没有问答的日期不参与判定，低频租户同样可用聚合）。任务漏跑或历史数据晚到时，用 `POST /api/v1/tenant/stat/aggregate?from=&to=` 手动补算。
- 问答埋点改为异步写库（线程池 `qaEventListener`，核心 2 / 上限 4 / 队列 2000）：正常停机有 5s 排空，但 `kill -9` 或数据库长时间不可用时队列里未执行的事件会丢（队列满只 `WARN` 丢弃，绝不阻塞问答）。需要「一条都不能丢」的租户应改为 MQ 投递。
- 索引失效广播的消息格式已带 faqId，滚动发布时新旧实例混跑会解析失败——旧实例按整租户失效处理（安全降级，只多一次重建），新实例收到旧格式消息时同样整体失效。建议同版本一起发布。
- `spring.data.redis.lettuce.pool` 未配置：classpath 没有 `commons-pool2`，Lettuce 默认使用共享单连接（Netty 异步复用），普通 QPS 下无需连接池；确有需要时再引入 `commons-pool2` 并显式开启。
- 开放接口请求体上限固定 **1MB**（`CachedBodyRequestWrapper.MAX_BODY_BYTES`），超限在验签之前直接返回 `413 PAYLOAD413`。问答请求远小于该值；如确有更大的批量接口，另开路径而不是放大这个上限。
- 被安全策略拦截的提问（`source=REJECTED`）在 `qa_call_log.question` 中记为 `[已拦截] 长度=N`，不保存原文。因此历史数据中早期那批拦截记录的原文仍存在，如需清理需手工处理；`topMissed` 统计不受影响（只统计兜底问题）。
- 签名协议为六段（`appId\nmethod\npath\ntimestamp\nnonce\nbody`），旧五段签名直接拒绝。当前无第三方接入，未做双签过渡；若日后已有外部调用方，再按 `X-Signature-Version` 之类的头做灰度。
- `traceId` 从 32 位十六进制 UUID 改为 18–19 位十进制雪花 ID（字段类型仍是字符串，契约不变）。若有外部系统按"32 位长度"校验 traceId，需要放宽。雪花节点号由 `FAQ_INSTANCE_ID` 决定，多实例必须配置不同的数字，否则同一毫秒内可能生成重复 ID。
- **单一时区**：统计的「今天」按 JVM 时区、日聚合按 DB 会话时区（连接串固定 `serverTimezone=Asia/Shanghai`）计算，不按租户所在地。跨时区租户看到的「今日」是北京时间今日；要按租户本地日界切分，得给 `tenant` 加时区字段并改聚合分组键，属独立改造。部署时务必让 JVM 时区与 DB 会话时区一致，否则聚合行会落到错误日期。
- 审计 `operator` 从「请求头 `X-App-Id`」改为「令牌配置的 `name`」。这是安全修正（请求头可伪造），但历史审计记录仍是旧口径，按 operator 过滤时要意识到这个断点。
- 导入查重已改为一次批量预取，写入仍逐行走 `FaqService`（保留审计/事件/索引刷新）；要再提速就得绕开 service 做 `addBatch`，会丢这些副作用，当前不做。
- 平台端可启停租户、改配额、失效缓存，并签发/轮换/停用接入凭据；但**多实例下缓存的失效只作用于收到请求的那台实例**，其余实例要等 `credential-cache-ttl` / `cache-ttl`（默认 60s）。需要秒级全局生效就得加广播（与索引失效同一套 Redis pub/sub），当前没做。
- 跨租户审计检索是**过滤 + 分页**，不做聚合看板：平台端 `/api/v1/platform/audit` 走 `audit_log` 的索引扫描，没有按操作人 / 动作的预聚合。审计表随写操作线性增长，量大时应定期归档或直连 ELK，别把它当分析库用。
- 应用级 QPS 是**每实例**的秒级固定窗口（`memory` 用进程内计数、`redis` 用共享计数），多实例 `memory` 模式下实际总配额 = 单实例配额 × 实例数；`redis` 模式才是全局配额。
- 幂等键是**减少重复计算**的尽力语义，不是严格 exactly-once：进程在「已抢位、结果还没回填」之间被 `kill -9` 或崩溃，占位会留到 `idempotency-ttl`（默认 24h）过期，这期间同键只能拿到 409 或换键重试。真正要强一致得把幂等表与业务结果放进同一个事务，当前为「不重复跑一遍 LLM」这个主要收益做了取舍。`/qa/ask` 与 `/qa/feedback` 都支持幂等，键空间按 `appId:endpoint:key` 隔离；但幂等只管「同一个键不重复处理」，不同键提交同一条反馈仍会各记一次。
- 主密钥灰度只支持「当前 + 上一把」两把，不是无限多代：连续轮换两次后，最早那把密钥加密的残留密文就解不开了，会以「密文损坏」暴露出来。轮换节奏要控制在一轮灰度内把所有密文 `PUT` 重写完毕。
- `memory` 模式的幂等表在进程内，重启即清空（用户在重启后同键重试会被重新处理一次）；多实例必须 `store=redis`，否则同一键打到不同节点会各算一次。

## 配置要点

```yaml
faq:
  # 没有 mode 开关：能力 = 已装配插件 + pipeline.steps 开关，运行时可查 /api/v1/tenant/capabilities
  # 版本号：默认留空 → 读构建期生成的 META-INF/build-info.properties，回显 version@构建时间；
  # 留空还读不到才回 dev。容器打灰度标签时用 FAQ_BUILD_VERSION 覆盖
  build-version: ${FAQ_BUILD_VERSION:}
  admin:                         # 管理端鉴权：令牌绑定租户
    enabled: true
    token-header: X-Admin-Token
    # admin_token 表缓存时长：平台端签发/停用/轮换的生效延迟（多实例即最长不一致窗口）
    token-cache-ttl: ${FAQ_ADMIN_TOKEN_CACHE_TTL:60s}
    tokens:                      # 仅作启动种子：首次启动写入 admin_token 表，之后以表为准
      - name: local-admin                            # 写进审计 operator，不再信任请求头
        token: ${FAQ_ADMIN_TOKEN:local-admin-token}  # 生产必须用环境变量覆盖
        tenant-id: 1
        role: TENANT_ADMIN                           # READONLY：非 GET 一律 403
  platform:                      # 平台端独立令牌，只作用于 /api/v1/platform/**（仍只读配置，不入库）
    tokens:
      - name: local-platform
        token: ${FAQ_PLATFORM_TOKEN:local-platform-token}
  pipeline:                      # 召回效果的主旋钮，私有化现场不改包即可调
    default-top-k: ${FAQ_PIPELINE_TOP_K:5}
    default-threshold: ${FAQ_PIPELINE_THRESHOLD:0.55}   # 命中阈值，低于则兜底或走生成
    recall-factor: ${FAQ_PIPELINE_RECALL_FACTOR:3}      # 开启 rerank 时召回池放大倍数
    timeout-ms: ${FAQ_PIPELINE_TIMEOUT_MS:3000}
    max-question-length: ${FAQ_PIPELINE_MAX_QUESTION:500}
    steps:
      filter: true
      rerank: false
      generate: false            # 内网默认不调用大模型，FAQ 直出
  plugin:
    memory:
      enabled: true
      min-score: ${FAQ_MEMORY_MIN_SCORE:0.2}            # 召回分数下限，低于该值直接丢弃
  filter:
    sensitive:
      enabled: ${FAQ_SENSITIVE_ENABLED:true}
      # 词表文件优先：UTF-8 文本，每行一词，空行与 # 注释忽略；按 mtime 热加载（约 5s 内生效），
      # 文件读不到时沿用上一份词表而不是清空（避免"静默放行"）
      words-file: ${FAQ_SENSITIVE_WORDS_FILE:}
      words: ["敏感词示例"]      # 未配置 words-file 时用这里；也可用 FAQ_FILTER_SENSITIVE_WORDS=a,b,c 整体覆盖
  openapi:
    timestamp-tolerance-seconds: ${FAQ_OPENAPI_TIMESTAMP_TOLERANCE:300}  # 签名时间戳容差，跨时区现场放宽
    nonce-ttl: ${FAQ_OPENAPI_NONCE_TTL:5m}    # 防重放窗口，必须 >= 时间戳容差
    default-qps: 20              # 租户未取到 max_qps 时的兜底限流
    store: memory                # memory（单实例，进程内）/ redis（多实例共享 nonce 与限流）
                                 # 其它取值（含 Redis 这类大小写不符）回退 memory 并打 WARN；
                                 # 写 redis 但容器没有 StringRedisTemplate 时启动失败
    # 凭据加密主密钥（64 位十六进制 = 32 字节）：配置后平台端可签发/轮换凭据，tenant_app 存密文；
    # 未配置时只能使用下面 apps 里的配置凭据（本地开发场景）
    secret-key: ${FAQ_APP_SECRET_KEY:}
    # 上一把主密钥（可选）：轮换灰度期专用，当前密钥解不开才回落；加密永远用 secret-key
    secret-key-previous: ${FAQ_APP_SECRET_KEY_PREVIOUS:}
    # 凭据缓存时长：停用/轮换的最长生效延迟
    credential-cache-ttl: ${FAQ_APP_CREDENTIAL_CACHE_TTL:60s}
    # 幂等结果保留时长：同 Idempotency-Key 的回放窗口，过期后同键会重新处理
    idempotency-ttl: 24h
    apps:                        # 配置凭据：表里查不到该 appId 时才使用，属于兜底来源
      - app-id: demo-app
        app-secret: ${FAQ_DEMO_APP_SECRET:demo-secret-please-change}  # 默认值仅本地开发，prod 下拒绝启动
        tenant-id: 1
  stat:
    aggregation:
      enabled: true              # 每 5 分钟滚动重算今天与最近 backfill-days 天到 qa_stat_daily
      backfill-days: 2           # 回补窗口，跨零点写入/异步落库延迟/历史补录都靠它收敛
  cluster:
    enabled: false               # 多实例时置 true，开启 Redis 索引失效广播
  webhook:                       # WebHook 回调：事务提交后落表，定时任务再投递
    enabled: true                # false 时只入队不投递（订阅维护接口不受影响）
    max-attempts: 5              # 单条最多尝试次数，用完置 FAILED
    retry-interval: PT15S        # 扫描间隔，ISO-8601 Duration 或 15s 均可
    initial-delay: PT20S         # 启动后首次扫描延迟，避开启动期抖动
    timeout-seconds: 5           # 单次 HTTP 连接与响应超时
  tenant:
    cache-ttl: 60s               # 租户信息本地缓存时长，停用后最迟这么久生效
  data:
    redis:                       # 仅在 openapi.store=redis 或 cluster.enabled=true 时需要
      host: ${FAQ_REDIS_HOST:localhost}
      port: ${FAQ_REDIS_PORT:6379}
      timeout: 2s
```

关键环境变量：

| 分组 | 变量 | 默认 | 说明 |
| --- | --- | --- | --- |
| 数据库 | `FAQ_DB_URL` / `FAQ_DB_USER` / `FAQ_DB_PASSWORD` | 本地 `faq_platform` | 连接串固定 `serverTimezone=Asia/Shanghai` |
| 连接池 | `FAQ_DB_POOL_MAX` / `FAQ_DB_POOL_MIN_IDLE` / `FAQ_DB_CONN_TIMEOUT` | 10 / 2 / 3000ms | 小规格实例下调，避免每连接 ~1–2MB 堆占用把容器打满 |
| 连接池 | `FAQ_DB_MAX_LIFETIME` / `FAQ_DB_IDLE_TIMEOUT` / `FAQ_DB_POOL_NAME` | 1800000ms / 600000ms / `faq-pool` | `max-lifetime` 必须短于 MySQL `wait_timeout`，否则会拿到被服务端关掉的连接 |
| 鉴权 | `FAQ_ADMIN_TOKEN` / `FAQ_PLATFORM_TOKEN` / `FAQ_DEMO_APP_SECRET` | 均为开发默认值 | **prod profile 下仍是默认值或过短则拒绝启动**（`SecurityBaselineCheck`） |
| 接入凭据 | `FAQ_APP_SECRET_KEY` / `FAQ_APP_SECRET_KEY_PREVIOUS` / `FAQ_APP_CREDENTIAL_CACHE_TTL` | 空 / 空 / 60s | 64 位 hex（`openssl rand -hex 32`）；**接入凭据与 WebHook 订阅密钥共用这一对**；不配主密钥则平台端不能签发凭据、库里密文凭据不可用、WebHook 密钥退回明文存；`PREVIOUS` 只在轮换灰度期填，填错格式启动即失败 |
| 管理台页面 | `FAQ_ADMIN_UI_ENABLED` | true | false 时 `/admin.html` 返回 404；页面仍在 jar 内，其它静态资源与接口不受影响 |
| 开放接口 | `FAQ_OPENAPI_STORE` / `FAQ_CLUSTER_ENABLED` / `FAQ_TENANT_CACHE_TTL` | memory / false / 60s | 多实例三项见下节 |
| 统计 | `FAQ_STAT_AGGREGATION` / `FAQ_STAT_BACKFILL_DAYS` | true / 2 | 是否跑日聚合、回补天数 |
| 多实例 | `FAQ_INSTANCE_ID` | 主机名-PID | 必须各实例不同：雪花节点号 + 广播回声判断 |
| Redis | `FAQ_REDIS_HOST` / `FAQ_REDIS_PORT` / `FAQ_REDIS_PASSWORD` / `FAQ_REDIS_HEALTH` | localhost / 6379 / 空 / false | 仅 `store=redis` 或 `cluster.enabled=true` 时必需 |
| WebHook | `FAQ_WEBHOOK_ENABLED` / `FAQ_WEBHOOK_MAX_ATTEMPTS` / `FAQ_WEBHOOK_TIMEOUT_SECONDS` | true / 5 / 5 | 关掉即「只记录不投递」 |
| 运维 | `FAQ_BUILD_VERSION` | 空（读构建产物） | 留空时回显 `版本@构建时间`；填了则覆盖 |
| 召回旋钮 | `FAQ_PIPELINE_TOP_K` / `FAQ_PIPELINE_THRESHOLD` / `FAQ_PIPELINE_RECALL_FACTOR` / `FAQ_PIPELINE_TIMEOUT_MS` / `FAQ_PIPELINE_MAX_QUESTION` | 5 / 0.55 / 3 / 3000 / 500 | 私有化现场最常调的一组，改完重启生效 |
| 召回旋钮 | `FAQ_MEMORY_MIN_SCORE` | 0.2 | 低于该分值直接丢弃候选 |
| 敏感词 | `FAQ_SENSITIVE_ENABLED` / `FAQ_SENSITIVE_WORDS_FILE` / `FAQ_FILTER_SENSITIVE_WORDS` | true / 空 / 空 | 填 `words-file` 后词表按 mtime 热加载，改词不用重启；文件不可读时沿用旧词表 |
| 开放接口 | `FAQ_OPENAPI_TIMESTAMP_TOLERANCE` / `FAQ_OPENAPI_NONCE_TTL` | 300s / 5m | 容差放宽时 `nonce-ttl` 必须同步放大，否则窗口外重放会漏过 |
| 统计 | `FAQ_STAT_TODAY_INTERVAL` | `PT5M` | 今日聚合的重算频率 |
| 令牌 | `FAQ_ADMIN_TOKEN_CACHE_TTL` | 60s | 平台端令牌改动的生效延迟 |

## 备份与回滚

Flyway 只会向前迁移，`V12` 在客户生产上跑错就只能手工修库。`scripts/` 下两个脚本把「升级前留一份」变成一条命令：

```powershell
# 备份：产出 .sql + .sha256 + .meta.json（含 flyway 版本、表数、操作人、机器名），按 -Keep 清理同名旧备份
.\scripts\backup.ps1 -Database faq_platform -User faq -Password faq123456 -OutDir .\backups

# 回滚：不带 -Force 只校验摘要 + 预检库存在性；带 -Force 才先自动备份当前库，再回灌
.\scripts\restore.ps1 -File .\backups\faq_platform-20261204-165529.sql -User faq -Password faq123456
.\scripts\restore.ps1 -File .\backups\faq_platform-20261204-165529.sql -User faq -Password faq123456 -Force
```

几个刻意的选择：

- 密码走 `MYSQL_PWD` 环境变量，不进命令行（否则会留在进程列表和 PowerShell 历史里）。
- 用 `Start-Process -RedirectStandardOutput` 直写文件，不经过 PowerShell 管道——管道会把 `mysqldump` 的输出按默认编码破坏，中文数据回灌时报语法错。
- `mysqldump` 带 `--single-transaction --quick --routines --triggers --events --hex-blob`，并对 5.7 早期版本预留 `-NoTablespaces:$false`（默认带 `--no-tablespaces`，避免 `PROCESS` 权限报错）。
- 恢复**不带 `--databases`**，目标库必须已存在：宁可失败，也不要因为脚本里写错库名把别的库灌掉。

本机实测：13 张表 / V12 / 0.08MB / 1s 完成备份；`-Force` 回灌后 13→13 表、V12→V12。回灌会覆盖现有数据，**执行前先停应用**，否则连接池里的旧连接会继续写。

## 多实例部署

单实例用 `docker/docker-compose-lite.yml`（MySQL + app）。多实例用 `docker/docker-compose-cluster.yml`：MySQL + Redis + app1/app2（同一镜像）+ Nginx 负载均衡。

```bash
cd docker
docker compose -f docker-compose-cluster.yml up -d --build
curl http://localhost:8080/actuator/health
```

四个必须同时满足的条件：

1. `FAQ_OPENAPI_STORE=redis`：nonce 与会话限流改走 Redis（`faq:nonce:*` / `faq:rate:*`），否则两台实例各算各的，重放和超限都能绕过。
2. `FAQ_CLUSTER_ENABLED=true`：FAQ 变更提交后，实例通过 `faq:index:invalidate` 频道广播 `instanceId:tenantId:faqId`，其它实例按 faqId 精确替换/移除这一条；只有缺 faqId 的消息才整体失效。不开启则其它实例最长一个缓存周期内仍命中旧内容。
3. `FAQ_TENANT_CACHE_TTL`：租户信息本地缓存，默认 60s。调低租户停用/禁用的生效延迟，代价是每个实例更多 DB 查询。
4. `FAQ_INSTANCE_ID`：每个实例配不同的值（建议直接给数字，如 `1`、`2`）。它决定雪花 ID 的节点号（0–1023，数字取模、其它字符串取哈希），也是索引广播里判断"这条消息是不是我自己发的"的依据。不配置时回退为 `主机名-PID`，容器里通常也唯一，但节点号不可预测——两个实例哈希撞到同一个节点号，同一毫秒内可能生成重复 ID。

`memory` 模式不需要 Redis，进程内 nonce 与限流在单实例下语义等价；Redis 不可用时限流按拒绝处理（fail-closed），不会因为存储故障放开后端。

WebHook 投递不需要额外配置即可多实例运行：每次发送前用条件更新把记录从 `PENDING` 抢占成 `SENDING`（`UPDATE ... WHERE id = ? AND status = 'PENDING'`），只有受影响行数为 1 的实例才发 HTTP，其余实例直接跳过。持有者崩溃会留下 `SENDING` 记录，调度任务按 `locked_at` 的租约（`max(60s, 单次超时 × 3)`）把它回收成 `PENDING` 重新排队，不会永久卡死；回收不清零 `attempts`，避免反复崩溃导致无限重试。正在投递中的记录不允许手工重投（返回 `FAQ409S`），否则会和持有者的回写打架。

## 可观测性

`management.endpoints.web.exposure.include = health,info,metrics,prometheus`，K8s 探针分组已开（`/actuator/health/liveness`、`/actuator/health/readiness`）。

| 端点 | 用途 |
| --- | --- |
| `/actuator/health` | 探活；Redis 健康检查默认关闭（单实例没装 Redis 不该变 DOWN），集群下开 `FAQ_REDIS_HEALTH=true` |
| `/actuator/health/liveness` / `readiness` | 前者判断进程是否卡死，后者含 DB 连通性，失败就不接流量 |
| `/actuator/metrics` | Micrometer 指标列表（JSON，按名字逐项查） |
| `/actuator/prometheus` | Prometheus 文本格式，直接抓 |

暴露的业务指标（`management.metrics.tags.application=faq-platform`）：

| 指标 | 类型 | 说明 |
| --- | --- | --- |
| `faq_qa_requests_total{source}` | Counter | 按 `FAQ` / `FALLBACK` / `REJECTED` / `GENERATED` 分组；启动时预注册，第一条请求到达前就存在，不会出现「指标晚出现」的空白期 |
| `faq_qa_latency_seconds` | Timer | 问答耗时，含 `_count` / `_sum` 与 bucket |
| `faq_qa_event_queue_size` / `_active` / `_completed` | Gauge | 埋点线程池积压、正在落库、已完成 |
| `faq_webhook_delivery{status}` | Gauge | 投递队列里 `PENDING` / `FAILED` 的条数，直接查表，进程重启不丢 |

三个事件 Gauge 都挂在 `qaEventListener` 线程池上：`queue_size` 长期贴住上限（2000）说明数据库写入跟不上，事件会被丢弃（只 WARN，绝不阻塞问答）。

```yaml
scrape_configs:
  - job_name: faq-platform
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["10.0.0.12:8080"]
```

建议告警两条：`faq_webhook_delivery{status="PENDING"} > 100` 持续 10 分钟（投递积压）、`rate(faq_qa_requests_total{source="REJECTED"}[5m])` 突增（签名或限流异常）。

## 性能基线

单机、单接口（`POST /openapi/v1/qa/ask` 全链路）的实测数据、规格档位与成本折算，一起写在 [docs/benchmark.md](docs/benchmark.md)。结论先看规格：

- **最低规格 2C4G**：应用 + MySQL + Redis 同机，覆盖 5,000 条 FAQ、120–160 QPS，这是团队内部使用的推荐下限
- **2C2G 只适合演示**：几百条 FAQ，MySQL 与应用的堆抢内存
- **十万级换 `es-search`**：内存插件的召回是 O(N) 全扫，十万条就掉到 112 QPS / P99 128 ms，加 CPU 救不回来

千级以内三个数字是在 6 核 12 线程参考机上实测的（1,199 QPS / P99 25 ms），2C 一档是按单核实测折算的推算值，文档里逐条标注了哪些是实测、哪些是外推。

复现命令在文档里，`scripts/bench/Bench.java` 零依赖、复用 SDK 的签名实现，压测脚本自己算错签名时测出来的数字没有意义。

## 安全基线

- **两套凭据彻底隔离**：`/api/v1/tenant/**` 只认 `X-Admin-Token`，`/api/v1/platform/**` 只认 `X-Platform-Token`。拿平台令牌打租户接口、或拿租户令牌打平台接口，一律 401——不存在"平台令牌顺带能管租户"的越权路径。
- 管理端：令牌绑定租户，缺失或错误 401，跨租户 403；审计的 `operator` 取自令牌 `name`，请求头 `X-App-Id` 不再参与身份判定（伪造请求头改不了审计记录）。`role: READONLY` 的令牌发任何非 GET 请求返回 403 `ACCESS403`。`faq.admin.enabled=false` 仅供本地调试，启动告警。
- 开放接口：HMAC-SHA256 签名（覆盖 appId / method / path / timestamp / nonce / body）+ 时间戳窗口（默认 300s）+ nonce 防重放 + 限流（应用 `max_qps` → 租户 `max_qps` → 默认值，超限 429）+ 凭据 `expires_at` 到期即拒。
- 请求体上限 1MB，超限在验签前返回 413，避免超大报文在鉴权前占满堆内存。
- 被安全策略拦截的提问只记录 `[已拦截] 长度=N`，原文不落库。
- 实例内标识（traceId、集群实例标识）统一用雪花 ID（41 位时间戳 + 10 位节点 + 12 位序列，十进制 19 位），不再使用 UUID：可排序、可按时间回溯、不含随机性。
- 租户校验：不存在 / 已禁用 / 已过期一律拒绝；租户信息本地缓存（`faq.tenant.cache-ttl`，默认 60 秒），停用后最迟该时长生效。
- **种子数据不含凭据**：V6 迁移已删除历史上那条 `tenant_app` 演示凭据，Flyway 落地后库里查不到任何默认应用密钥。
- **接入凭据加密入库**：V7 起 appId 与密钥落在 `tenant_app`，密钥用 AES-256-GCM 加密（`v1:` 前缀，随机 IV，带完整性 tag），主密钥 `FAQ_APP_SECRET_KEY` 只存在于部署环境。密文被篡改或主密钥不匹配时该应用直接不可用，不会"解出一段乱码当密钥用"。平台端列表接口只回掩码，密钥明文只在那一次签发响应里出现。
- **停用不可被配置文件覆盖**：表里设为 `DISABLED` 的 appId，解析时会明确返回不可用，不会回退到 `faq.openapi.apps` 里的同名条目——否则"在平台端停用"会被 yml 悄悄复活。
- **prod 下默认密钥拒绝启动**：`SecurityBaselineCheck` 在 `prod` / `production` profile 生效，检测到仓库自带的默认令牌/密钥（`local-admin-token` / `local-platform-token` / `demo-secret-please-change`）或空值时直接抛异常让上下文启动失败，并在报错里点名是哪个配置项；不带 prod profile 时只打 WARN。长度不做强制校验——太短的密钥仍能启动，这是刻意的（长度阈值应由部署侧的密钥管理负责，代码里写死容易误伤）。

```bash
# 生产启动最少要给这三个值
export FAQ_ADMIN_TOKEN=$(openssl rand -hex 24)
export FAQ_PLATFORM_TOKEN=$(openssl rand -hex 24)
export FAQ_DEMO_APP_SECRET=$(openssl rand -hex 24)
java -jar faq-platform-server.jar --spring.profiles.active=prod
```

## Roadmap

1. 平台端：租户开通/启停/配额/缓存失效、接入凭据签发与轮换、跨租户审计检索、跨租户用量、跨租户 traceId 排障、只读查看租户 FAQ 内容已完成；管理台「租户管理」「接入凭据」「审计」「租户用量」四个页签已覆盖，不必再 curl。待做全局插件管理、套餐与计费
2. FAQ：审核流状态机、版本快照与回滚、批量导入导出、分类接口、状态/关键词/分类/标签组合筛选、导入批量查重、标签体系与批量审核、趋势与 Top 榜已完成
3. 接入：DB 化应用凭据（AES-GCM 加密 + 在线轮换）、按应用独立 QPS 配额、凭据过期时间、WebHook 回调、开放接口幂等键（ask + feedback）、WebHook 失败记录一键重投、主密钥双密钥灰度轮换已完成；Redis nonce 与限流、索引失效广播已完成
4. 插件：es-search 已完成（`docker/docker-compose-es.yml`，默认关闭）；ollama/qwen、bge-embedding、rerank 待实现。早期承诺的「Standard / RAG 两套 compose」从未存在，已从路线图删除
5. 交付：Swagger UI 三组文档与三套令牌开箱可用（方案 A）、轻量单页管理台 `admin.html`（方案 B，10 个页签：FAQ 管理 / 常用语 / 统计 / 未命中待办 / 审计 / WebHook / 租户管理 / 接入凭据 / 管理令牌 / 租户用量）已完成（含管理台截图，见「管理台页面」）；待做 Vue3 管理后台（方案 C）、Starter 嵌入模式，对比见 `docs/前端方案-A-B-C.md`
6. 工程：JaCoCo 覆盖率、ArchUnit 分层约束已接入（见「质量门禁」）；待做 spotless 提进默认构建（需先解决离线仓库缺件）、Prometheus 抓取

## License

[MIT](LICENSE)。商用、闭源二次开发、SaaS 分发都不需要额外授权，只要求随分发保留版权声明与许可副本。

仓库里的 [NOTICE](NOTICE) 不是 MIT 要求的，是主动留的归属说明：第三方组件清单，以及 MySQL Connector/J 的 GPL 边界提醒——把容器镜像分发给第三方之前值得读一遍。

## 质量门禁

`.github/workflows/build.yml`：推送到 `main`、`develop` 与 PR 都执行 `mvn -B verify`（当前 367 个用例）。CI 里起 `mysql:8.0` service 容器，集成测试（`com.faqplatform.it`）通过 `FAQ_IT_JDBC_URL` 真实连库；本机既没有 Docker 也没设该变量时，这些类自动跳过，不会让只有 JDK 的机器变红。推送到 `main` 时额外构建镜像、推到 GHCR 并做 `java -version` 冒烟；其它分支只做本地 compose 冒烟，不推镜像。

**覆盖率（JaCoCo 0.8.12）**：`mvn verify` 在每个模块产出 `target/site/jacoco`，并由 server 模块合成 `target/site/jacoco-aggregate`。后者才是真实口径——server 的集成测试会调用 faq / openapi / tenant 的类，只看单模块报告会把它们全算成「未覆盖」（用命令行注入拿到的 66.9% 就是这么偏低的）。

当前基线（2026-12-05，聚合 80.1% 行 / 64.4% 分支）：

| 模块 | 行 | 分支 |
| --- | --- | --- |
| core | 83.5% | 66.5% |
| tenant | 80.3% | 63.3% |
| faq | 81.3% | 66.8% |
| filter | 92.8% | 89.6% |
| memory-search | 92.5% | 79.3% |
| es-search | 68.1% | 51.2% |
| statistic | 91.9% | 74.7% |
| admin | 63.8% | 48.3% |
| openapi | 82.5% | 66.8% |
| server（单模块口径，不进聚合） | 60.4% | 28.8% |

门禁绑在 `verify` 上：行 **55%**、分支 **45%**，按「实测值减 2 个点以上」设定，作用只是拦住回退，不逼着刷数字。server 模块只放启动与装配代码，`check` 单独跳过（聚合报告仍包含它的数据）。低于阈值时构建失败并打印 `Rule violated`。

已知短板：`admin`（63.8% 行 / 48.3% 分支）、`es-search`（68.1%，HTTP 失败分支多，用 JDK HttpServer 冒充 ES 只能覆盖到主路径）与 `server`（60.4%，几乎全是启动装配、Actuator 配置和安全护栏）是现在最低的三个点。`core.spi` 与 `tenant.isolation` 保持 **100%**——SPI 的四个 default 方法（排序、启用、批量向量化、单条失效退化）和隔离 key 的拼接方式都有契约测试钉住，改动默认值会直接红。分层架构由 `LayeringTest`（ArchUnit）守着：`core` 依赖任何业务模块、`core.spi` 依赖 Web 容器或 JDBC 类型，构建直接失败。

代码格式基线：`.editorconfig`（UTF-8 / LF / 4 空格 / 文件末尾换行）+ `.gitattributes`（java/yml/sql/md 强制 LF，ps1/bat/cmd 用 CRLF）随仓库提交；`spotless` 放在 **`qa` profile**，默认不参与构建——离线机器缺 `com.diffplug` 与 `palantir-java-format`，绑进默认构建会让 `mvn -o verify` 直接失败。联网机器执行：

```bash
mvn -Pqa spotless:check    # 只校验
mvn -Pqa spotless:apply    # 自动格式化
```
