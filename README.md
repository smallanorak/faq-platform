# FAQ Platform

[![build](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml/badge.svg)](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

**多租户可插拔式 FAQ 智能问答中台。**

不是又一个智能客服页面，而是给 SAP、ERP、OA、工控、运维系统统一供给问答能力的底座：租户强隔离、SPI 全链路可插拔、Lite 模式零外部依赖即可跑。

## 差异化

| 维度 | 常见开源方案 | FAQ Platform |
| --- | --- | --- |
| 定位 | RAG 应用编排 / IM 客服窗口 / 单点 FAQ 页面 | 面向业务系统的问答中台，可嵌入、可被多系统调用 |
| 租户 | 单租户或弱隔离 | 租户级数据 / 配置 / 索引 / 模型隔离 + 配额 |
| FAQ 治理 | 只有问题 + 答案 | 标准问题 + 同义问法 + 版本快照 + 审核四态 + 负反馈闭环 |
| 部署 | 依赖重（向量库、大模型） | 三档模式：Lite 只要 MySQL，RAG 按需叠加 |
| 接入 | 只有 HTTP 接口 | AppKey + HMAC 签名 + 防重放 + 限流 + 回调，预留 Starter |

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
| `faq-platform-plugin/memory-search` | Lite 内存召回（字符二元组相似度） | 已完成 |
| `faq-platform-statistic` | 调用日志、反馈落库 | 已完成 |
| `faq-platform-admin` | 租户端 FAQ 管理接口 | 已完成基础 CRUD |
| `faq-platform-openapi` | 签名校验、问答 / 反馈接口 | 已完成 |
| `es-search` / `ollama-llm` / `bge-embedding` / `rerank` | Standard / RAG 插件 | 待实现 |

## 运行模式

| 模式 | 依赖 | 状态 |
| --- | --- | --- |
| Lite | MySQL + 内存召回 | 可运行 |
| Standard | + Elasticsearch 关键词召回 | 待实现 |
| RAG | + 向量库 + Embedding + LLM + Rerank | 待实现 |

## 快速开始

### 1. Docker（推荐）

```bash
cd docker
docker compose -f docker-compose-lite.yml up -d --build
```

首次启动会执行 Flyway 建表并写入演示数据（租户 `demo`、应用 `demo-app`、3 条 FAQ）。

### 2. 本地 Maven

```bash
# 需要 JDK17、Maven 3.8+、本地 MySQL 8.0（库名 faq_platform）
mvn -pl faq-platform-server -am clean package -DskipTests
java -jar faq-platform-server/target/faq-platform-server.jar
```

健康检查：`curl http://localhost:8080/actuator/health`

### 3. 本机直启脚本

```powershell
powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1          # 直接启动
powershell -ExecutionPolicy Bypass -File scripts/start-local.ps1 -Rebuild # 先打包再启动
```

脚本会优先读取 `JAVA_HOME` / `MAVEN_HOME`，可用 `-Port 18080` 改端口。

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

## 管理端接口

管理端身份**只认令牌**：令牌与租户在 `faq.admin.tokens` 绑定，租户身份不再来自请求头。请求头 `X-Tenant-Id` 仅做一致性校验，与令牌不一致直接 403。

```bash
curl "http://localhost:8080/api/v1/tenant/faq?page=1&size=20" -H "X-Admin-Token: local-admin-token"
```

**FAQ 维护与审核流**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/faq?page=1&size=20&status=PUBLISHED` | 分页查询 |
| GET | `/api/v1/tenant/faq/{id}` | 详情（含同义问法） |
| POST | `/api/v1/tenant/faq` | 新增（`publish=true` 直接发布并生成 v1 快照） |
| PUT | `/api/v1/tenant/faq/{id}` | 修改内容（**不改变发布/审核状态**） |
| DELETE | `/api/v1/tenant/faq/{id}` | 软删除（释放问题指纹，可重建同名问题） |
| POST | `/api/v1/tenant/faq/{id}/status` | 统一状态流转，body `{"status":"PENDING"}` |
| POST | `/api/v1/tenant/faq/{id}/submit` | 提交审核 DRAFT → PENDING |
| POST | `/api/v1/tenant/faq/{id}/publish` | 发布 PENDING/OFFLINE → PUBLISHED |
| POST | `/api/v1/tenant/faq/{id}/reject` | 驳回 PENDING → DRAFT |
| POST | `/api/v1/tenant/faq/{id}/offline` | 下线 PUBLISHED → OFFLINE |

状态机：`DRAFT → PENDING/PUBLISHED`、`PENDING → PUBLISHED/DRAFT`、`PUBLISHED → OFFLINE`、`OFFLINE → PENDING/PUBLISHED`；其余流转返回 `409 FAQ409S`。

**版本与回滚**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/faq/{id}/versions?limit=20` | 版本列表（每次发布/回滚生成一条） |
| GET | `/api/v1/tenant/faq/{id}/versions/{version}` | 单个版本快照 JSON |
| GET | `/api/v1/tenant/faq/{id}/diff?from=1&to=2` | 字段级差异 |
| POST | `/api/v1/tenant/faq/{id}/rollback` | 回滚，body `{"version":1}`，恢复内容并置为已发布 |

**分类 / 统计 / 反馈 / 审计 / 导入导出**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/category` | 分类扁平列表 |
| GET | `/api/v1/tenant/category/tree` | 分类树 |
| POST/PUT | `/api/v1/tenant/category`、`/api/v1/tenant/category/{id}` | 新增/修改（防自挂与循环，body `{"parentId":null,"name":"账号","sortNo":0}`） |
| DELETE | `/api/v1/tenant/category/{id}` | 删除（有子分类或仍被 FAQ 引用时拒绝） |
| GET | `/api/v1/tenant/stat/overview?days=7` | 调用量、命中率、兜底率、Top 未命中问题、负反馈数 |
| POST | `/api/v1/tenant/stat/aggregate?from=2026-12-01&to=2026-12-03` | 历史区间补算聚合行：只作用于令牌绑定租户，串行执行，单次最多 31 天，`to` 不得晚于今天，重复调用幂等 |
| GET | `/api/v1/tenant/feedback/todo?days=7&limit=20` | 反馈待办：未命中问题 + 负反馈明细 |
| POST | `/api/v1/tenant/feedback/draft` | 一键转草稿，body `{"question":"…"}` |
| GET | `/api/v1/tenant/audit?page=1&size=20&action=FAQ_PUBLISH` | 审计日志 |
| GET | `/api/v1/tenant/faq/export` | 导出全量 CSV（带 BOM，Excel 可直接打开） |
| POST | `/api/v1/tenant/faq/import?dryRun=true` | 导入 CSV，`Content-Type: text/plain`；默认 dry-run |

```bash
# 导入预览（不落库）
curl -X POST "http://localhost:8080/api/v1/tenant/faq/import?dryRun=true" \
  -H "X-Admin-Token: local-admin-token" -H "Content-Type: text/plain; charset=utf-8" \
  --data-binary "@faq.csv"
```

CSV 表头固定为 `question,answer,answerType,tags,synonyms,weight,status`；`tags`/`synonyms` 用 `|` 分隔，已存在的问题按内容更新（不改状态），单行失败不影响其他行，错误按行号返回。

> `PUT /faq/{id}` 是**全量覆盖**：未传的 `tags` / `synonyms` 会被清空，只改答案时请把原有字段一并带上。

## 接口契约

启动后可直接查看生成的 OpenAPI 3 文档：

- Swagger UI：`http://localhost:8080/swagger-ui.html`
- 原始 JSON：`http://localhost:8080/v3/api-docs`

文档由 Controller 自动扫描生成，包含管理端 `admin-token` 与开放接口 `app-signature` 两种鉴权方式。生产环境建议设置 `springdoc.api-docs.enabled=false` 关闭。



## 本地 Maven 约定

本机 Maven 采用「配置跟着安装走」的方式：

- 全局配置：`D:\apache-maven-3.8.1\conf\settings.xml`（原默认文件已备份为 `settings.xml.original.bak`）
- 本地仓库：`D:\maven-repository`（不再使用 `C:\Users\<user>\.m2`）
- 远程镜像：阿里云 `public` / `spring` / `google`，default profile 固定 JDK 17 与 UTF-8
- `JAVA_HOME`、`MAVEN_HOME`、`PATH` 均为用户级环境变量，新开终端生效

IDEA 中把 `Maven home` 指向 `D:\apache-maven-3.8.1` 即可复用同一份配置与仓库。

## 已验证环境

| 项 | 版本 |
| --- | --- |
| JDK | 17.0.17 |
| Maven | 3.8.1 |
| MySQL | 26.10.0（utf8mb4 / utf8mb4_0900_ai_ci） |
| Spring Boot | 3.3.5 |

已验证路径：Flyway 自动迁移（v1→v5）→ 签名问答命中（FAQ 直出）→ 无签名拒绝 401 → 敏感词拦截 → 新增 FAQ 即时可召回 → 下线后兜底 → 反馈与调用日志落库 → 跨租户查询为空 → **管理端无令牌 401 / 跨租户 403 / 重复问题 409 / 编辑不改发布状态 / 超出 max_qps 返回 429 / 租户禁用后两侧均 403** → **批次 B**：审核流 `DRAFT→PENDING→PUBLISHED`、非法流转 409 `FAQ409S`、发布生成 v1 快照、编辑后下线再发布生成 v2、`diff` 返回字段差异、回滚恢复 v1 内容并置为已发布、分类树/防循环、统计概览（命中率 0.83，Top 未命中问题）、审计日志按动作过滤、CSV 导出、导入 dry-run 与正式导入、`/v3/api-docs` 与 Swagger UI 可访问 → **批次 C**：V5 建 `qa_stat_daily`、聚合任务写入当天统计行（37/29/6/0/2，与明细一致）、概览接口在聚合前后数字不变、无 Redis 时应用正常启动（`store=memory`）、Redis 双实现与聚合幂等由单测覆盖 → **批次 D（本轮）**：秒级/毫秒级时间戳均被接受、5 类客户端错误不再返回 500、聚合覆盖判定改为「活跃日期是否都有聚合行」、聚合任务滚动重算今天+最近 2 天（实测补出 12-01 与 12-02 两行：1/1/0/0/0/100、1/0/1/0/0/120）、`store=Redis` 回退 memory 并告警且开放接口正常 200、`store=redis` 无 StringRedisTemplate 时启动失败 → **批次 E（上一轮）**：2MB 请求体 → 413 `PAYLOAD413`（上限 1MB，鉴权前拦截）、1KB 无签名请求仍 401、被拦截问题落库为 `[已拦截] 长度=15` 而非原文 → **批次 F（本轮）**：签名改为六段（含 method/path），新签名 200、旧五段签名 401、跨端点 401、跨方法 401；traceId 改为雪花 ID（实测 18 位，node 位与 `FAQ_INSTANCE_ID=1` 一致，可从 ID 还原生成时间到秒）；`scripts/qa-demo.ps1` 与管理端接口同步可用 → **批次 G（本轮）**：移除空模块 `faq-platform-importer`；`weight` 越界按 `[0,100]` 边界收敛（创建 `weight=500` 落库为 100），召回排序里权重只做 ≤1% 微调；埋点改为 `qa-event` 线程池异步落库（请求返回后数据最终一致，`jcmd` 可见 `qa-event-1` 线程常驻）；内存索引改为按 faqId 增量更新（改一条 FAQ 后立即提问命中新内容、旧文本不再精确命中，无需重启重建）；`POST /stat/aggregate` 补算 3 天返回 `days=3 rows=3`，跨度 32 天/起止颠倒/未来日期均 400，无令牌 401，补算后明细 71 行 / 聚合 `total=71`、`rejected=3` 三方一致；新增 filter 6、plugin 6、admin 14 个用例。

测试规模：114 个用例（core 25、tenant 4、faq 13、filter 6、plugin 6、statistic 16、admin 14、openapi 27、server 3），`mvn -B test` 全绿。

**错误映射（实测）**：请求体 JSON 非法 400 `PARAM400`、参数取值非法 400、路径不存在 404 `NOTFOUND404`、方法不支持 405 `METHOD405`（带回 `Allow` 头）、未暴露的 actuator 端点 404；只有真正未预期的异常才返回 500 `SYS500`。`X-Timestamp` 秒级与毫秒级均被接受，秒级超窗同样拒绝。

**已知问题**

- Flyway 10.10 会打印 `MySQL 26.10 is newer than this version of Flyway ... latest supported 8.1` 警告，迁移本身执行正常。生产环境建议用 MySQL 8.0 / 8.4 LTS，或等 Flyway 支持 26.x 后升级 `flyway.version`。
- MySQL 26.x 对 `TINYINT(1)` 的显示宽度已弃用，迁移日志有 `Integer display width is deprecated` 警告，不影响使用；`TINYINT(1)` 仍被 Connector/J 映射为布尔。
- MySQL 26.x 把 `GENERATED` 列为保留字，用作列名会报 1064，故聚合表列名为 `generated_count`（与 `faq_item` 保持一致）。
- 多实例相关代码（Redis nonce/限流、索引失效广播、cluster compose）只有单测与静态核对，未在真实 Redis / Docker 上端到端验证。
- 版本快照只记录「发布时」的内容，草稿的编辑不产生版本；回滚会生成一个新版本而不是移动指针。
- 聚合任务每 5 分钟滚动重算「今天 + 最近 `backfill-days` 天」（默认 2），当天的概览接口仍读明细，跨零点后才有聚合收益；历史区间是否走聚合表按「凡是有明细的日期是否都已有聚合行」判定，缺任何一天都整体回退明细（没有问答的日期不参与判定，低频租户同样可用聚合）。任务漏跑或历史数据晚到时，用 `POST /api/v1/tenant/stat/aggregate?from=&to=` 手动补算。
- 问答埋点改为异步写库（线程池 `qaEventListener`，核心 2 / 上限 4 / 队列 2000）：正常停机有 5s 排空，但 `kill -9` 或数据库长时间不可用时队列里未执行的事件会丢（队列满只 `WARN` 丢弃，绝不阻塞问答）。需要「一条都不能丢」的租户应改为 MQ 投递。
- 索引失效广播的消息格式已带 faqId，滚动发布时新旧实例混跑会解析失败——旧实例按整租户失效处理（安全降级，只多一次重建），新实例收到旧格式消息时同样整体失效。建议同版本一起发布。
- `spring.data.redis.lettuce.pool` 未配置：classpath 没有 `commons-pool2`，Lettuce 默认使用共享单连接（Netty 异步复用），普通 QPS 下无需连接池；确有需要时再引入 `commons-pool2` 并显式开启。
- 开放接口请求体上限固定 **1MB**（`CachedBodyRequestWrapper.MAX_BODY_BYTES`），超限在验签之前直接返回 `413 PAYLOAD413`。问答请求远小于该值；如确有更大的批量接口，另开路径而不是放大这个上限。
- 被安全策略拦截的提问（`source=REJECTED`）在 `qa_call_log.question` 中记为 `[已拦截] 长度=N`，不保存原文。因此历史数据中早期那批拦截记录的原文仍存在，如需清理需手工处理；`topMissed` 统计不受影响（只统计兜底问题）。
- 签名协议为六段（`appId\nmethod\npath\ntimestamp\nnonce\nbody`），旧五段签名直接拒绝。当前无第三方接入，未做双签过渡；若日后已有外部调用方，再按 `X-Signature-Version` 之类的头做灰度。
- `traceId` 从 32 位十六进制 UUID 改为 18–19 位十进制雪花 ID（字段类型仍是字符串，契约不变）。若有外部系统按"32 位长度"校验 traceId，需要放宽。雪花节点号由 `FAQ_INSTANCE_ID` 决定，多实例必须配置不同的数字，否则同一毫秒内可能生成重复 ID。

## 配置要点

```yaml
faq:
  mode: lite                     # lite / standard / rag
  admin:                         # 管理端鉴权：令牌绑定租户
    enabled: true
    token-header: X-Admin-Token
    tokens:
      - token: ${FAQ_ADMIN_TOKEN:local-admin-token}   # 生产必须用环境变量覆盖
        tenant-id: 1
        role: TENANT_ADMIN
  pipeline:
    default-threshold: 0.55      # 命中阈值，低于则兜底或走生成
    recall-factor: 3             # 开启 rerank 时召回池放大倍数（topK*factor 召回，重排后截断回 topK）
    steps:
      filter: true
      rerank: false
      generate: false            # 内网默认不调用大模型，FAQ 直出
  plugin:
    memory:
      enabled: true
      min-score: 0.2             # 召回分数下限，低于该值直接丢弃，避免透出无关问题
  filter:
    sensitive:
      words: ["敏感词示例"]
  openapi:
    default-qps: 20              # 租户未取到 max_qps 时的兜底限流
    store: memory                # memory（单实例，进程内）/ redis（多实例共享 nonce 与限流）
                                 # 其它取值（含 Redis 这类大小写不符）回退 memory 并打 WARN；
                                 # 写 redis 但容器没有 StringRedisTemplate 时启动失败
    apps:
      - app-id: demo-app
        app-secret: ${FAQ_DEMO_APP_SECRET:demo-secret-please-change}  # 生产必须覆盖
        tenant-id: 1
  stat:
    aggregation:
      enabled: true              # 每 5 分钟滚动重算今天与最近 backfill-days 天到 qa_stat_daily
      backfill-days: 2           # 回补窗口，跨零点写入/异步落库延迟/历史补录都靠它收敛
  cluster:
    enabled: false               # 多实例时置 true，开启 Redis 索引失效广播
  tenant:
    cache-ttl: 60s               # 租户信息本地缓存时长，停用后最迟这么久生效
  data:
    redis:                       # 仅在 openapi.store=redis 或 cluster.enabled=true 时需要
      host: ${FAQ_REDIS_HOST:localhost}
      port: ${FAQ_REDIS_PORT:6379}
      timeout: 2s
```

关键环境变量：`FAQ_DB_URL`、`FAQ_DB_USER`、`FAQ_DB_PASSWORD`、`FAQ_MODE`、`FAQ_ADMIN_TOKEN`、`FAQ_DEMO_APP_SECRET`、`FAQ_OPENAPI_STORE`、`FAQ_CLUSTER_ENABLED`、`FAQ_TENANT_CACHE_TTL`、`FAQ_STAT_BACKFILL_DAYS`、`FAQ_INSTANCE_ID`、`FAQ_REDIS_HOST`、`FAQ_REDIS_PORT`、`FAQ_REDIS_PASSWORD`、`FAQ_REDIS_HEALTH`。

## 多实例部署

单实例用 `docker/docker-compose-lite.yml`（MySQL + app）。多实例用 `docker/docker-compose-cluster.yml`：MySQL + Redis + app1/app2（同一镜像）+ Nginx 负载均衡。

```bash
cd docker
docker compose -f docker-compose-cluster.yml up -d --build
curl http://localhost:8080/actuator/health
```

三个必须同时满足的条件：

1. `FAQ_OPENAPI_STORE=redis`：nonce 与会话限流改走 Redis（`faq:nonce:*` / `faq:rate:*`），否则两台实例各算各的，重放和超限都能绕过。
2. `FAQ_CLUSTER_ENABLED=true`：FAQ 变更提交后，实例通过 `faq:index:invalidate` 频道广播 `instanceId:tenantId:faqId`，其它实例按 faqId 精确替换/移除这一条；只有缺 faqId 的消息才整体失效。不开启则其它实例最长一个缓存周期内仍命中旧内容。
3. `FAQ_TENANT_CACHE_TTL`：租户信息本地缓存，默认 60s。调低租户停用/禁用的生效延迟，代价是每个实例更多 DB 查询。
4. `FAQ_INSTANCE_ID`：每个实例配不同的值（建议直接给数字，如 `1`、`2`）。它决定雪花 ID 的节点号（0–1023，数字取模、其它字符串取哈希），也是索引广播里判断"这条消息是不是我自己发的"的依据。不配置时回退为 `主机名-PID`，容器里通常也唯一，但节点号不可预测——两个实例哈希撞到同一个节点号，同一毫秒内可能生成重复 ID。

`memory` 模式不需要 Redis，进程内 nonce 与限流在单实例下语义等价；Redis 不可用时限流按拒绝处理（fail-closed），不会因为存储故障放开后端。

## 安全基线

- 管理端：令牌绑定租户，缺失或错误 401，跨租户 403；`faq.admin.enabled=false` 仅供本地调试，启动会打告警。
- 开放接口：HMAC-SHA256 签名（覆盖 appId / method / path / timestamp / nonce / body）+ 时间戳窗口（默认 300s）+ nonce 防重放 + 按租户 `max_qps` 限流（超限 429）。
- 请求体上限 1MB，超限在验签前返回 413，避免超大报文在鉴权前占满堆内存。
- 被安全策略拦截的提问只记录 `[已拦截] 长度=N`，原文不落库。
- 实例内标识（traceId、集群实例标识）统一用雪花 ID（41 位时间戳 + 10 位节点 + 12 位序列，十进制 19 位），不再使用 UUID：可排序、可按时间回溯、不含随机性。
- 租户校验：不存在 / 已禁用 / 已过期一律拒绝；租户信息本地缓存（`faq.tenant.cache-ttl`，默认 60 秒），停用后最迟该时长生效。
- 密钥：`FAQ_ADMIN_TOKEN` 与 `FAQ_DEMO_APP_SECRET` 必须覆盖默认值；应用启动时若检测到默认或过短密钥会打印 WARN。

## Roadmap

1. 平台端：租户 CRUD、配额校验、全局插件管理、审计查询
2. FAQ：审核流状态机、版本快照与回滚、批量导入导出、分类与标签接口
3. 接入：DB 化应用凭据（密钥加密）、WebHook 回调；Redis nonce 与限流、索引失效广播已完成
4. 插件：es-search、ollama/qwen、bge-embedding、rerank，Standard / RAG 两套 compose
5. 交付：Vue3 管理后台、Starter 嵌入模式、演示数据与截图

## License

[Apache License 2.0](LICENSE)。第三方组件与 MySQL Connector/J 的许可注意事项见 [NOTICE](NOTICE)。

## 质量门禁

`.github/workflows/build.yml`：推送到 `main` 与 PR 都执行 `mvn -B verify`（当前 72 个用例），仅推送到 `main` 时额外构建镜像并做 `java -version` 冒烟。测试全部是单元测试，不依赖外部 MySQL / Redis，因此 CI 中没有 service 容器。

覆盖率统计（JaCoCo）尚未接入：需要先统一插件版本并在本地与 CI 同时可复现，避免引入一个本地离线构建跑不了的插件。
