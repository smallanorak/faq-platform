# FAQ Platform

[![build](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml/badge.svg)](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![demo](https://img.shields.io/badge/demo-%E5%9C%A8%E7%BA%BF%E8%AF%95%E7%94%A8-2563eb)](https://www.nohub.site/console/)

**一套自己部署的 FAQ + 智能客服。** 知识库集中维护，命中直接回答，没命中交给模型；带多轮会话、流式输出、网页客服挂件、多租户和套餐计费，可私有化也可托管。默认只依赖 MySQL，2C4G 能跑。

## 在线体验

**先看效果**：[演示账号](https://www.nohub.site/console/) `demo` / `Demo@2026`，只读进入演示租户，不用注册就能提问。
**注册就能用**：手机号 + 短信验证码注册，立刻开通免费档（1,000 次调用 / 50 万 token / 500 条 FAQ / 5 QPS，无试用期）。登录后自己申请接入凭据、导入 FAQ、配模型、看用量和账单，不用装环境，也不用找运营开账号。

- [管理台](https://www.nohub.site/faq/admin/)：平台运营视角，FAQ 治理、租户管理、接入凭据与用量
- [零安装静态演示](https://smallanorak.github.io/faq-platform/)：500 条演示 FAQ 跑在浏览器里，只看召回结果和未命中提示

| 自助门户 · 开通引导 | 接入管理 · 自助凭据 | 用量与账单 |
| --- | --- | --- |
| ![开通引导](docs/assets/console-onboarding.png) | ![接入管理](docs/assets/console-access.png) | ![费用管理](docs/assets/console-billing.png) |

| 管理台 · FAQ 治理 | 未命中待办 | 模型设置 |
| --- | --- | --- |
| ![FAQ 管理](docs/assets/admin-faq.png) | ![未命中待办](docs/assets/admin-todo.png) | ![模型设置](docs/assets/console-model.png) |

它不是给 ERP / OA / 工单系统补一个只能维护、审核、审计的 FAQ 接口。知识、对话和计费共用一套租户体系：企业可以把已有 FAQ 变成智能客服，SaaS 厂商可以按租户对外经营，ISV 可以把问答能力嵌进自己的产品。不按行业分版本，内容不同，代码一套。

> **能力边界**：默认召回为「单字 IDF 余弦 + 字符二元组 Dice」的加权字面相似度，叠加同义问法命中。`mode=FAQ` 只走召回与兜底；`mode=BOT/BOTH` 打开生成后，由 `llm-openai` 基于召回候选补位，支持多轮上下文、问题改写与 SSE 流式输出。`rerank-openai` 提供可选重排，`vector-search` 提供可选向量召回，文档导入支持 txt/md 生成草稿问答。运行时能力以 `GET /api/v1/tenant/capabilities` 的返回为准。当前不含人工坐席工作台、全渠道接入、语音客服与完整文档 RAG 编排。

业务形态、能力地图与商业化设计见 [docs/产品定位与业务形态.md](docs/产品定位与业务形态.md)；计费闭环的实现与上线检查见 [docs/计费闭环-实现说明.md](docs/计费闭环-实现说明.md)。

## 线上入口与本地演示

体验用固定演示账号：`demo` / `Demo@2026`，登录后直接进入演示租户，**只读**（不能改密、不能升级、不能删租户）。演示租户预置了定价与准入相关的问答，可以直接提问验证召回效果。

真实注册必须短信验证码，且不再有试用期——注册即免费档。默认配置走 mock 短信通道（只写日志、不发请求），此时**注册场景会被直接拒绝**并提示「短信通道未配置」；只有当 `FAQ_CONSOLE_SMS_MOCK_ENABLED=false` 且后台配好至少一条短信通道后，注册才真正开放。本机联调若要跑通注册链路，可临时开 `faq.console.log-sms-code=true`（mock 且回显验证码时允许注册，验证码仍会校验）。新用户按「开通引导」四步（选择接入模式 → 创建接入凭据 → 准备 FAQ 内容 → 标记开通完成）走完，就能发出第一个签名请求。

线上环境的四套入口：

| 入口 | 地址 | 给谁用 |
| --- | --- | --- |
| 自助门户 | `https://www.nohub.site/console/` | 租户自己：注册、开通、建凭据、导 FAQ、看用量账单 |
| 管理台 | `https://www.nohub.site/faq/admin/` | 平台运营：FAQ 治理、租户管理、接入凭据、管理令牌 |
| 开放接口 | `https://www.nohub.site/openapi/v1/qa/ask` | 外部系统：AppKey + HMAC 签名调用 |
| Agent 兼容接口 | `https://www.nohub.site/v1` | Dify / LangChain / OpenAI SDK：`Bearer sk-faq-<appId>.<secret>` |

有 Docker 时不用装 JDK，镜像已在 GHCR，本地不编译：

```bash
git clone https://github.com/smallanorak/faq-platform.git
cd faq-platform
docker compose -f docker/docker-compose-ghcr.yml up -d
```

约 40 秒后打开 `http://localhost:8080/`（根路径会跳到演示页）。

不想 clone 源码：到 [Releases](https://github.com/smallanorak/faq-platform/releases/latest) 下载最新版 `faq-platform-quickstart-<版本>.zip`，解压后 `sh start.sh`（Windows 用 `start.cmd`），包里已有 jar、启动脚本与 500 条演示 FAQ；具体版本号以 Release 标题为准。

没有 Docker，用本机 JDK 17：

```bash
./scripts/demo-up.sh                                            # Linux / macOS
powershell -ExecutionPolicy Bypass -File scripts/demo-up.ps1    # Windows
```

脚本按需构建、启动服务并打开演示页。在页面上输入问题即可走完整链路（签名、限流、召回、组装答案、提交反馈），不需要 Postman，也不需要手算 HMAC。签名在浏览器里用 WebCrypto 计算，仅用于本地演示。

![demo](docs/assets/demo.gif)

想部署一个公网可访问的演示站（一台 2C4G，含 500 条演示 FAQ 自动导入），见 [docs/部署在线演示.md](docs/部署在线演示.md)。

## 为什么是平台，而不是一个问答接口

- **一套内核，两种形态。** 同一套 FAQ 治理和调度，既能只做可控的 FAQ 问答，也能加上模型做智能客服；租户可以在 `FAQ / BOT / BOTH` 三种模式之间切换。
- **不绑定行业。** 制造、零售、电商、教育、企业服务、政务都用同一套租户、知识、对话和计费，差别只在知识内容和运营配置。
- **问答和收费在一套系统里。** 租户、套餐、订阅、计量、余额、账单、在线支付、退款、催缴、渠道对账都自带，不用再接一套计费系统。
- **三种部署边界。** 私有化解决数据不出域，托管 SaaS 解决不用自己装，ISV 嵌入解决把能力装进别人的产品。

## 三种交付方式

| 形态 | 交付方式 | 适用对象 | 计费方式 |
| --- | --- | --- | --- |
| 私有化 AI 问答 / 客服平台 | 单租户或少量租户私有部署，接入官网、App、内部系统或业务中台 | 中大型企业、政企、数据敏感行业 | license / 项目制，可关闭在线支付 |
| 托管多租户 AI 应用 SaaS | 平台统一运维，租户自助注册、订阅、充值、出账 | 中小企业、行业客户、区域服务商 | 套餐 + 超额按量，支持余额、账单与在线支付 |
| ISV 嵌入式 AI 能力 | ISV 在自己的产品里集成，按客户开租户、发凭据 | SaaS 厂商、行业软件商、系统集成商 | 按租户批发 / 分成，平台侧统一出账 |

三种方式共用同一套 FAQ 治理、对话调度、租户隔离和计费；差别只在部署位置、支付通道和运营方式，不用维护三套代码。

## 适合谁

**适合**

- 任何行业已有几十到几千条 FAQ、帮助中心或客服话术，想升级成可对话、可追溯的 AI 客服
- 想把 AI 问答 / 智能客服嵌进官网、App、商城、内部系统或自有 SaaS，而不是跳到第三方客服页
- 需要审核、版本、审计、租户配额这类治理能力，而不是只拿到一个模型接口
- 想把 AI 能力对外经营：按套餐收费、按调用 / token 计量、出账、在线支付、退款、催缴，不希望再拼一套计费系统
- SaaS 厂商或 ISV 想给多个客户提供同一套问答与客服能力，要求租户隔离、独立凭据、独立额度与独立账单
- 需要私有化、数据不出域，且希望默认依赖尽量少、2C4G 能先跑起来

**不适合**

- 要从零做文档 RAG：仓库只支持 txt/md 导入辅助生成 FAQ 草稿，不做 PDF / Word 深度解析与文档级问答编排；`embedding`（平台级向量服务接口）未接入主链路，语义召回只面向已有 FAQ 做向量匹配
- 需要成品人工坐席工作台、全渠道接入、语音客服或工单流转：本项目只做文本问答和智能客服，没有坐席端
- 主要诉求是让大模型自由回答开放问题：默认策略是 FAQ 命中直出、生成只做补位；没有知识来源的开放式生成不在产品目标内

以上三类需求选 Dify、RAGFlow、FastGPT 或商业客服 SaaS 更合适。本项目只做“FAQ + 智能客服”这一件事，同时自带收费能力；不做通用 RAG 编排，也不做人工坐席工作台。

## FAQ + 智能客服怎么在同一个平台里成立

| 租户模式 | 回答行为 | 典型场景 |
| --- | --- | --- |
| `FAQ` | 只走召回、阈值裁决与兜底，不调用生成 | 制度、流程、产品参数等要求答案稳定可控的场景 |
| `BOT` | FAQ 命中直出；未命中走 LLM 生成（需启用 `llm-openai` 与 generate），支持多轮上下文、问题改写与闲聊 | 面向终端用户的售前 / 售后智能客服 |
| `BOTH` | 同一接口保留 FAQ 命中，同时允许生成补位与多轮对话 | 既有知识库，又要覆盖长尾问题的客服入口 |

智能客服链路不是另起一套系统：租户切到 `BOT/BOTH` 后，`AnswerPipeline` 仍先做 FAQ 召回，命中就返回可审核的标准答案；未命中才把召回候选、系统提示词和会话历史交给 `llm-openai`。前端可直接使用随服务托管的 `faq-widget.js` 悬浮挂件，通过同源签名代理接入，避免把 `appSecret` 暴露在浏览器里。完整示例见 [`examples/widget-proxy`](examples/widget-proxy/README.md)。

这样做的结果是：常见问题用 FAQ 控成本、控准确性；长尾问题用模型补覆盖率；两类回答都进入同一套计量、额度、账单与审计，不会出现“客服一套账、FAQ 一套账”。

## 三种角色的第一小时

### 后端集成方

1. 起服务：`docker compose -f docker/docker-compose-ghcr.yml up -d`，或 `./scripts/demo-up.sh`
2. 拿接入凭据，两条路任选：
   - **租户自助**（线上默认）：门户 → 开通引导 → 接入管理 → 申请凭据，`appId` 与 `secret` 当场只回显一次，之后列表只显示 `v1:cipher` 掩码；同一页可轮换密钥、配 IP 白名单、停用/删除，单租户上限 3 条
   - **平台代发**：管理台「接入凭据」页，或 `POST /api/v1/platform/app`（头 `X-Platform-Token`）；配置文件里的内置 `demo-app` 走 `faq.openapi.apps`，不占自助额度
3. 按 [接入指南](docs/接入指南-外部系统.md) 签名调用 `POST /openapi/v1/qa/ask`，或直接引 [`sdk/faq-client`](sdk/faq-client)
4. 接 Agent 框架（Dify / Coze / LangChain / OpenAI SDK）：`FAQ_OPENAI_COMPAT_ENABLED=true` 后，把 `base_url` 指向 `http://<host>:8082/v1`，`api_key` 填 `sk-faq-<appId>.<secret>`，模型名随意（实际模型按租户配置）；支持 `/v1/chat/completions`（含 `stream`）与 `/v1/models`，多轮用扩展字段 `faq_session_id` 维持，`tools` 一期返回 400

### 运营 / 客服主管

1. 打开 `http://localhost:8080/admin/`，填入管理令牌
2. 「FAQ 管理」新建或导入条目；「未命中待办」处理答不上的问题，可找相似、并入同义问法
3. 「统计」看命中率与未命中趋势，按周清空待办

### 平台方 / ISV

1. 「租户管理」创建租户并设置配额，「管理令牌」为每个租户签发独立令牌
2. 「接入凭据」为每个租户的每个业务系统签发一对 AppKey
3. 在门户配置套餐、订阅与支付通道；平台端查看收入、欠费、退款与渠道对账差异
4. 租户可自助充值、订阅、支付账单、下载账单/流水 CSV；到期、逾期与支付失败会生成站内通知

## 差异化

| 维度 | 常见开源方案 | 商业客服 SaaS | FAQ Platform |
| --- | --- | --- | --- |
| 定位 | RAG 应用编排 / 单点 FAQ 页面 / 通用聊天机器人 | 人工坐席与全渠道客服 | 自己部署的 FAQ + 智能客服 |
| 产品形态 | 只有问答或只有编排 | 以坐席工作台为中心 | 同一内核支持 FAQ 直答、智能客服、嵌入式挂件与开放 API，按租户切模式 |
| 行业适配 | 通用或垂直绑定 | 按行业方案交付 | 不绑定行业；知识、话术、模型、套餐按租户配置 |
| 商业化 | 通常另接计费、订单或人工记账 | 以厂商订阅为主，计费与租户由厂商掌握 | 套餐 / 订阅 / 计量 / 余额 / 账单 / 在线支付 / 退款 / 催缴 / 渠道对账内建 |
| 租户 | 单租户或弱隔离 | 厂商多租户，客户通常不掌握租户运营 | 数据 / 配置 / 索引 / 配额 / 计费隔离，可自己开租户、卖套餐 |
| FAQ 治理 | 只有问题 + 答案 | 知识库依附于坐席产品 | 标准问题 + 同义问法 + 版本快照 + 发布闸门 + 有效期 + 负反馈闭环 |
| 对话能力 | 强在 RAG 编排或聊天 | 强在人工协同与渠道 | FAQ 直出 + LLM 补位 + 多轮 + 流式 + 闲聊 + 网页挂件 |
| 部署 | 依赖较多 | SaaS 为主，私有化弱 | 默认只要 MySQL；ES / 向量库 / LLM 按插件叠加，支持私有化与 K8s |
| 接入 | HTTP / SDK | 厂商渠道与坐席端 | AppKey + HMAC + 防重放 + 限流；管理端、平台端、门户端三套身份隔离 |

优势集中在四点：**一套产品**（知识、对话、租户、计费都在同一套系统里，不是四个半成品）、**FAQ 和智能客服都能用**（答案稳定的走 FAQ，没收录的交给模型）、**不绑行业**（租户级配置加插件，不写死 ERP/OA）、**成本可控**（FAQ 优先、只依赖 MySQL、SPI 可插拔）。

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

| 模块 | 说明 | 状态 |
| --- | --- | --- |
| `faq-platform-core` | SPI、DTO、租户上下文、错误码、Pipeline、统一返回体与全局异常 | 内置 |
| `faq-platform-tenant` | 租户请求头过滤器、隔离策略（行级） | 内置 |
| `faq-platform-faq` | FAQ 增删改查、状态流转、同义问法、变更事件 | 内置 |
| `faq-platform-filter` | 敏感词过滤插件 | 内置（包含匹配，词库大时换 DFA） |
| `faq-platform-plugin/memory-search` | 内存召回（单字 IDF 余弦 + 字符二元组 Dice 加权） | 内置 |
| `faq-platform-plugin/es-search` | Elasticsearch 召回（REST 直连，索引按租户拆分，ES 不可用自动回退内存） | 内置，默认关闭 |
| `faq-platform-plugin/vector-search` | 语义召回（OpenAI 兼容 embedding + 内存向量索引，服务不可用自动回退） | 内置，默认关闭 |
| `faq-platform-statistic` | 调用日志、反馈落库、日聚合、审计查询 | 内置 |
| `faq-platform-admin` | 租户端 FAQ 管理接口、能力查询、导入导出 | 内置（含中文 OpenAPI 注解） |
| `faq-platform-openapi` | 签名校验、问答 / 反馈接口、接入凭据签发与加密 | 内置 |
| `faq-platform-account` | 门户账号、注册登录、开通引导与计费门户接口 | 内置 |
| `faq-platform-billing` | 套餐订阅、计量、余额账单、支付网关、退款、催缴与渠道对账 | 内置 |
| `faq-platform-server` | 装配、配置、Flyway 迁移、actuator | 内置 |
| `faq-platform-plugin/llm-openai` | 生成（OpenAI 兼容协议，SSE 流式，失败降级兜底） | 内置，默认关闭 |
| `faq-platform-plugin/rerank-openai` | 重排（OpenAI 兼容 embedding 余弦相似度） | 内置，默认关闭 |

## 运行模式与能力

**实例能力由「装配了哪些插件」与「pipeline 步骤开关」共同决定**，运行时以 `GET /api/v1/tenant/capabilities` 的返回为准。

| 能力 | 来源 | 状态 |
| --- | --- | --- |
| 召回（recall） | `SearchPlugin` 实现，内置 `memory`，可选 `es`、`vector` | 可用 |
| 内容过滤（filters） | `FilterPlugin` 实现，内置 `sensitive-word` | 可用（`pipeline.steps.filter`） |
| 统计（statistics） | 调用日志、反馈落库、日聚合 | 可用 |
| 向量化（embedding） | `EmbeddingPlugin` 实现 | 接口已定义，Pipeline 未使用（`embedding=false`）；语义召回由 `vector-search` 插件自持 embedding |
| 重排（rerank） | `RerankPlugin` 实现，可选 `rerank-openai`（OpenAI 兼容 embedding 余弦） | 默认关闭 `rerank=false`；开启需同时设 `faq.plugin.rerank.openai.enabled=true` 与 `faq.pipeline.steps.rerank=true` |
| 生成（generate） | `LlmPlugin` 实现，内置 `llm-openai`（OpenAI 兼容协议） | 插件已装配，默认关闭；打开后 `generate=true` |
| 流式（streaming） | `LlmPlugin.streaming()` + `/qa/ask/stream` | 生成开启且插件支持增量时 `streaming=true` |
| 多轮（sessionId） | `SessionTurnStore`，内置 JDBC 实现（`qa_session_turn`） | 默认注入历史 3 轮，`session-history-turns=0` 关闭 |
| 多轮改写（query rewrite） | `QueryRewritePlugin` 实现，可选 `llm-openai` | 有历史且装配插件时改写，失败沿用原问题 |
| 闲聊（chitchat） | `ChitchatPlugin` 实现，内置 JDBC 实现（`faq_chitchat`） | 默认启用，召回未命中时在兜底前尝试匹配 |
| 关联问题（related） | `FaqQueryService.relatedOf` + `faq_related`，管理端 `GET/PUT /faq/{id}/related` | 可用，整体替换并校验同租户存在 |
| 文档导入（document import） | `POST /api/v1/tenant/faq/import-document`，支持 txt/md | 生成 DRAFT 草稿走审核发布；装配 LLM 时提炼问答对，无 LLM 退化为段落直出 |
| 条目有效期（effective window） | `faq_item.effective_from / effective_to` | 未生效或已失效的已发布条目不进入召回索引 |

启动后可通过能力接口确认运行时配置：

```bash
curl http://localhost:8080/api/v1/tenant/capabilities -H "X-Admin-Token: local-admin-token"
# {"recall":true,"filters":true,"rerank":false,"generate":false,"streaming":false,"embedding":false,
#  "statistics":true,"plugins":["sensitive-word","llm-openai(disabled)","memory"],
#  "steps":{"filter":true,"rerank":false,"generate":false},"buildVersion":"<当前版本>"}
```

插件清单中带 `(disabled)` 后缀表示已装配但被步骤开关关闭。

## 快速开始

> 六条路径（裸机 jar / Linux systemd / Docker 单容器 / Compose 单机与多实例 / K8s）各自依赖什么、什么条件下选、常见问题，集中在 [deploy/README.md](deploy/README.md)。下面是最常用的四条。

### 1. Docker（推荐）

```bash
cd docker
docker compose -f docker-compose-lite.yml up -d --build
```

首次启动会执行 Flyway 建表（v1→v15）。种子数据只有一个默认租户（`code=default`，名称「默认租户」）与 3 条 FAQ，**不含任何应用凭据**；开放接口的 appId/appSecret 来自 `faq.openapi.apps` 配置，默认值只用于本地开发（见「安全基线」）。

### 2. 本地 Maven

```bash
# 需要 JDK17、Maven 3.8+、本地 MySQL 8.0（库名 faq_platform）
mvn -pl faq-platform-server -am clean package -DskipTests
java -jar faq-platform-server/target/faq-platform-server.jar
```

健康检查：`curl http://127.0.0.1:8081/actuator/health`（Actuator 独立管理端口，业务端口 8080 不再暴露 `/actuator/*`）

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

服务起来后打开 `http://localhost:8080/swagger-ui.html`，Swagger UI 三个分组共 72 条路径 / 92 个操作；全量 `/v3/api-docs`（含门户）为 115 条路径 / 143 个操作：

| 分组 | 路径前缀 | 鉴权 | 说明 |
|---|---|---|---|
| `admin-租户管理`（12 个标签） | `/api/v1/tenant/**` | `X-Admin-Token` | FAQ、分类、统计、反馈、审计、能力、常用语、WebHook、排障，48 条 |
| `platform-平台治理` | `/api/v1/platform/**` | `X-Platform-Token` | 租户治理、接入凭据签发、令牌管理、套餐规则、短信通道、跨租户审计/用量/排障/内容查看 |
| `openapi-外部接入`（1 个标签） | `/openapi/**` | 四个签名头 | 给第三方系统的问答与反馈，3 条 |

用法：点右上角 **Authorize**，按分组填对应令牌（本地默认 `local-admin-token` / `local-platform-token`），之后该组所有接口自动带上请求头；页面刷新不丢。每个请求会显示服务端耗时。

使用限制：

- 开放接口的 `X-Signature` 是 HMAC 签名，无法在页面上手工计算，**联调请用 `scripts/qa-demo.ps1` 或 `docs/接入指南-外部系统.md` 中的三语言示例**。
- 文档地址随 `springdoc.api-docs.enabled` 开关控制，生产环境建议关掉。

对应的 OpenAPI 规范文件：`/v3/api-docs/{admin-租户管理|platform-平台治理|openapi-外部接入}`，可直接喂给 `openapi-typescript` 或各类 SDK 生成器。

界面选型的完整对比（Swagger / 轻量单页 / 完整后台，含工作量拆解）见 `docs/前端方案-A-B-C.md`。

## 管理台页面（Vue 3 + Vite 前端工程）

源码在 `web/admin`，构建产物随 jar 一起发布；运行时不需要 node，浏览器直接打开：

```
http://localhost:8080/admin/
```

线上环境的入口是 `https://www.nohub.site/faq/admin/`（nginx 把 `/faq/` 反代到业务端口，管理口另起在 8085 仅供健康检查）。

**产物基址**：仓库里提交的 `static/admin` 按 `/faq/admin/` 基址构建（CI 会逐字节比对，`ADMIN_BASE=/faq/admin/`）。因此 jar 单独起在 8080 时，页面能打开但资源指向 `/faq/admin/assets/*`，没有 nginx 剥前缀会 404——本地联调请用 `npm run dev`，或临时 `npm run build:only` 生成 `/admin/` 基址的产物。线上不需要额外处理，`/faq/` 落到的就是带前缀的那份。

**部署注意**：`/admin/` 与 `/console/` 都必须反代到同一个后端端口（当前 8082），前端产物打在 jar 的 `static/admin`、`static/console` 里，改完前端只要重新发布 jar 即生效。若把 `/console/` 配成指向一份静态目录副本（`alias /var/www/...`），门户会一直停在副本上，改了代码也看不到新版——这是排查过的真实坑。

开发时在 `web/admin` 执行 `npm install && npm run dev`，生产构建 `npm run build` 输出到 `faq-platform-server/src/main/resources/static/admin`。`/admin.html` 只保留 302 兼容跳转，不再提供单文件静态页。

> 不打算对外提供这个页面时，设 `FAQ_ADMIN_UI_ENABLED=false` 重启即可，`/admin/*` 直接 404，接口与 Swagger 不受影响。

管理台用**账号密码登录**：页面只要账号和密码，登录成功后服务端签发一枚绑定租户的管理端令牌，只存在本标签页 sessionStorage，使用者全程不接触令牌原文。

| 配置项 | 环境变量 | 默认 | 说明 |
|---|---|---|---|
| 账号 | `FAQ_ADMIN_LOGIN_USERNAME` | `admin` | 登录用户名 |
| 密码 | `FAQ_ADMIN_LOGIN_PASSWORD` | 空 | **留空即关闭该入口**，不会出现空密码可登录 |
| 绑定租户 | `FAQ_ADMIN_LOGIN_TENANT_ID` | `1` | 登录后签发令牌绑定的租户 |
| 角色 | `FAQ_ADMIN_LOGIN_ROLE` | `TENANT_ADMIN` | 另有 `READONLY` |
| 平台治理令牌 | `FAQ_ADMIN_LOGIN_PLATFORM_TOKEN` | 空 | 可选，填了才解锁平台治理菜单 |

接口：`POST /api/v1/admin/auth/login`（`{username,password}` → `token`）、`POST /api/v1/admin/auth/logout`、`GET /api/v1/admin/auth/me`。同一账号只保留一个有效会话，重新登录会让旧会话失效；签发的令牌与手工创建的令牌同表同机制，轮换、审计、多实例缓存失效都复用原有实现。

平台治理菜单（接入凭据、管理令牌、租户管理、租户用量）仍只认 `X-Platform-Token`：想让这个账号看到，把现成的平台令牌填进 `FAQ_ADMIN_LOGIN_PLATFORM_TOKEN`，登录时会一并下发，页面上依然不用手填。

页面能力：

- **FAQ 管理**：状态 / 关键词 / 分类 / 标签四种条件组合筛选分页（关键词由服务端匹配问题与答案，标签下拉带使用次数）、新建/编辑（问题、答案、类型、分类、标签、同义词、权重、创建即发布）、按状态给可用的流转按钮（提交审核 / 发布 / 驳回 / 下线）、版本历史查看与回滚、勾选后批量提交审核 / 发布 / 下线 / 打标签 / 删除（逐条独立事务，部分成功会列出每条失败原因）、CSV 导出、CSV / TXT 导入（先校验再落库，错误行定位到行号；TXT 每行一条 `问题|答案`，不写标签）
- **常用语**：按 13 个场景维护固定话术（开场白 / 兜底 / 转人工 / 结束语，加服务时间、订单进度、发货物流、退款退货、发票开具、账号登录、价格优惠、投诉安抚、排队提示九个快捷话术），可停用、编辑、软删；同一场景最多一条启用，**兜底**那条会直接用于「没命中 FAQ」时的回答，不必改配置文件
- **接入凭据**：列表区分 DB / CONFIG 来源、签发（密钥自动生成、**只明文显示这一次**、可复制，可设应用级 QPS 与到期时间）、启停、轮换密钥、配额/到期调整、删除（仅 DB 行）、失效缓存；**签发时必须至少填一条 IP 白名单**（CIDR 或单个 IP，单个 IP 自动补 `/32`、`/128`），默认强制拦截、可切仅观察，创建后仍可随时改；网络访问模式（关闭 / 观察 / 强制拦截）可**在平台端直接编辑** CIDR 白名单——给新租户签发凭据时顺手配好，租户侧不用再摸一遍；也能应急强制关闭（保留 CIDR 规则）
- **管理令牌**：在线签发只读/管理令牌（明文只显示一次）、轮换、停用、删除；给客户开只读账号不用再停一次服务
- **租户用量**：按租户看窗口内调用量、命中率、生成次数、兜底与拦截次数、平均耗时、FAQ 存量与两列 token 合计；一次 `GET /api/v1/platform/usage?days=N` 拿全
- **生成设置**：编辑当前租户的系统提示词（1000 字以内），留空保存恢复服务端默认值；未接入配置存储的 Lite 部署只读并提示原因
- **键盘可达性**：页签是 `role="tab"` + `aria-selected`，弹窗是 `role="dialog" aria-modal`（打开即聚焦、Tab 在框内循环、Esc 关闭、关闭后焦点还原），提示条带 `aria-live`

功能边界：

- **关键词走子串匹配**：`keyword` 同时匹配问题与答案，用 `LIKE '%x%'`，用不上索引，适合单租户千级 FAQ；上万级要换全文索引或搜索引擎插件。用户输入里的 `%`、`_` 按字面处理（转义符用 `!`，避免反斜杠在 MySQL 与 H2 语义不一致）。
- **导入支持选文件或粘贴**：弹窗里可以直接选 `.csv` / `.txt`（前端读成文本后走同一个 `text/plain` 接口，不额外引入上传接口），也可以粘贴，格式按扩展名或弹窗里的「解析格式」切换；导出的 CSV 可以直接贴回去。模板与解析器同源，从「下载模板」起手不会格式对不上。
- **只有一个账号**：登录配置里就是一组账号密码，没做多用户与角色互斥；要只读视角就另建一枚 `READONLY` 管理令牌，或把 `FAQ_ADMIN_LOGIN_ROLE` 设成 `READONLY`。
- **页面本身不鉴权**：`/faq/admin/` 是公开静态前端，谁都能打开登录页，但没有账号密码换不到令牌，也就调不通任何接口。不想让它对外时设 `FAQ_ADMIN_UI_ENABLED=false`，该路径直接返回 404，也可以放在内网或网关后面。

### 界面规范

管理台的样式只有一份来源，改页面前先看这里：

- **设计 token**：字号、间距、圆角、阴影、主色与语义色都在 `web/admin/src/tokens.css`，页面里不写 hex 与小数 px。`npm run lint:css`（stylelint）会拦 `color-no-hex` 和 `font-size: 12.5px` 这类写法，已串进 `npm run verify`
- **表格密度**：正文 14px、行高约 45px、单元格上下 padding 6px，比默认主题一屏多出约 50% 的行；行内操作统一包 `.row-actions`，间距靠 `column-gap` 而不是 `el-button + el-button` 的 margin
- **表格高度**：表头固定在卡片内，高度由 `useTableFill` 按「可视区剩余空间 − 分页条实测高度」算出并向下取整到整行，不再按页面写死 `calc(100vh - Npx)`；带 KPI 卡片、出现批量操作条时自动重算
- **断点**：1280 以下侧栏自动收起为 64px 短标签导航（FAQ / 话术 / 待办 / 同义 / 敏感 / 模型 / 回调 / 统计 / 审计，悬停给全名），手动收放后不被自动逻辑覆盖；1100 以下 KPI 卡片转两列；768 以下侧栏改抽屉，其余列表取消固定列改横向滚动，分页只留总数与页码
- **窄屏弹窗**：编辑弹窗的宽度是组件 inline style，统一用 `max-width: calc(100vw - 24px)` 兜在视口内，抽屉限制 `100vw`；768 以下弹窗贴顶、内容区自己滚，页脚按钮始终留在屏幕里。不改各页写死的 720/760/860，新页面也不会踩坑
- **手机端卡片**：768 以下 FAQ、话术、未命中待办、负反馈、审计五类列表由表格切成卡片（`.mobile-cards / .mobile-card*` 一组通用类），一条记录一张卡，结论和操作都在首屏，不再靠横向滚动找列。判断用 `useMediaQuery('(max-width: 768px)')`，与 CSS 断点同一口径
- **控件规格**：按钮、输入框、下拉统一 34px 高、6px 圆角（卡片仍是 12px）。32px 配 8px 圆角在大字号中文下显笨，控件与容器要拉开一档；Element 侧改的是 `--el-component-size` 与 `--el-border-radius-base` 两个变量，页面里不用逐处覆盖
- **字体与层级**：页面标题 20px / 600，卡片标题 14px / 600，表头 13px / 600，正文 14px，元信息 12px；数字（KPI、表格计数、耗时）全部走 `tabular-nums`，等宽后扫行不跳位。中文字体栈带 `PingFang SC / Microsoft YaHei / Noto Sans CJK` 三级兜底
- **背景与分层**：页面底 `#f6f7f9`、卡片白、表头 `#f7f8fa`，卡片靠 1px 边框立起来，投影只留 `0 1px 2px` 一档；卡片里第一行是筛选条时补一条发丝线，避免输入框和表头糊在一起
- **登录页**：左栏深色主视觉（与侧栏同族的深蓝 + 网格 + 径向光），右栏白底表单；900 以下收成顶部深色横幅。深色栏的颜色都走 `--faq-hero-*` token，不在页面里写 hex
- **统计页图表**：图例从 echarts 画布挪到 HTML（`.chart-legend`），与卡片标题同一基线，系列色由 `--faq-chart-1..4` 提供，画布只负责曲线与坐标轴
- **可访问性**：`:focus-visible` 统一焦点环，抽屉与弹窗带 `aria-label`，`prefers-reduced-motion` 下关闭过渡

设计方案与验收记录见 [docs/管理台视觉调整方案-2026-12-13.md](docs/管理台视觉调整方案-2026-12-13.md)，字体与排版取舍见 [docs/UI-字体与排版评审-2026-12-13.md](docs/UI-字体与排版评审-2026-12-13.md)。

四张实拍（1440 宽，默认演示数据，随本轮视觉改造重拍）：

**登录页**：左栏深色主视觉「让知识库自己回答」，右栏账号密码表单；角色以徽标形式跟在顶栏，不用描边标签冒充按钮。

![登录页](docs/assets/admin-login.png)

**FAQ 管理**：状态/关键词/分类/标签四种条件组合，按状态给流转按钮，批量与导入导出都在这一页。

![FAQ 管理](docs/assets/admin-faq.png)

**未命中待办**：按问法字面聚合兜底问题（同义说法不自动合并）。每条可以先点「找相似」看有没有能合并的旧条目：同租户的已发布 FAQ 会按相似度排出来，确认后把这条问法并入它的同义问法，不必新建重复条目；确实没有才点「转草稿」。下面是点了「没用」的负反馈明细。

![未命中待办](docs/assets/admin-todo.png)

**同义问法**：补同义问法的工作台。左侧选「别名少于 1 / 3 / 5 条」（默认 5），右侧选统计窗口（近 7 / 14 / 30 天），列出同义问法偏少、且答案本身没问题的条目；每条下面挂的是真实没命中的问法（按与它的相似度排序，带百分比和「被问 N 次」），勾选后一次提交，只追加不覆盖已有答案。候选按「最近被问」取，只被问过一次的新说法也会出现；同一句话被问多次会合并成一条，已经能答上的说法不会再推荐。

候选仅供参考：相似度 30% 上下的问法往往只是话题相邻，不是同一个问题。采纳前确认问的是同一件事，拿不准就点「去编辑」，或去「未命中待办」看上下文。没有真实漏招的条目不生成候选，页面显示「近期没有相关问法」。

![同义问法](docs/assets/admin-synonym.png)

**敏感词库**：平台内置词条对所有租户生效且只读，租户自建词条可在这里增删改；动作分「打码」与「告警」，对平台词选「白名单」即豁免误伤。顶部四个数字是平台内置、本租户自建、当前生效、词库版本。

![敏感词库](docs/assets/admin-sensitive.png)

手机端（390 宽）：FAQ、话术、待办、负反馈、审计五个列表切成卡片，一条记录一张卡，状态、正文与动作都在一列内读完；分页总数独占一行，页码与翻页排在第二行；新建/编辑弹窗收在视口内，内容超长时在弹窗里滚，底部按钮始终可见。

![手机端 FAQ 卡片](docs/assets/admin-mobile-list.png)

![手机端话术卡片](docs/assets/admin-mobile-phrase.png)

![手机端弹窗](docs/assets/admin-mobile-dialog.png)

## 自助门户（Vue3）

管理台给平台运营用，自助门户给租户自己用：手机号注册即开通 FREE 租户（无试用期），登录后自助建凭据、导 FAQ、配模型、看用量、充值与订阅。线上地址 `https://www.nohub.site/console/`，本地跑起来后是 `http://localhost:8080/console`。

### 新用户注册与开通

注册不需要邀请码，也不需要运营介入，四个字段即可：手机号、短信验证码、口令（可空，空则只能用验证码登录）、租户名称（可空，默认取手机号后四位）。同一 IP 每天最多注册 2 个账号，挡批量小号刷免费额度。

1. 门户「注册」页填手机号，点「获取验证码」。验证码走后台配置的短信通道，多条通道按优先级 failover；通道全部不可用时接口返回 `USR1008`，页面提示「短信通道不可用」而不是无限等待。
2. 「注册并开通」后立即得到一个 FREE 租户（1,000 次调用 / 50 万 token / 500 条 FAQ / 5 QPS），自动登录并跳「开通引导」。
3. 开通引导四步：选择接入模式（FAQ 优先 / 生成优先 / 两者都开）→ 创建接入凭据 → 准备 FAQ 内容（手写或 txt/md 导入）→ 标记开通完成。四步不强制顺序，标记完成后「概览」页才可进入。

![注册](docs/assets/console-register.png)

![登录](docs/assets/console-login.png)

![开通引导](docs/assets/console-onboarding.png)

### 用户配置管理

门户左侧导航就是租户的全部配置面，按「开始 / 接入 / 知识 / 账户」四组收拢：概览、开通引导 / 接入管理、模型设置、敏感词 / FAQ 管理、文档导入 / 用量统计、费用管理、账号设置。桌面是固定侧栏，900 以下换成抽屉。下面几张是接入与运营配置页的实拍。

**接入管理**：自助申请凭据的入口。申请时必填至少一条 IP 白名单（可先选「仅观察」灰度），创建后仍可在「网络访问」里改；列表给出 App ID、名称、密钥掩码、来源（DB / CONFIG）、网络访问模式与最近使用时间，操作列可配网络访问、轮换密钥、停用、删除；单租户上限默认 3 条（`faq.console.max-apps-per-tenant`），配置文件里的 `demo-app` 不占额度。页面下方直接给当前凭据的 curl 签名示例，复制即用。平台管理员可以绕过租户自助这一步：在管理台「接入凭据」里直接编辑同一套 IP 白名单，给新租户签发凭据时顺手配好。

**敏感词**：顶部卡片给出平台词库总量、版本与各类别条数；下方列表用「平台内置 / 本租户自建」切换同一张表，与管理台口径一致。平台内置页只读，可按类别、关键词筛，支持分页与「脱敏显示」，行内「加白名单」把词条带进表单并预置为白名单放行，保存后即对本租户豁免；本租户自建页才出现新增、导入、编辑、启停、删除。

![接入管理](docs/assets/console-access.png)

**申请凭据**：填应用名称和备注即可，不需要审批。

![申请接入凭据](docs/assets/console-access-create.png)

**密钥只显示一次**：创建成功后弹窗给出 `appId` 和 `secret` 明文，各带复制按钮；关掉弹窗后列表只显示 `v1:cipher` 掩码，丢了只能轮换。

![一次性密钥](docs/assets/console-access-secret.png)

**模型设置**：三档可选——平台「保底」通道（默认，最便宜）、平台「稳定」通道（同一模型，token 单价 ×2，只计 token 不计调用次数）、自有模型（全档开放，FREE 最多 1 个 Key，token 只统计不计费）。Key AES-GCM 加密入库、查询只回掩码，可一键「测试连接」并把最近 10 次探测结果（时间、来源、结果、耗时、失败原因）列出来。

![模型设置](docs/assets/console-model.png)

**概览**：今日请求、FAQ 命中率、平均耗时、本月计费调用四张指标卡，每张带一条「较昨日 / 较上月」环比副行（请求数、命中率升为好，耗时降为好，计费只给变化不给好坏）。对比期没有数据时不编百分比，直接写「对比期无数据」。

**用量统计**：今日请求、命中率、生成、拦截四个指标卡，近 7 / 30 / 90 天趋势（历史读日聚合、今天读明细，缺数据补 0 保证曲线连续），支持导出 CSV。

![用量统计](docs/assets/console-usage.png)

**费用管理**：当前套餐、本周期用量、账户余额、账单与流水；订阅按月预付、超额按量，余额可直接支付账单。

![费用管理](docs/assets/console-billing.png)

### 门户界面规范

与管理台共用 `tokens.css`（同一份字号、间距、圆角、阴影与主色），验收按 1440 / 1024 / 390 三档过：

- **布局**：栅格全部带断点（`xs=24` 起），计费概览与 KPI 卡片走等宽网格，1024 下不会掉出孤卡；弹窗与抽屉统一兜 `max-width`，560 以下概览转两列、充值按钮整行。
- **登录页**：≥1024 为左深色主视觉 + 右白底表单（`--faq-hero-*` token），窄屏合成居中卡片，圆角统一 12px。
- **手机端列表**：FAQ、接入凭据、账单、流水、敏感词、未命中 Top 10 在 768 以下由表格切成卡片（`.mobile-cards`），标签、金额与操作同屏可见，不再靠横向滚动；工具栏输入框占满、按钮平分两列。
- **表单校验**：FAQ 新增/编辑、凭据申请、敏感词新增都带 Element Plus `:rules`，空值与长度不合法时在字段下提示，不再把 400 留给后端。
- **可访问性**：全局 `:focus-visible` 焦点环、`prefers-reduced-motion` 降动效；`navigator.clipboard` 不可用（HTTP 环境）时回退 `execCommand` 并给出失败提示。
- **图表**：echarts 走 `echarts/core` 按需引入（1.03MB → 482KB），图例移到卡片头部用 HTML 渲染，颜色取 CSS 变量，画布内不再压坐标区。

### 门户自助接口

门户调的是 `/api/v1/console/**`，用同源 Cookie 会话（`faq_console_session`，默认 7 天），不需要另配 CORS 和 token：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/v1/console/auth/sms/send` | 发验证码，body `{"phone":"13800000000","scene":"REGISTER"}`；`scene` 取 `REGISTER`/`LOGIN`/`RESET`/`BIND`。真实通道发送，多条按优先级 failover，全部不可用返回 `USR1008`（503）。mock 通道下 `REGISTER` 默认直接拒绝，只有同时开 `faq.console.log-sms-code=true` 才放行并回显 `devCode`；同号 60 秒冷却（`USR1005`），同 IP 每小时有上限 |
| POST | `/api/v1/console/auth/register` | 注册并开通，body `{"phone","smsCode","password?","tenantName?"}`；成功即建 FREE 租户并写会话 Cookie；同 IP 每天最多 2 个 |
| POST | `/api/v1/console/auth/login` | 登录，body `{"phone","password"}` 或 `{"phone","smsCode"}` 二选一 |
| POST | `/api/v1/console/auth/reset-password` | 忘记口令：`RESET` 验证码校验后设新口令，同时解除失败锁定、吊销全部会话 |
| GET | `/api/v1/console/auth/me` | 当前登录态与租户信息，门户路由守卫用它决定是否跳登录/开通引导 |
| GET | `/api/v1/console/onboarding` | 开通引导状态（当前步骤、模式、是否已标记完成） |
| PUT | `/api/v1/console/onboarding/mode` | 保存接入模式 `FAQ` / `BOT` / `BOTH` |
| PUT | `/api/v1/console/onboarding/complete` | 标记开通完成，之后才能进「概览」 |
| GET/POST | `/api/v1/console/apps` | 本租户接入凭据列表 / 自助申请，POST 响应含一次性 `secret`，超出上限返回 400 |
| PUT/DELETE | `/api/v1/console/apps/{appId}` | 改名称、启停、删除（配置文件来源的只读） |
| POST | `/api/v1/console/apps/{appId}/rotate` | 轮换密钥，返回新明文，旧密钥立即失效 |
| GET/PUT | `/api/v1/console/apps/{appId}/ip-policy` | 应用级 IP 策略：关闭 / 观察 / 强制拦截 + CIDR 规则表 |

未登录访问以上接口一律 401。自助签发的凭据与平台端 `POST /api/v1/platform/app` 签发的是同一张表，两条通道互不影响：租户自己管理自己那几条，平台侧可以兜底改配额与到期时间。

### 实现与配置

- 技术栈 Vue3 + TypeScript + Vite + Element Plus + Pinia + ECharts，hash 路由，同源 Cookie 会话，不需要 CORS。
- 源码在 `web/console`，改造后重新构建：`cd web/console && npm ci && npm run build`，产物直接写入 `faq-platform-server/src/main/resources/static/console`。
- 本地质量门禁：`npm run verify`（类型检查 + ESLint + Vitest + 构建），E2E 用 `npm run test:e2e`（先构建再跑 Playwright Chromium）；CI 的 `frontend` job 执行同一组检查，并校验构建产物与仓库 `static/console` 一致。
- 本地开发：`npm run dev`，`/api` 由 Vite 代理到 `localhost:8080`，门户页面与后端分开热更新。
- `faq.console.enabled=false` 时门户接口与 `/console` 入口一起 404；管理台与开放接口不受影响。
- 页面覆盖：登录/注册、开通引导、概览、接入管理、FAQ 管理与文档导入、模型设置、敏感词、用量统计、费用管理（套餐/充值/账单/流水）、账号设置。
- 模型设置页：平台默认与自有模型都可「测试连接」；每次探测落 `tenant_model_probe_log`，页面展示最近 10 次的时间、来源、结果、耗时、目标与真实失败原因，接口为 `GET /api/v1/console/model/probes?limit=10`。Key 只存密文，探测记录不含明文。
- 平台默认模型是共享通道：高峰期受供应商并发限制可能出现排队等待、延迟升高或 `429`；对并发敏感的场景建议使用专业版自有模型，走独立配额。测试记录会把 `429` 标成「限流/可能排队」，响应超时标成「可能排队或负载过高」。
- 支付通道：默认只开 `MOCK`（沙箱收银台）与 `MANUAL`（线下对公转账 + 运营核销）。微信/支付宝需要运营先调 `PUT /api/v1/platform/payment-channel` 写好商户号、APIv3 密钥、商户私钥路径、平台证书路径并启用，未配置的通道不会出现在门户可选列表里。密钥只存 AES-GCM 密文，列表只回 `******`；证书只存路径，文件由部署卷挂载。
- 额度闸门：TRAFFIC 余额为 0、TIME 超额且余额为 0、或存在未结清账单时，生成降级为兜底回答，FAQ 召回不受影响；挂起单主动查单与每日对账由 `PaymentMaintenanceJob` 兜底。账单可用余额支付，支持部分支付，未付清前持续拦截，支付后自动恢复。
- 套餐运营：平台管理台「套餐规则」页可调整计费模式、额度、单价（元 / 百万 token）、QPS/FAQ 上限、稳定档开关与倍率；接口为 `GET/POST /api/v1/platform/plan`、`PUT /api/v1/platform/plan/{code}`，编码创建后不可改。已出账单固化生成时的计费模式与金额，不回溯重算；未出账周期按下次月结时的套餐规则计算。当前四档：FREE（0 元）、BASIC（99 元）、PRO（399 元），TRIAL 与 PAYG 已下线。
- 短信通道：`faq.console.sms.mock-enabled=true` 时只写日志、不发请求；生产必须设为 false，并在管理台「短信通道」配至少一条（`GENERIC_HTTP` 或 `ALIYUN`），多条按 priority 排队、一条失败自动切下一条，连续失败 5 次熔断 5 分钟，全部不可用返回 `USR1008`。mock 通道下注册场景默认拒绝，只有同时开 `faq.console.log-sms-code=true`（联调/测试）才放行。`prod` profile 下 mock 直接启动失败。
- 免费与付费档：注册直接进 FREE（1,000 次调用 / 50 万 token / 500 条 FAQ / 5 QPS），无到期时间；超额后拒绝生成，FAQ 召回不受影响。付费套餐到期后先给 3 天宽限，超过后每天 01:45 降 FREE；开启自动续订的订阅在到期前 3 天按余额扣月费。原 PAYG 存量租户当期结束后降 FREE。
- 模型三档：平台保底（默认）、平台稳定（token 单价 ×2）、自有模型（全档开放，FREE 限 1 个 Key，token 只统计不计费）。
- 计费闭环细节（日聚合补算、账单状态机、余额扣款、自动续订、套餐规则接口与配置）见 [`docs/计费闭环-实现说明.md`](docs/计费闭环-实现说明.md)。

## 调用示例

开放接口必须签名，签名串为 `appId\nmethod\npath\ntimestamp\nnonce\nbody`（六段，换行分隔），HMAC-SHA256 后转小写十六进制，放在 `X-Signature` 头。

- `method`：HTTP 方法，大写，如 `POST`
- `path`：请求路径，如 `/openapi/v1/qa/ask`；**不含查询串，不做尾部斜杠归一化**（`/x` 与 `/x/` 是两个不同的签名）
- `body`：原始请求体字节的 UTF-8 文本；GET 等无请求体时为空串

method 与 path 参与签名，是为了让一个签名只能用于签发时的那个端点。只签 body 时，空 body 的请求可以把 A 端点的签名原样发到 B 端点；nonce 只保证不重复，不保证不跨端点。

`X-Timestamp` 支持 **秒（10 位）或毫秒（13 位）** Unix 时间戳，两种都可以，推荐毫秒；服务端统一按毫秒与服务器时间比对，默认容差 300 秒。签名串里使用的是**发送时的原始字符串**，不做单位换算。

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

**`sdk/faq-client`（推荐，JDK 17 + Jackson）**：独立的 Maven 工程，有坐标、有 DTO、有单测：

```bash
cd sdk\faq-client
mvn -o install
```

```xml
<dependency>
  <groupId>com.faqplatform</groupId>
  <artifactId>faq-client</artifactId>
  <version>0.6.0</version>
</dependency>
```

`version` 跟随发版，以 [Releases](https://github.com/smallanorak/faq-platform/releases/latest) 的最新 tag 为准。

```java
try (FaqClient c = FaqClient.builder()
        .baseUrl("http://localhost:8080").appId(APP_ID).appSecret(SECRET).build()) {
    AskResult r = c.ask("怎么重置密码");
    c.feedback(r.traceId(), null, true, "答案有帮助");
}
```

**`examples/java-signature`（零依赖，单文件可跑）**：教学版，只用 JDK 自带 `HttpClient` 与 `javax.crypto`，正则解析响应，适合先读懂签名契约再决定要不要引依赖：

```bat
cd examples\java-signature
run.cmd "怎么重置密码"
```

两者签名算法、重试策略、错误封装完全一致。哪些错误该重试、重试时 nonce 必须换而幂等键不能换、`AUTH401` 这些真实返回码，写在 `examples/java-signature/README.md`；SDK 的构建与 Maven Central 发布流程写在 `sdk/faq-client/README.md`。

> SDK 尚未发布到 Central，现在只能 `mvn install` 到本地仓库或私有 Nexus。

## 语义召回、生成、多轮与流式（可选）

语义召回与生成插件默认都不参与回答：不开时行为与纯 FAQ 字面召回完全一致，开关逐项独立，可单独回退。

### 打开语义召回

```bash
# 启用 vector-search 插件（默认关闭，未配 embedding 服务时不产生外部请求）
export FAQ_VECTOR_ENABLED=true
export FAQ_VECTOR_BASE_URL=https://api.openai.com/v1   # OpenAI 兼容 /embeddings，写到版本段即可
export FAQ_VECTOR_API_KEY=sk-xxx
export FAQ_VECTOR_MODEL=text-embedding-3-small
```

`vector-search` 与 `llm-openai` 一样只依赖 JDK HttpClient，不引厂商 SDK；OpenAI / DeepSeek / Qwen / 豆包 / 本地 bge 只改 `base-url` 与 `model`。开启后 `vector`（order=1）优先于 `es`(5) 与 `memory`(10)，embedding 服务不可用时由 Pipeline 自动回落到下一个召回插件。向量余弦阈值默认 0.6，可用 `FAQ_VECTOR_MIN_SCORE` 调整。

### 打开生成

```bash
# 启用插件（默认关闭，未配密钥时不产生外部请求）
export FAQ_LLM_ENABLED=true
export FAQ_LLM_BASE_URL=https://api.deepseek.com/v1   # 写到版本段即可
export FAQ_LLM_API_KEY=sk-xxx
export FAQ_LLM_MODEL=deepseek-chat
# 打开 pipeline 的生成步骤（yml 里默认 false）
export FAQ_PIPELINE_STEPS_GENERATE=true
```

> `FAQ_PIPELINE_STEPS_GENERATE` 在 `application.yml` 里已绑到 `faq.pipeline.steps.generate`，环境变量与启动参数 `--faq.pipeline.steps.generate=true` 都可生效。

`llm-openai` 走 OpenAI 兼容协议，DeepSeek / Qwen / 豆包 / 本地 vLLM 只改 `base-url` 与 `model`。提示词不放插件里：系统提示词由 `faq.plugin.llm.openai.system-prompt` 提供，召回候选作为「参考资料」注入，`max-context-items` 与 `max-context-chars` 控制注入量。

### 远程服务器出站检查

平台默认模型和租户自有模型都由**应用进程所在服务器**发起请求，控制台里的「测试连接」也是同一出口。只测 ping 或 TCP 不够：网关可能 443 可连，但 HTTP 层返回 503，请求并没到模型后端。

在部署机上直接跑仓库自带脚本：

```bash
FAQ_LLM_BASE_URL=https://apihub.agnes-ai.com/v1 \
FAQ_LLM_API_KEY=sk-xxx \
FAQ_LLM_MODEL=agnes-2.5-flash \
bash scripts/check-model-egress.sh
```

脚本依次检查 DNS、TCP、TLS + `POST /chat/completions`，并打印 HTTP 状态、`server` 头和响应体：

| 结果 | 含义 |
| --- | --- |
| HTTP 2xx | 出站通，模型真实返回；控制台测试连接也应通过 |
| HTTP 401/403 | 网络通，Key、套餐或 IP 白名单被拒 |
| HTTP 404 | 网络通，`base-url` 少了 `/v1` 或模型名不存在 |
| HTTP 429 | 网络通，供应商限流，降低并发或排队重试 |
| HTTP 503 + `server: envoy` 或 `upstream connect error` | 请求被服务器出站网关/代理拦下，或供应商上游不可达；不是 Key 问题 |
| HTTP 000 | 没拿到响应，按 curl 错误查 DNS、TLS、连接超时 |

远程服务器必须放行 `base-url` 对应域名的 HTTPS 出站（通常 443）；使用 `apihub.agnes-ai.com` 时放行该域名，模型名按供应商文档填写（当前为 `agnes-2.5-flash`）。安全组、公司代理、云厂商出站策略任一层拦截，控制台都会显示失败原因。

### 出站代理（可选）

如果网关域名在服务器出口被 DNS 污染或 SNI 阻断（`apihub.agnes-ai.com` 就是这种情况：TCP 通、TLS 一发 ClientHello 就被 RST），不用改代码，给 faq-platform 这一个进程加 HTTP 代理即可：

```bash
# 先用任意 Clash/mihomo 内核在本机起一个 mixed-port 7890，只监听 127.0.0.1
sudo mkdir -p /etc/systemd/system/faq-platform.service.d
sudo tee /etc/systemd/system/faq-platform.service.d/proxy.conf >/dev/null <<'EOF'
[Service]
Environment="JAVA_TOOL_OPTIONS=-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7890 -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7890 -Dhttp.nonProxyHosts=localhost|127.0.0.1|10.0.0.4"
EOF
sudo systemctl daemon-reload && sudo systemctl restart faq-platform
```

代理走 `CONNECT host:443`，域名交给代理端解析，所以同时绕开 DNS 投毒与 SNI 阻断，`/etc/hosts` 改不改都没用。JDBC 不经过 HTTP 代理，数据库连接不受影响。验证：`curl -x http://127.0.0.1:7890 https://apihub.agnes-ai.com/v1/models` 返回 `401`（缺 Key）或 `200`（带 Key）即表示出站打通。

### 多网关自动切换

单个网关被墙、限流或临时故障时，生成不该整段降级成兜底话术。`llm-openai` 支持「主用 + 备用」按顺序尝试：

```bash
# 主用
export FAQ_LLM_BASE_URL=https://apihub.agnes-ai.com/v1
export FAQ_LLM_API_KEY=sk-xxx
export FAQ_LLM_MODEL=agnes-3.0-flash
# 备用（按需配，最多两条；base-url 留空自动跳过，api-key/model 留空继承主用）
export FAQ_LLM_FALLBACK_1_BASE_URL=https://api.deepseek.com/v1
export FAQ_LLM_FALLBACK_1_API_KEY=sk-yyy
export FAQ_LLM_FALLBACK_1_MODEL=deepseek-chat
```

切换规则：

- **会切**：连接失败、建连/读超时、`401/403/404/408/425/429`、`5xx`、响应读取出错
- **不切**：`400/413/422` 这类请求本身非法，换网关没意义，直接失败
- **不切**：已经向调用方输出过内容（流式已发 delta），避免两个网关各写半段
- **租户自有模型不回落**：走租户自己的 `base-url`，失败就失败，不会偷偷用平台网关（口径与计费一致）
- 全部失败时异常信息为 `所有模型网关均不可用：primary@host=...; fallback#1@host=...`，日志里 `role` 字段标明本次是哪个网关

### 提示词与计量

提示词分两级：`faq.plugin.llm.openai.system-prompt` 是全局默认值，租户需要自己的口径时用管理端接口覆盖，存 `tenant.llm_system_prompt`。

```bash
# 读取当前租户的提示词（systemPrompt 为 null 表示未配置）
curl -H "X-Admin-Token: $TOKEN" http://localhost:8080/api/v1/tenant/llm-settings

# 设置；传空串或 null 表示清除，回落全局默认
curl -X PUT http://localhost:8080/api/v1/tenant/llm-settings \
  -H "X-Admin-Token: $TOKEN" -H "Content-Type: application/json" \
  -d '{"systemPrompt":"你是某某公司的内部助手，称呼用户为同事，回答不超过 100 字。"}'
```

保存后本机立即生效，多实例最迟一个缓存周期（`faq.tenant.cache-ttl`，默认 60s）。读取失败只记日志，生成照常进行，使用全局默认。

计量写在 `qa_call_log`：`prompt_tokens` / `completion_tokens` 由插件从流末尾的 `usage` 解析，非生成请求为 NULL。`GET /api/v1/tenant/call-log/{traceId}` 一并返回这两个字段，按租户汇总后可接计费。个别兼容实现不认 `stream_options` 时把 `FAQ_LLM_REPORT_USAGE` 设为 false，代价是没有用量。

每日 token 配额：`tenant.daily_token_limit`（0 表示不限），生成前按当日已用 token 校验，额度用完本次按兜底返回，答案末尾标注「今日生成额度已用完」，不返回错误码。平台端「租户管理」设置额度，管理台「生成设置」页可看当日余量，接口为 `GET /api/v1/tenant/llm-usage`。

### 选择策略

`faq.pipeline.answer-strategy` 决定什么时候走模型：

| 策略 | 高分命中（≥ 阈值） | 有候选但分数不足 | 零候选 |
| --- | --- | --- | --- |
| `faq-first`（默认） | FAQ 直出 | 模型基于候选改写 | 兜底，不生成 |
| `hybrid` | FAQ 直出 | 模型改写 | 模型直接回答 |
| `llm-first` | 模型回答（FAQ 仅作参考） | 模型回答 | 模型回答 |

`faq-first` 是默认值：没有参考资料的生成等于让模型自由发挥，与「答案可追溯到人工审核内容」的定位冲突。要做客服场景再切 `hybrid`。

### 多轮

请求带上 `sessionId`，服务端把最近 `session-history-turns`（默认 3）轮的问答按 user/assistant 成对拼进提示词；不传或传空按单轮处理。历史存在 `qa_session_turn`（V16），按租户 + sessionId 隔离，写入失败只记日志，不影响本次回答。

历史只进提示词，不参与召回：追问「那退款呢」时字面召回仍会失配，这类指代需要先把问题补全，或接入语义召回插件（`vector-search`）。

```bash
curl -X POST http://localhost:8080/openapi/v1/qa/ask \
  -H "X-App-Id: $APP" -H "X-Timestamp: $TS" -H "X-Nonce: $NONCE" -H "X-Signature: $SIG" \
  -H "Content-Type: application/json" \
  -d '{"question":"那退款呢","sessionId":"user-42-session-7"}'
```

### 流式

`POST /openapi/v1/qa/ask/stream` 返回 `text/event-stream`，签名规则与 `/qa/ask` 相同（签名串第三段为 `/openapi/v1/qa/ask/stream`），响应不签名。事件顺序：

```
event: start   data: {"traceId":"..."}
event: delta   data: {"text":"..."}        # 可多次
event: done    data: {"source":"GENERATED","answer":"...","hits":[...],"costMs":1234,"suggestion":null}
event: error   data: {"message":"..."}     # 出错时代替 done
```

FAQ 直出与兜底没有增量，只有一个 `delta` 带整段答案，接入方按「收到的 delta 数」决定渲染方式即可。流式接口不支持 `Idempotency-Key`：响应无法回放，重试请用普通问答接口。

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
| GET | `/api/v1/tenant/faq/synonym-gaps?maxSynonyms=3&limit=20&days=30` | 同义问法缺口：已发布且别名少于 `maxSynonyms` 的 FAQ，每条附最多 3 个来自真实未命中问句的候选（`question`/`score`/`asks`），有候选的排前面 |
| POST | `/api/v1/tenant/faq/{id}/synonyms` | 追加同义问法，body `{"synonyms":["云打印怎么配置"]}`；只追加不覆盖，与标准问题重复的跳过，单条 FAQ 上限 20 条、单条 200 字，返回 `{added,total}` |

状态机：`DRAFT → PENDING/PUBLISHED`、`PENDING → PUBLISHED/DRAFT`、`PUBLISHED → OFFLINE`、`OFFLINE → PENDING/PUBLISHED`；其余流转返回 `409 FAQ409S`。

**流转留痕**：`submit` 写 `submitted_by`（令牌 `name`，与审计 `operator` 同口径）与 `submitted_at`，`publish` 写 `published_by` 与 `published_at`；`GET /faq/{id}` 把这四个字段一并返回（V15 加的列），管理台编辑弹窗直接显示「提交人 … | 发布人 …」。

> 文档里叫「审核四态」，实现上是一道**发布闸门**，不做双人复核：状态机不校验提交人与发布人是否不同，同一个 `TENANT_ADMIN` 令牌可以把 `DRAFT → PENDING → PUBLISHED` 连续走完，留痕里两个名字是同一个。双人复核需要先有账号和角色，目前库里只有令牌；只加一个「提交人 ≠ 发布人」的判断条件，同一个令牌照样能绕过。因此这里只如实记录「谁提交、谁发布」，同一人全程操作在界面上可见。

**幂等**：目标状态与当前状态相同时直接返回成功（HTTP 200），不写版本、不发变更事件、不重复审计。前端重复点击「发布」不会产生 v2/v3 空快照。

**批量语义**：批量的每个 id 各走一次独立的 `FaqService` 调用，拥有各自的事务、审计与索引事件。第 3 条因状态机不合法失败时，前 2 条已经真实生效，不会整体回滚。响应是部分成功语义：`{"total":6,"succeeded":5,"failed":[{"id":9,"message":"不允许从 DRAFT 流转到 OFFLINE"}]}`，HTTP 仍是 200。`ids` 会去重保序，空数组、非法状态、单标签含英文逗号（与分隔符冲突）均返回 400。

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
| GET | `/api/v1/tenant/capabilities` | 能力矩阵：召回/过滤/重排/生成/流式/嵌入/统计 + 已装配插件 + 步骤开关 + 构建版本。`embedding` 现在恒为 `false`：`EmbeddingPlugin` 已注册进 `PluginRegistry` 并被披露，但没接入主链路，向量召回仍由 `SearchPlugin` 自持 |
| GET | `/api/v1/tenant/llm-settings` | 当前租户的系统提示词；`available=false` 表示部署没有配置存储 |
| PUT | `/api/v1/tenant/llm-settings` | 设置或清除系统提示词（上限 1000 字），保存后本机立即生效 |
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
| GET | `/api/v1/tenant/faq/import-template` | 下载 FAQ 导入模板 `.csv`：表头 + `#` 注释说明，原样导入得 0 行 |
| GET | `/api/v1/tenant/phrase/import-template` | 下载话术导入模板 `.csv`：`scene,title,content,sortNo,enabled,remark` |
| POST | `/api/v1/tenant/phrase/import?dryRun=true` | 导入话术 CSV，`Content-Type: text/plain`；按 `scene + title` 判重 |
| GET | `/api/v1/console/sensitive-words/import-template?format=csv` | 敏感词模板，`format=csv` 三列、`format=txt` 每行一词 |
| POST | `/api/v1/tenant/faq/import?dryRun=true` | 导入 CSV，`Content-Type: text/plain`；默认 dry-run |

```bash
# 导入预览（不落库）
curl -X POST "http://localhost:8080/api/v1/tenant/faq/import?dryRun=true" \
  -H "X-Admin-Token: local-admin-token" -H "Content-Type: text/plain; charset=utf-8" \
  --data-binary "@faq.csv"
```

CSV 表头固定为 `question,answer,answerType,tags,synonyms,weight,status`；`tags`/`synonyms` 用 `|` 分隔，已存在的问题按内容更新（不改状态），单行失败不影响其他行，错误按行号返回。以 `#` 开头的行与空行会被跳过，所以模板里的填写说明不会变成数据。

**三类导入模板**：FAQ、话术、敏感词的模板都由服务端生成、与服务端解析器同源，均为带 UTF-8 BOM 的 `.csv`（敏感词另有一份每行一词的 `.txt`）。模板正文只含表头与 `#` 注释，直接下载再原样上传得到 0 条，不会凭空写入示例数据；导出 CSV 时对以 `= + - @` 开头的单元格加单引号前缀，挡住 Excel 公式注入。

**话术导入**：列 `scene,title,content,sortNo,enabled,remark`，`title` 与 `content` 必填（标题是判重键，为空的行直接判错不导入），同场景同标题按更新处理；同一场景只能有一条启用，与已有启用记录冲突的行按停用导入并在 `warnings` 里逐条说明，不整批失败。单次上限 2000 行，`dryRun` 不落库。

导入语义：

1. **逐行独立事务**：每行单独提交，中途失败不影响已成功的行，导入报告的成功行数即库中实际行数。查重在导入前批量预取该租户的问题指纹，写入仍经 `FaqService`，保留审计、事件与索引刷新。
2. **写入前配额预检**：先计算「本批新增条数 + 现有条数」是否超过 `max_faq`，超限在第一行落库前返回 `TENANT429`，不产生部分数据。
3. **`dryRun` 默认 true**：只解析与校验，不写库；要实际导入需显式传 `?dryRun=false`。

导入收尾会写一条 `FAQ_IMPORT` 审计（成功/失败行数），逐行操作本身不再单独刷审计，避免 5000 行把审计表写爆。

> `PUT /faq/{id}` 是**全量覆盖**：未传的 `tags` / `synonyms` 会被清空，只改答案时请把原有字段一并带上。

**审计动作**（31 个，由 `AuditAction` 枚举驱动，写与查共用同一份定义）：

`FAQ_CREATE`、`FAQ_CREATE_PUBLISHED`、`FAQ_UPDATE`、`FAQ_PUBLISH`、`FAQ_OFFLINE`、`FAQ_SUBMIT`、`FAQ_REJECT`、`FAQ_ROLLBACK`、`FAQ_DELETE`、`FAQ_IMPORT`、`FAQ_BATCH_STATUS`、`FAQ_BATCH_TAG`、`FAQ_TAG_UPDATE`、`CATEGORY_CREATE`、`CATEGORY_UPDATE`、`CATEGORY_DELETE`、`APP_CREATE`、`APP_UPDATE`、`APP_DELETE`、`TOKEN_CREATE`、`TOKEN_UPDATE`、`TOKEN_DELETE`、`WEBHOOK_CREATE`、`WEBHOOK_UPDATE`、`WEBHOOK_DELETE`、`WEBHOOK_RETRY`、`PHRASE_CREATE`、`PHRASE_UPDATE`、`PHRASE_DELETE`、`PHRASE_TEMPLATE_APPLY`、`PLATFORM_VIEW_FAQ`

`PLATFORM_VIEW_FAQ` 在平台端调用 `/api/v1/platform/tenant/{tenantId}/faq` 时写入，平台端读取租户内容同样留痕。

### WebHook 回调

业务系统订阅后由平台推送变更，无需轮询。投递机制有三条约束：

1. **不在业务事务里发 HTTP**。事件先按订阅落 `webhook_delivery` 的 `PENDING` 行，业务事务提交后 `WebhookDeliveryJob` 再扫表投递（每 15s 一轮、单轮 20 条）。下游挂了、慢了、超时了都拖不住审核和提问，事件也不会因为事务回滚而误发（`@TransactionalEventListener(AFTER_COMMIT)`）。
2. **重试是有上限的退避**。失败后 `attempts+1`，按 30s / 2m / 10m / 1h / 6h 退避，累计 5 次仍失败置 `FAILED` 并留 `lastError`。`PENDING` 表示还在队列里，不是丢了。
3. **签名可离线复算**。`X-FAQ-Signature: sha256=<hex>`，签名串是 `timestamp + "." + body` 的 HMAC-SHA256（小写 hex），密钥就是订阅时的 `secret`。时间戳进了签名，对方校验时可以顺带做 5 分钟重放窗口。

订阅的事件值：`faq.created`、`faq.updated`、`faq.published`、`faq.offline`、`faq.deleted`、`feedback.negative`、`feedback.positive`；写 `feedback` 等于收两类反馈，写 `*` 等于全收。请求体是统一包络：

```json
{"event":"faq.published","tenantId":1,"occurredAt":"2026-12-03T15:16:56.139Z",
 "data":{"faqId":44,"changeType":"PUBLISHED"}}
```

`data` 按事件不同：FAQ 类是 `{faqId, changeType}`，反馈类是 `{traceId, appId, faqId, useful, remark}`。`X-FAQ-Delivery` 是投递记录 ID，重试时不变，对方可以据此做幂等。

失败记录不必等退避走完、也不必手工改库：管理台「WebHook」→「投递记录」里对非 `SUCCESS` 的行点「重投 / 立即重试」，或直接调 `POST /{id}/deliveries/{deliveryId}/retry`。重投仅把记录重置为待投递，HTTP 由下一轮扫描执行，管理端请求不等待下游响应。注意重投复用原 `X-FAQ-Delivery`，所以对方按这个头做过幂等的话，重投会被识别为同一条事件而不是新事件。

```bash
# 先建订阅，再点一次测试，确认网络与签名都对
curl -X POST http://localhost:8080/api/v1/tenant/webhook \
  -H "X-Admin-Token: local-admin-token" -H "Content-Type: application/json" \
  -d '{"url":"https://example.com/faq-hook","secret":"webhook-secret-0123456789","events":"faq.published,feedback"}'
curl -X POST http://localhost:8080/api/v1/tenant/webhook/1/test -H "X-Admin-Token: local-admin-token"
```

> `faq.webhook.enabled=false` 时订阅接口照旧可用，但事件只入队不投递，本地和压测环境用它把外呼关掉。订阅的 `secret` 自 V10 起与接入凭据共用同一把主密钥做 AES-256-GCM 加密入库（`v1:` 前缀，列扩到 `VARCHAR(512)`）；主密钥 `FAQ_APP_SECRET_KEY` 没配时只能明文存并在启动日志里告警，密文损坏则投递直接失败而不是拿乱码去签名。管理台「WebHook」页能完成订阅的增删改、测试投递、投递记录查看与失败记录一键重投。
>
> 主密钥轮换走灰度：新密钥配到 `faq.openapi.secret-key`，旧密钥临时配到 `faq.openapi.secret-key-previous`。解密先试当前密钥，失败才回落旧密钥；**加密永远用当前密钥**。因此启动日志打出「已启用上一把主密钥（灰度解密）」后，老密文照常可用，逐个 `PUT` 轮换掉订阅密钥与接入凭据，再把 `secret-key-previous` 去掉即可收尾。接入凭据与 WebHook 共用这一对配置。

### 常用语（场景话术）

未命中 FAQ 时的兜底话术按租户维护，可在管理台「常用语」页签直接编辑，修改后立即生效，无需重启。配置项 `faq.pipeline.fallback-answer` 作为库中取不到话术时的回落值。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/tenant/phrase` | 列表（不含已删），按排序号返回 |
| POST | `/api/v1/tenant/phrase` | 新建，body `{"scene":"FALLBACK","title":"默认兜底","content":"没找到相关答案，已为你转人工","sortNo":0,"enabled":true,"remark":""}` |
| PUT | `/api/v1/tenant/phrase/{id}` | 全量更新 |
| PUT | `/api/v1/tenant/phrase/{id}/enabled?enabled=false` | 启停 |
| DELETE | `/api/v1/tenant/phrase/{id}` | 软删 |
| GET | `/api/v1/tenant/phrase/templates` | 通用模板预览（13 个场景各一条，不落库） |
| POST | `/api/v1/tenant/phrase/templates/apply` | 一键套用模板 |
| GET | `/api/v1/tenant/phrase/import-template` | 下载导入模板 `.csv`（表头 + `#` 注释，原样导入得 0 条） |
| POST | `/api/v1/tenant/phrase/import?dryRun=true` | 导入 CSV，按 `scene + title` 判重，`title` 为空的行判错跳过 |

**通用模板**：13 个场景各有一条中性文案（不绑定行业、不写死联系方式），管理台「套用通用模板」先弹窗预览再落库，落库后就是普通的可改记录。套用规则：**该场景没有任何未删除记录时才创建**。已有记录（包括停用或被修改过的）一律跳过，重复执行不会产生重复数据。返回 `{"created":12,"skippedScenes":["FALLBACK"]}`。

模板仅在该场景为空时写入记录，开通租户时不会自动插入话术，需要管理员主动套用一次。

话术也可以批量导入：管理台「常用语」工具栏的「导入 CSV」先下载模板（`scene,title,content,sortNo,enabled,remark`），选文件或粘贴后提交。判重键是 `scene + title`，命中则更新内容/排序/启停/备注，未命中则新建；`title` 为空的行按校验错误逐行返回、不导入。导入时若该场景已有一条启用记录，本条要求启用的会降级为停用导入并在 `warnings` 里说明，不会整批失败。单次上限 2000 行，`dryRun` 只统计不写库，正式导入写一条 `PHRASE_IMPORT` 汇总审计。

场景枚举 13 个，分两类。引擎消费的四个：`GREETING`（开场白）、`FALLBACK`（兜底）、`TRANSFER_HUMAN`（转人工）、`CLOSING`（结束语）；客服快捷话术九个：`SERVICE_HOURS`（服务时间）、`ORDER_STATUS`（订单进度）、`SHIPPING`（发货物流）、`REFUND`（退款退货）、`INVOICE`（发票开具）、`ACCOUNT`（账号登录）、`PRICE`（价格优惠）、`COMPLAINT`（投诉安抚）、`BUSY`（排队提示）。这 13 个场景里**只有 `FALLBACK` 目前被问答链路消费**：没命中 FAQ 时 `AnswerPipeline` 先取本租户启用的兜底话术，取不到才回落 `faq.pipeline.fallback-answer`；取话术本身抛异常也只记一条 warn 后回落，不会把"查不到话术"变成"问答失败"。其余十二个场景是给外部渠道（H5 客服、企微、坐席台）取文案用的数据，本平台的问答接口不会将这些场景拼入答案，开放接口也不提供。

**同一租户同一场景最多一条启用**，由业务层校验，数据库不设唯一索引。再启用一条会返回 400，提示先停用已启用的话术。

兜底话术按租户做 **30 秒 TTL 缓存**，写操作会清除本租户缓存。多实例部署时其他实例最多滞后一个 TTL；需要即时一致可接入 Redis 广播，或调小 `TenantPhraseService.DEFAULT_CACHE_TTL_MS`（设为 0 表示不使用缓存）。

### 平台基础敏感词库

开箱即用的词表分三层生效：**平台模板（`tenant_id = 0`）∪ 租户自定义词 − 租户白名单（`action = ALLOW`）**。模板升级只换模板行，租户不需要复制或合并，查询时并集自动生效。

当前模板 `default / v2`（V37 建 v1、V40 升级到 v2），共 200 余条，按处置口径分四组：

| 类别 | 覆盖 | 动作 | 为什么这个动作 |
| --- | --- | --- | --- |
| `ILLEGAL` | 赌博、洗钱、发票类违法、违禁品、金融黑产与诈骗话术、网络攻击与账号黑产 | BLOCK | 法律与监管红线，答不答都是风险 |
| `PORN` / `VIOLENCE` | 色情低俗、暴力与自伤、恐怖 | BLOCK | 同上；自伤类不做二次刺激，也不给方法 |
| `ABUSE` | 人身威胁（弄死你、杀你全家、人肉你） | BLOCK | 与辱骂区别处理：威胁要拦，辱骂只打码 |
| `INSULT` | 常见粗口整词 | MASK | 打码保留语义，坐席仍能看懂用户在骂什么 |
| `AD` | 站外导流（加微信、扫码进群、刷好评）BLOCK；广告法极限词（全网最低、销量第一）WARN | BLOCK / WARN | 极限词多是用户正常比价，先只告警看误杀率 |
| `PRIVACY` | 身份证照片、护照号、验证码相关提问 | WARN | 提示泄露风险，但不拦正常业务问答 |

刻意不收的两类：**涉政词条**不内置（属地合规要求不同，由部署方在管理台导入）；**业务通用词**（发票、返利、代收款、验证码）不入 ILLEGAL，否则「销售返利怎么记账」会被一并挡掉。

敏感词导入提供两份模板：CSV（`word,category,action`，适合连类别与动作一起批量维护）和 TXT（每行一词，按默认类别与动作入库）。门户「敏感词」页的导入弹窗可直接下载，`GET /api/v1/console/sensitive-words/import-template?format=csv|txt`。导入接口仍是 JSON `{filename,content,preview}`，`preview=true` 只解析不落库。

词表挡不住真实号码，所以另有 **PII 打码**（`faq.filter.sensitive.pii-mask`，默认开）：手机号留前三后四、身份证留前六后四、银行卡留前四后四、邮箱留首字符与域名、座机保留区号与后四位。打码发生在过滤阶段，命中后的文本会替换掉原始问题继续进检索与模型，日志只记打码处数、不记原文；`qa_session_turn` 与 `qa_call_log` 落库的问题也都是打码后的文本。银行卡只认过 Luhn 校验的 16–19 位数字——业务单号通常过不了校验，避免把「SO2026…」打成 `****`。

## 平台端接口（跨租户治理）

平台端使用**独立令牌** `X-Platform-Token`（配置 `faq.platform.tokens`），与租户令牌互不通用：用 `X-Admin-Token` 打 `/api/v1/platform/**` 返回 401，用平台令牌打 `/api/v1/tenant/**` 同样 401。平台令牌不绑定租户，治理本身需要跨租户。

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

防呆：**不允许停用或吊销最后一个启用中的 `TENANT_ADMIN`**（400 明确提示），避免把管理台锁死；`READONLY` 令牌不参与该判断。恢复方式是用同名令牌重新创建：启动时 `seed()` 会重建该行并写入新的摘要。

**跨租户用量视图**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/usage?days=7` | 按租户聚合窗口内调用量：`total/faqHits/fallbacks/generated/rejected/promptTokens/completionTokens/hitRate/avgCostMs` + `faqCount`（`faq_item` 未删存量）。数据直查 `qa_call_log`，含当天，不依赖日聚合任务 |

`hitRate` 的分母剔除了 `rejected`（被过滤器拦截的请求不该算"没答上"），所以 `faqHits + fallbacks + rejected` 才是 `total`。

**接入应用凭据**（外部系统调用 `/openapi/**` 的 appId 与密钥）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/app` | 数据库应用 + 配置文件应用合并列表，密钥一律掩码（密文行显示 `v1:cipher`），带 `maxQps` 与 `expiresAt` |
| POST | `/api/v1/platform/app` | 签发，body `{"appId":"crm-portal","tenantId":2,"name":"CRM 门户","secret":"<≥16位>","enabled":true,"maxQps":30,"expiresAt":"2027-01-01T00:00:00Z","ipPolicyMode":"ENFORCE","ipRules":[{"cidr":"203.0.113.0/24","remark":"办公出口"}]}`；`maxQps` / `expiresAt` / `ipPolicyMode` 可省略（模式默认 ENFORCE），**`ipRules` 必填**且至少一条启用未过期；密钥 AES-256-GCM 加密入库，响应只回掩码 |
| PUT | `/api/v1/platform/app/{appId}` | 改租户/名称/启停、调 `maxQps`（0 取消应用级覆盖）、设 `expiresAt`（`clearExpiresAt=true` 清成永不过期），或传 `secret` 轮换（旧密钥立即失效）；`appId` 不可改 |
| DELETE | `/api/v1/platform/app/{appId}` | 软删，历史调用日志仍可按 appId 追溯 |
| POST | `/api/v1/platform/app/{appId}/invalidate` | 手动失效本实例凭据缓存 |

**跨租户审计检索**

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/audit?tenantId=1&action=FAQ_PUBLISH&operator=local-admin&from=2026-12-01&to=2026-12-03&page=1&size=20` | 全部租户的审计流水。`tenantId` 省略即全部租户（租户侧同名接口缺租户号时返回空页，不会越权）；`action` 必须是枚举值，非法 400；`operator` 子串匹配；`from`/`to` 是日期闭区间（`to` 含当天 23:59:59），起止颠倒 400；平台级操作（开通租户、签发凭据）的 `tenantId` 为 `null` |

**跨租户排障（按 traceId 反查）**

按 traceId 可查询单次调用明细，用于定位具体一次问答的执行情况：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/call-log/{traceId}` | 跨租户取一条调用明细，响应带 `tenantId`：`question`（提问原文）、`source`、`topScore`、`hitFaqId`/`hitFaqQuestion`、`costMs`、`createdAt`，以及该次调用**最新一条**反馈的 `useful`/`remark`。查不到 404 |

> 这条通道能看到租户的提问原文，是平台侧最敏感的只读能力，靠平台令牌保管与网络边界控制。租户侧对应接口 `GET /api/v1/tenant/call-log/{traceId}` 有租户隔离，越界 404。

**平台只读查看租户内容**

平台端可只读查看指定租户的 FAQ 内容，用于核对具体条目：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/platform/tenant/{tenantId}/faq?page=1&size=20&status=PUBLISHED&keyword=密码` | 该租户的 FAQ 分页，参数与租户侧列表一致；不需要该租户的任何令牌 |
| GET | `/api/v1/platform/tenant/{tenantId}/faq/{id}` | 单条详情，含 `submittedBy/submittedAt/publishedBy/publishedAt` 留痕 |

权限边界：

1. **只读**。相关接口不提供写操作，平台端不能修改租户内容。
2. **不代租户操作**。不签发临时租户令牌，响应中带 `tenantId`；审计里的 `operator` 记录平台令牌的 `name`。
3. **留痕**。每次查询写入一条 `PLATFORM_VIEW_FAQ` 审计（列表记 `faq:*` 与查询条件，详情记 `faq:{id}`）。


```bash
curl -X POST http://localhost:8080/api/v1/platform/app \
  -H "X-Platform-Token: local-platform-token" -H "Content-Type: application/json" \
  -d '{"appId":"crm-portal","tenantId":1,"name":"CRM 门户","secret":"crm-portal-secret-2026","maxQps":30,"ipPolicyMode":"ENFORCE","ipRules":[{"cidr":"203.0.113.0/24","remark":"办公出口"}]}'
```

`ipRules` 是必填项：至少一条启用且未过期的 CIDR（单个 IP 可以不写前缀，服务端按 `/32`、`/128` 归一化），缺失时直接 400，不会建出一个没有白名单的凭据；建好后仍可通过 `PUT /api/v1/platform/app/{appId}/ip-policy` 或租户门户「网络访问」修改。

凭据解析规则：**表优先、配置文件兜底**。表中存在的 appId 以表为准（停用状态不会被配置文件覆盖），表中查不到才读 `faq.openapi.apps`。命中结果缓存 `faq.openapi.credential-cache-ttl`（默认 60s），停用/轮换的最长生效延迟就是这个值，平台端写操作会立即失效本实例缓存。

**配额与到期**：限流配额优先级是「应用 `max_qps` → 租户 `max_qps` → `faq.openapi.default-qps`」，应用级为 0 表示不覆盖；响应头 `X-RateLimit-Limit` 回显实际生效的配额。`expires_at` 到期后该 appId 按不可用处理（401，不回落配置文件），缓存条目不会超出过期时间继续生效。

> **外部系统怎么接**：见 [`docs/接入指南-外部系统.md`](docs/接入指南-外部系统.md)（租户归属决策、三种语言的签名示例、错误矩阵、重试与限流、上线检查清单）。

> **平台端令牌与接入凭据是两套东西**：`X-Platform-Token` 只治理平台接口，`appId + appSecret` 只调开放接口。平台令牌泄露不等于外部系统通行证泄露。

```bash
curl http://localhost:8080/api/v1/platform/tenant -H "X-Platform-Token: local-platform-token"
```

> **凭据在线轮换**：`PUT /api/v1/platform/app/{appId}` 传新 `secret` 即完成轮换，旧密钥在下一次缓存过期（或调用 `invalidate` 后）失效。库内密钥以 AES-256-GCM 密文存储。

## 接口契约

OpenAPI 3 文档由 Controller 自动扫描生成，17 个 Controller 全部带中文 `@Tag`、69 个方法全部带 `@Operation(summary)`，接入方可直接参考 Swagger 文档。三种鉴权怎么填见上文「接口文档（Swagger UI）」。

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
| `PLUGIN503` | 503 | 插件不可用 | 保留状态码；没有可用召回插件时按兜底回答，正常流程不会返回 |
| `SYS500` | 500 | 系统异常 | 未预期异常时返回 |



## 构建注意

Windows 上重新打包前**必须先停掉正在运行的服务**：`java -jar` 会持有 `faq-platform-server.jar`，`spring-boot:repackage` 覆盖它时抛 `PluginExecutionException`（Maven 只提示看帮助文档，真正原因被吞掉）。表现为 `mvn test` 一切正常、`package` 在 server 模块失败，且 `target` 下的 jar 还是上一次的时间戳。

打包 `faq-platform-server` 一律带 `-am`（`mvn -pl faq-platform-server -am -DskipTests package`）。只写 `-pl faq-platform-server` 时，其它模块从本机 `~/.m2` 取已安装的旧快照，源码改了也不会进包；表现很隐蔽——前端照常加载，但接口里少字段（例如概览环比字段全缺，页面显示「—」）或刚修的导出防护不生效。`mvn install` 过全量模块才会更新那份快照，日常别依赖它。

## 测试与质量

| 项 | 版本 |
| --- | --- |
| JDK | 17.0.17 |
| Maven | 3.8.1 |
| MySQL | 26.10.0（utf8mb4 / utf8mb4_0900_ai_ci） |
| Spring Boot | 3.3.5 |

自动化测试共 **433 个用例**，`mvn -B clean verify` 全绿；另有 5 个 Testcontainers 集成用例，在既没有 Docker 也没配置外部库的机器上自动跳过。覆盖率按 JaCoCo 聚合口径：**行 80.4%、分支 64.8%**，各模块明细见下文。

覆盖范围按能力划分：

- **问答链路**：签名校验、防重放、限流、内容过滤、召回、阈值裁决、兜底话术、反馈落库
- **FAQ 治理**：审核状态机、版本快照与回滚、批量导入导出、分类树、标签体系、关键词与多维筛选
- **多租户**：从 `information_schema` 自动发现所有含 `tenant_id` 的表，新表未登记即失败；扫描真实 SQL，按 `SELECT/INSERT/UPDATE/DELETE` 校验租户条件；跨租户读写隔离、租户禁用后双侧拒绝、平台端只读查看租户内容
- **接入安全**：AES-GCM 凭据加密、主密钥灰度轮换、凭据过期、幂等键、WebHook 签名与重投
- **可观测**：调用日志按 traceId 反查、审计检索、按日聚合、Prometheus 指标

错误映射：请求体 JSON 非法 400 `PARAM400`、参数取值非法 400、路径不存在 404 `NOTFOUND404`、方法不支持 405 `METHOD405`（响应带 `Allow` 头）、未暴露的 actuator 端点 404；只有未预期异常才返回 500 `SYS500`。`X-Timestamp` 秒级与毫秒级均被接受，秒级同样受时间窗约束。

### 本地端到端自测

单测覆盖不到「登录后按用户路径点一遍」的真实链路。发布前在维护者本机按下面四层过一遍：前端 `npm run verify`、后端受影响模块 `mvn -pl <module> -am test`、端到端接口脚本（真实租户口令登录门户，断言响应字段而不只看 200）、浏览器逐路由遍历 1440 / 390 两个视口。

端到端脚本是维护者本地文件（`.local-*` 已在 `.gitignore` 中），不入库；它的覆盖清单、断言口径和复跑步骤见 [`docs/本地自测记录-2026-12-13.md`](docs/本地自测记录-2026-12-13.md)。最近一次结果：后端 603 个用例、端到端 22 项、11 条路由 × 2 个视口全部通过。

### CI 与覆盖率门禁

`.github/workflows/build.yml`：推送到 `main` 与所有 PR 都执行格式门禁（`-Pqa spotless:check`）与 `mvn -B verify`（全量单元测试 + 基于 Testcontainers 的集成用例，在无 Docker 环境自动跳过；用例数量以 CI 报告为准），并执行前端 `typecheck + lint + Vitest + build + Playwright` 与 K8s preflight。CI 启动 `mysql:8.0` service 容器，集成测试（`com.faqplatform.it`）通过 `FAQ_IT_JDBC_URL` 真实连库；本机既没有 Docker 也未配置该变量时，这些用例自动跳过，不影响只有 JDK 的环境。推送到 `main` 时额外构建镜像、推送到 GHCR 并做 `java -version` 冒烟；其它分支只做本地 compose 冒烟，不推镜像。打 `v*` tag 触发 `release.yml`：先校验 tag 提交在 `main` 上、tag 版本与 `pom.xml` 一致，再执行 `mvn verify` 和格式门禁，最后构建 jar 与 quickstart 包并发布 Release，不再用 `-DskipTests` 跳过测试。

### 分支约定

`main` 是唯一主干，只接受合并。feature 分支从 `main` 拉出，走 PR 合回：

```bash
git checkout -b feat/<topic> main
# ...改完提交...
git push origin feat/<topic>
# 开 PR 到 main，三项 CI 检查通过后合并
```

`develop` 已于 2026-12-09 删除（当时落后 `main` 54 个提交且无独有提交）。GitHub 侧 `main` 已开分支保护：禁止强推、禁止删除，必须通过 PR 且以下检查全绿才可合并——`Build & test (JDK 17)`、`Frontend (typecheck, lint, unit, e2e)`、`Admin frontend (typecheck, lint, build)`，管理员同样受约束。Gitee 镜像侧没有等价规则，合入后由 `git push gitee main` 同步快进。

此外仓库自带 `pre-commit` 钩子，拦截在 `main` 上的直接提交与 rebase，只放行合并提交。每次 clone / 换机器后执行一次：

```bash
git config core.hooksPath scripts/hooks
```

Windows 上钩子必须保持 LF 行尾（`.gitattributes` 已对 `scripts/hooks/*` 固定 `eol=lf`），否则 Git for Windows 会报 `bad interpreter`。

**覆盖率（JaCoCo 0.8.12）**：`mvn verify` 在每个模块产出 `target/site/jacoco`，并由 server 模块合成 `target/site/jacoco-aggregate`。以聚合报告为准：server 的集成测试会调用 faq / openapi / tenant 的类，只看单模块报告会把它们计为未覆盖。

当前基线（2026-12-05，聚合 80.4% 行 / 64.8% 分支）：

| 模块 | 行 | 分支 |
| --- | --- | --- |
| core | 85.2% | 69.1% |
| tenant | 84.6% | 66.0% |
| faq | 75.5% | 59.3% |
| filter | 92.8% | 89.6% |
| memory-search | 90.8% | 76.9% |
| es-search | 68.1% | 51.2% |
| llm-openai | 83.6% | 67.7% |
| statistic | 94.1% | 78.0% |
| admin | 71.2% | 56.6% |
| openapi | 79.8% | 66.9% |
| server（单模块口径，不进聚合） | 62.6% | 33.8% |

门禁绑在 `verify` 上：行 **55%**、分支 **45%**，按当前基线低两个百分点设定，用于防止覆盖率回退。server 模块只包含启动与装配代码，`check` 单独跳过（聚合报告仍包含其数据）。低于阈值时构建失败并打印 `Rule violated`。

覆盖率较低的三个模块是 `es-search`（68.1%，HTTP 失败分支多，用 JDK HttpServer 模拟 ES 只能覆盖主路径）、`admin`（71.2%，Web 层为主）与 `server`（62.6%，几乎全是启动装配、Actuator 配置与安全护栏）。`core.spi` 与 `tenant.isolation` 保持 **100%**：SPI 的四个 default 方法与隔离 key 的拼接方式都有契约测试钉住，改动默认值会直接失败。分层架构由 `LayeringTest`（ArchUnit）守护：`core` 依赖任何业务模块、`core.spi` 依赖 Web 容器或 JDBC 类型，构建即失败。

代码格式基线：`.editorconfig`（UTF-8 / LF / 4 空格 / 文件末尾换行）+ `.gitattributes`（java/yml/sql/md 强制 LF，ps1/bat/cmd 用 CRLF）随仓库提交；`spotless` 放在 **`qa` profile**，不绑默认生命周期（离线机器缺 `com.diffplug` 与 `palantir-java-format`，绑进默认构建会让 `mvn -o verify` 失败）。CI 的 `build.yml` 与 `release.yml` 都显式执行 `-Pqa spotless:check` 作为格式门禁；本地联网机器执行：

```bash
mvn -Pqa spotless:check    # 只校验（与 CI 门禁一致）
mvn -Pqa spotless:apply    # 自动格式化
```

## 已知限制

- 生成能力默认关闭，且 `faq-first` 策略下零候选不生成：没有参考资料的生成不可追溯，与「答案来自人工审核内容」的定位冲突。需要「答得上优先」时切 `hybrid`，同时接受幻觉风险。
- 开启生成后单次问答从毫秒级变为秒级（本地假模型约 0.3s，真实模型通常 1–3s），`pipeline.timeout-ms` 只做告警不做硬超时，接入方需自行设置请求超时并渲染「正在输入」。
- 生成按 token 计量：`qa_call_log` 记 `prompt_tokens` / `completion_tokens`，服务端未返回用量时两列为 NULL，和「用量为 0」分开。平台内置套餐、用量聚合与账单，单价由套餐规则配置；租户自有模型的供应商成本仍需外部核算。按租户的每日 token 上限由 `tenant.daily_token_limit` 控制，超限走兜底。
- 系统提示词是「全局默认 + 租户覆盖」两级：插件配置管默认值，`/api/v1/tenant/llm-settings` 管当前租户。租户覆盖只在生成时生效，FAQ 直出与兜底不受影响。
- `qa_session_turn` 没有 TTL 与自动归档，按会话轮次线性增长；不需要多轮的场景把 `session-history-turns` 设为 0，读取历史会停止，但**写入不会停**（`appendTurn` 不看这个开关），要控制增长需另做归档或清理。
- 流式接口不支持 `Idempotency-Key`，且客户端断开后生成仍会跑完（否则统计里这次问答会消失），只在客户端侧表现为提前结束。生成线程与排队上限按实例计（`faq.openapi.stream-threads` / `stream-queue`），默认 4 / 64；队列满会回 `error` 事件说明排队已满，接入方应退避重试或改用普通问答接口。
- 多轮历史只进生成提示词，不参与召回：「那退款呢」这类指代在字面召回上仍会失配，FAQ 直出分支完全不读历史。装配 `QueryRewritePlugin` 时会在生成前对含历史的问题做一次改写（失败沿用原问题），但召回阶段仍不读历史。跨话题追问应携带明确问法，或接入语义召回。
- Flyway 10.10 会打印 `MySQL 26.10 is newer than this version of Flyway ... latest supported 8.1` 警告，迁移本身执行正常。生产环境建议用 MySQL 8.0 / 8.4 LTS，或等 Flyway 支持 26.x 后升级 `flyway.version`。
- MySQL 26.x 对 `TINYINT(1)` 的显示宽度已弃用，迁移日志有 `Integer display width is deprecated` 警告，不影响使用；`TINYINT(1)` 仍被 Connector/J 映射为布尔。
- MySQL 26.x 把 `GENERATED` 列为保留字，用作列名会报 1064，故聚合表列名为 `generated_count`（与 `faq_item` 保持一致）。
- 内置召回为「单字 IDF 加权余弦（0.55）+ 字符二元组 Dice（0.45）」，默认阈值 **0.35**。以 500 条标准问题 / 296 条未登记同义问法做跨类目负样本校准：阈值 0.30 时召回 68.9%、跨主题误命中 1.0%；0.35 时 58.1% / 0.3%；0.55 时 24.7% / 0.0%。负样本分位 p90 约 18%、p99 约 32%，0.35 是「换主题」与「同主题换说法」的分界。字面完全不重合的换词型近义（如库里只有「请假怎么提交」时问「年假可以跨年吗」）仍会给出偏题结果，这类问题需要补同义问法或接 `es-search` 插件。管理台「同义问法」页签用真实未命中问句生成候选，采纳后立即生效。
- 多实例能力（Redis nonce、共享限流、索引失效广播）由单测覆盖，`docker-compose-cluster.yml` 尚未端到端验证；单容器运行已验证（非 root、healthy、`/actuator/prometheus` 可抓）。
- 版本快照只记录「发布时」的内容，草稿的编辑不产生版本；回滚生成新版本，不回退版本指针。
- 聚合任务每 5 分钟滚动重算「今天 + 最近 `backfill-days` 天」（默认 2），当天的概览接口仍读明细，跨零点后才有聚合收益；历史区间是否走聚合表按「凡是有明细的日期是否都已有聚合行」判定，缺任何一天都整体回退明细（没有问答的日期不参与判定，低频租户同样可用聚合）。任务漏跑或历史数据晚到时，用 `POST /api/v1/tenant/stat/aggregate?from=&to=` 手动补算。
- 问答埋点异步写库（线程池 `qaEventListener`，核心 2 / 上限 4 / 队列 2000）：正常停机有 5s 排空；`kill -9` 或数据库长时间不可用时，队列中未执行的事件会丢失（队列满时丢弃并记录 `WARN`，不阻塞问答）。对事件完整性有严格要求的场景应接入 MQ。
- 索引失效广播的消息带 `faqId`。滚动发布期间新旧实例混跑时，无法解析的消息按整租户失效处理（安全降级，仅多一次重建），建议同版本发布。
- `spring.data.redis.lettuce.pool` 未配置：classpath 没有 `commons-pool2`，Lettuce 默认使用共享单连接（Netty 异步复用），普通 QPS 下无需连接池；确有需要时再引入 `commons-pool2` 并显式开启。
- 开放接口请求体上限固定 **1MB**（`CachedBodyRequestWrapper.MAX_BODY_BYTES`），超限在验签之前直接返回 `413 PAYLOAD413`。问答请求远小于该值；更大的批量场景应另开接口。
- 被安全策略拦截的提问（`source=REJECTED`）在 `qa_call_log.question` 中记为 `[已拦截] 长度=N`，不保存原文。库中已存在的拦截记录仍含原文，如需清理需手工处理；`topMissed` 统计不受影响。
- 签名协议为六段（`appId\nmethod\npath\ntimestamp\nnonce\nbody`），五段签名直接拒绝。协议变更新旧并存时需按 `X-Signature-Version` 一类的方式过渡，当前不提供双签兼容。
- `traceId` 为 18–19 位十进制雪花 ID，字段类型为字符串。外部系统不应按固定长度校验。雪花节点号由 `FAQ_INSTANCE_ID` 决定，多实例必须配置不同值，否则同一毫秒内可能生成重复 ID。
- **单一时区**：统计的「今天」按 JVM 时区、日聚合按 DB 会话时区（连接串固定 `serverTimezone=Asia/Shanghai`）计算，不按租户所在地。跨时区租户看到的「今日」是北京时间今日；要按租户本地日界切分，得给 `tenant` 加时区字段并改聚合分组键，属独立改造。部署时务必让 JVM 时区与 DB 会话时区一致，否则聚合行会落到错误日期。
- 审计 `operator` 取令牌配置的 `name`，不读取请求头。历史审计记录可能使用旧口径，按 operator 过滤时需注意。
- 导入查重采用批量预取，写入仍经 `FaqService`，保留审计、事件与索引刷新；不提供绕过 service 的批量写入。
- 平台端可启停租户、改配额、失效缓存，并签发 / 轮换 / 停用接入凭据；但**多实例下缓存的失效只作用于收到请求的那台实例**，其余实例要等 `credential-cache-ttl` / `cache-ttl`（默认 60s）。需要秒级全局生效需接入广播（与索引失效同一套 Redis pub/sub）。
- 跨租户审计检索是**过滤 + 分页**，不提供聚合看板：平台端 `/api/v1/platform/audit` 走 `audit_log` 索引扫描，没有按操作人 / 动作的预聚合。审计表随写操作线性增长，数据量大时应定期归档或接入 ELK，不适合作为分析库使用。
- 应用级 QPS 是**每实例**的秒级固定窗口（`memory` 用进程内计数、`redis` 用共享计数），多实例 `memory` 模式下实际总配额 = 单实例配额 × 实例数；`redis` 模式才是全局配额。
- 幂等键为**减少重复计算**的尽力语义，不保证 exactly-once：进程在「已占位、结果未回填」之间被 `kill -9` 或崩溃时，占位会保留到 `idempotency-ttl`（默认 24h）过期，期间同键返回 409 或需换键重试。`/qa/ask` 与 `/qa/feedback` 都支持幂等，键空间按 `appId:endpoint:key` 隔离；不同键提交同一条反馈仍会各记一次。
- 主密钥灰度仅支持「当前 + 上一把」两把：连续轮换两次后，最早密钥加密的残留密文将无法解密并以「密文损坏」返回。轮换需在一轮灰度内完成全部密文重写。
- `memory` 模式的幂等表在进程内，重启即清空（用户在重启后同键重试会被重新处理一次）；多实例必须 `store=redis`，否则同一键打到不同节点会各算一次。

## 配置要点

```yaml
faq:
  # 能力由已装配插件与 pipeline.steps 开关决定，运行时可查 /api/v1/tenant/capabilities
  # 版本号：默认留空 → 读构建期生成的 META-INF/build-info.properties，回显 version@构建时间；
  # 留空还读不到才回 dev。容器打灰度标签时用 FAQ_BUILD_VERSION 覆盖
  build-version: ${FAQ_BUILD_VERSION:}
  admin-login:                   # 管理台账号密码登录，密码留空即关闭该入口
    enabled: ${FAQ_ADMIN_LOGIN_ENABLED:true}
    username: ${FAQ_ADMIN_LOGIN_USERNAME:admin}
    password: ${FAQ_ADMIN_LOGIN_PASSWORD:}
    tenant-id: ${FAQ_ADMIN_LOGIN_TENANT_ID:1}
    role: ${FAQ_ADMIN_LOGIN_ROLE:TENANT_ADMIN}
    platform-token: ${FAQ_ADMIN_LOGIN_PLATFORM_TOKEN:}   # 可选：一并下发平台治理令牌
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
  pipeline:                      # 召回参数，可在不重新打包的情况下调整
    default-top-k: ${FAQ_PIPELINE_TOP_K:5}
    default-threshold: ${FAQ_PIPELINE_THRESHOLD:0.35}   # 命中阈值，低于则兜底或走生成
    recall-factor: ${FAQ_PIPELINE_RECALL_FACTOR:3}      # 开启 rerank 时召回池放大倍数
    timeout-ms: ${FAQ_PIPELINE_TIMEOUT_MS:3000}
    max-question-length: ${FAQ_PIPELINE_MAX_QUESTION:500}
    steps:
      filter: true
      rerank: false
      generate: false            # 平台默认不调用大模型；租户配好自有模型后按租户生效，不受此开关限制
    answer-strategy: ${FAQ_PIPELINE_ANSWER_STRATEGY:faq-first}   # faq-first / hybrid / llm-first
    session-history-turns: ${FAQ_PIPELINE_SESSION_TURNS:3}       # 0 关闭多轮，写入也停止
    generate-max-tokens: ${FAQ_PIPELINE_GENERATE_MAX_TOKENS:512}
  plugin:
    memory:
      enabled: true
      min-score: ${FAQ_MEMORY_MIN_SCORE:0.2}            # 召回分数下限，低于该值直接丢弃
    llm:
      openai:                    # OpenAI 兼容协议；平台默认是否启用看 enabled
        # 租户在门户保存自有模型后，即使这里 enabled=false、steps.generate=false，也按租户配置参与生成
        enabled: ${FAQ_LLM_ENABLED:false}
        base-url: ${FAQ_LLM_BASE_URL:https://api.openai.com/v1}
        api-key: ${FAQ_LLM_API_KEY:}                     # 只从环境变量注入
        model: ${FAQ_LLM_MODEL:gpt-4o-mini}
        timeout-ms: ${FAQ_LLM_TIMEOUT_MS:15000}
        max-context-items: ${FAQ_LLM_CONTEXT_ITEMS:3}    # 注入提示词的候选条数
        max-context-chars: ${FAQ_LLM_CONTEXT_CHARS:600}  # 每条候选答案截断长度
        system-prompt: ${FAQ_LLM_SYSTEM_PROMPT:}         # 全局默认提示词，空则用插件内置默认
        history-chars: ${FAQ_LLM_HISTORY_CHARS:200}      # 历史答案截断长度
        report-usage: ${FAQ_LLM_REPORT_USAGE:true}       # 要不要服务端回传 token 用量
  filter:
    sensitive:
      enabled: ${FAQ_SENSITIVE_ENABLED:true}
      # 词表文件优先：UTF-8 文本，每行一词，空行与 # 注释忽略；按 mtime 热加载（约 5s 内生效），
      # 文件读不到时沿用上一份词表而不是清空（避免"静默放行"）
      words-file: ${FAQ_SENSITIVE_WORDS_FILE:}
      # 个人信息打码：手机号、身份证、银行卡（过 Luhn 校验才算）、邮箱、座机，命中即打码后再进检索与模型
      pii-mask: ${FAQ_SENSITIVE_PII_MASK:true}
      words: ["敏感词示例"]      # 未配置 words-file 时用这里；也可用 FAQ_FILTER_SENSITIVE_WORDS=a,b,c 整体覆盖
  openapi:
    timestamp-tolerance-seconds: ${FAQ_OPENAPI_TIMESTAMP_TOLERANCE:300}  # 签名时间戳容差，跨时区现场放宽
    nonce-ttl: ${FAQ_OPENAPI_NONCE_TTL:5m}    # 防重放窗口，必须 >= 时间戳容差
    default-qps: 20              # 租户未取到 max_qps 时的兜底限流
    store: memory                # memory（单实例，进程内）/ redis（多实例共享 nonce 与限流）
                                 # 其它取值（含 Redis 这类大小写不符）回退 memory 并打 WARN；
                                 # 写 redis 但容器没有 StringRedisTemplate 时启动失败
    # 凭据加密主密钥（64 位十六进制 = 32 字节）：配置后平台端可签发/轮换凭据，tenant_app 存密文。
    # 未配置时本地开发自动生成并复用 dev-key-file；生产 profile 的启动门禁仍要求显式配置。
    secret-key: ${FAQ_APP_SECRET_KEY:}   # 门户保存自有模型 Key 依赖这把主密钥；本地缺失时自动生成本地密钥文件
    dev-key-file: ${FAQ_APP_DEV_KEY_FILE:}   # 本地密钥文件，留空用 ~/.faq-platform/dev-secret.key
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
| 管理台页面 | `FAQ_ADMIN_UI_ENABLED` | true | false 时 `/admin/*` 与兼容入口 `/admin.html` 返回 404；构建产物仍在 jar 内，其它静态资源与接口不受影响 |
| 门户短信 | `FAQ_CONSOLE_SMS_MOCK_ENABLED` / `FAQ_CONSOLE_SMS_URL` / `FAQ_CONSOLE_SMS_TOKEN` / `FAQ_CONSOLE_SMS_SIGN_NAME` / `FAQ_CONSOLE_SMS_TEMPLATE_CODE` / `FAQ_CONSOLE_SMS_TIMEOUT` / `FAQ_CONSOLE_SMS_LOG_CODE` / `FAQ_CONSOLE_SMS_RESPONSE_CODE_FIELD` / `FAQ_CONSOLE_SMS_RESPONSE_SUCCESS_CODE` | true / 空 / 空 / 空 / 空 / 5s / false / code / 0 | `URL` 是单网关兼容通道：通道表为空时才用它。生产推荐关掉 mock，在管理台「短信通道」配多条（支持 `GENERIC_HTTP` / `ALIYUN`）；mock 下注册场景默认拒绝，开 `LOG_CODE` 当且仅当联调；`prod` profile 下 mock 会拒绝启动 |
| 短信通道池 | 无独立环境变量 | 表驱动 | 通道存在 `sms_channel` 表，含优先级、日配额、熔断计数与失败摘要；连续失败 5 次熔断 5 分钟；密钥用 `FAQ_CONSOLE_SECRET_KEY` 加密入库 |
| 门户注册 | `FAQ_CONSOLE_FREE_PLAN` / `FAQ_CONSOLE_REGISTER_PER_IP_PER_DAY` | FREE / 2 | 注册直接进免费档，无试用期；同 IP 每日注册数上限，挡批量小号刷额度 |
| 月结账单 | `FAQ_BILLING_BILL_JOB_ENABLED` | true | 每月 1 日 02:00 生成上月账单并尝试余额扣款；cron 可用 `faq.billing.bill-cron` 覆盖；账单按 `(tenant_id, period)` 唯一，重复执行不重复出账 |
| 额度闸门 | `FAQ_BILLING_QUOTA_GATE_ENABLED` | true | 生成前的套餐/余额/未付账单检查；关闭后只保留召回与原有生成逻辑 |
| 试用降档 | `FAQ_BILLING_TRIAL_EXPIRY_ENABLED` / `FAQ_BILLING_TRIAL_EXPIRY_CRON` / `FAQ_BILLING_TRIAL_PLAN` | false / `0 30 1 * * ?` / TRIAL | 试用档已下线，任务默认不装配；只有显式开启才会把存量 TRIAL 租户降到 FREE（V45 迁移已做一次性清理） |
| 平台模型 | `FAQ_PLATFORM_MODEL_BASE_URL` / `_API_KEY` / `_NAME` / `_ENABLED` / `FAQ_PLATFORM_MODEL_STABLE_*` | 空 / 空 / 空 / false | 保底档全租户共享；稳定档 `STABLE_*` 缺省沿用保底配置，独立上游时再覆盖；token 按套餐倍率（默认 2 倍）计额度 |
| 付费到期 | `FAQ_BILLING_GRACE_DAYS` / `FAQ_BILLING_SUBSCRIPTION_EXPIRY_ENABLED` / `FAQ_BILLING_SUBSCRIPTION_EXPIRY_CRON` | 3 / true / `0 45 1 * * ?` | 付费套餐到期后宽限 3 天，超过后每天 01:45 降到 FREE；只改套餐与配额，不删数据 |
| 自动续订 | `FAQ_BILLING_AUTO_RENEW_ENABLED` / `FAQ_BILLING_AUTO_RENEW_DAYS` / `FAQ_BILLING_AUTO_RENEW_CRON` | true / 3 / `0 15 2 * * ?` | 每天 02:15 扫到期前 N 天的订阅，按余额扣月费并延长；余额不足只告警，不自动关开关 |
| 开放接口 | `FAQ_OPENAPI_STORE` / `FAQ_CLUSTER_ENABLED` / `FAQ_TENANT_CACHE_TTL` | memory / false / 60s | 多实例三项见下节 |
| 统计 | `FAQ_STAT_AGGREGATION` / `FAQ_STAT_BACKFILL_DAYS` | true / 2 | 是否跑日聚合、回补天数 |
| 多实例 | `FAQ_INSTANCE_ID` | 主机名-PID | 必须各实例不同：雪花节点号 + 广播回声判断 |
| Redis | `FAQ_REDIS_HOST` / `FAQ_REDIS_PORT` / `FAQ_REDIS_PASSWORD` / `FAQ_REDIS_HEALTH` | localhost / 6379 / 空 / false | `prod`、`store=redis` 或 `cluster.enabled=true` 时必需；prod 没有 Redis 会启动失败 |
| WebHook | `FAQ_WEBHOOK_ENABLED` / `FAQ_WEBHOOK_MAX_ATTEMPTS` / `FAQ_WEBHOOK_TIMEOUT_SECONDS` | true / 5 / 5 | 关掉即「只记录不投递」 |
| 运维 | `FAQ_BUILD_VERSION` | 空（读构建产物） | 留空时回显 `版本@构建时间`；填了则覆盖 |
| 召回旋钮 | `FAQ_PIPELINE_TOP_K` / `FAQ_PIPELINE_THRESHOLD` / `FAQ_PIPELINE_RECALL_FACTOR` / `FAQ_PIPELINE_TIMEOUT_MS` / `FAQ_PIPELINE_MAX_QUESTION` | 5 / 0.35 / 3 / 3000 / 500 | 私有化现场最常调的一组，改完重启生效 |
| 召回旋钮 | `FAQ_MEMORY_MIN_SCORE` | 0.2 | 低于该分值直接丢弃候选 |
| 敏感词 | `FAQ_SENSITIVE_ENABLED` / `FAQ_SENSITIVE_WORDS_FILE` / `FAQ_FILTER_SENSITIVE_WORDS` / `FAQ_SENSITIVE_PII_MASK` | true / 空 / 空 / true | 填 `words-file` 后词表按 mtime 热加载，改词不用重启；文件不可读时沿用旧词表；PII 打码关掉后只走词表判定 |
| 开放接口 | `FAQ_OPENAPI_TIMESTAMP_TOLERANCE` / `FAQ_OPENAPI_NONCE_TTL` | 300s / 5m | 容差放宽时 `nonce-ttl` 必须同步放大，否则窗口外重放会漏过 |
| 统计 | `FAQ_STAT_TODAY_INTERVAL` | `PT5M` | 今日聚合的重算频率 |
| 令牌 | `FAQ_ADMIN_TOKEN_CACHE_TTL` | 60s | 平台端令牌改动的生效延迟 |

## 备份与回滚

Flyway 只向前迁移，升级出错后需要手工修库。`scripts/` 下的备份与回滚脚本：

```powershell
# 备份：产出 .sql + .sha256 + .meta.json（含 flyway 版本、表数、操作人、机器名），按 -Keep 清理同名旧备份
.\scripts\backup.ps1 -Database faq_platform -User faq -Password faq123456 -OutDir .\backups

# 回滚：不带 -Force 只校验摘要 + 预检库存在性；带 -Force 才先自动备份当前库，再回灌
.\scripts\restore.ps1 -File .\backups\faq_platform-20261204-165529.sql -User faq -Password faq123456
.\scripts\restore.ps1 -File .\backups\faq_platform-20261204-165529.sql -User faq -Password faq123456 -Force
```

实现要点：

- 密码走 `MYSQL_PWD` 环境变量，不进命令行（否则会留在进程列表和 PowerShell 历史里）。
- 用 `Start-Process -RedirectStandardOutput` 直写文件，不经过 PowerShell 管道，因为管道会把 `mysqldump` 的输出按默认编码破坏，中文数据回灌时报语法错。
- `mysqldump` 带 `--single-transaction --quick --routines --triggers --events --hex-blob`，并对 MySQL 5.7 旧版本预留 `-NoTablespaces:$false`（默认带 `--no-tablespaces`，避免 `PROCESS` 权限报错）。
- 恢复**不带 `--databases`**，目标库必须已存在：宁可失败，也不要因为脚本里写错库名把别的库灌掉。

回灌会覆盖现有数据，**执行前先停应用**，否则连接池中的旧连接会继续写入。

## 多实例部署

单实例用 `docker/docker-compose-lite.yml`（MySQL + app）。多实例用 `docker/docker-compose-cluster.yml`：MySQL + Redis + app1/app2（同一镜像）+ Nginx 负载均衡。

```bash
cd docker
docker compose -f docker-compose-cluster.yml up -d --build
docker compose -f docker-compose-cluster.yml exec app1 curl -fsS http://127.0.0.1:8081/actuator/health
```

五个必须同时满足的条件：

1. `FAQ_OPENAPI_STORE=redis`：nonce 与会话限流改走 Redis（`faq:nonce:*` / `faq:rate:*`），否则各实例独立计数，防重放与限流不生效。
2. `FAQ_CLUSTER_ENABLED=true`：FAQ 变更提交后，实例通过 `faq:index:invalidate` 频道广播 `instanceId:tenantId:faqId`，其它实例按 faqId 精确替换/移除这一条；只有缺 faqId 的消息才整体失效。不开启则其它实例最长一个缓存周期内仍命中旧内容。
3. `FAQ_TENANT_CACHE_TTL`：租户信息本地缓存，默认 60s。调低租户停用/禁用的生效延迟，代价是每个实例更多 DB 查询。
4. `FAQ_INSTANCE_ID`：每个实例配不同的值（建议直接给数字，如 `1`、`2`）。它决定雪花 ID 的节点号（0–1023，数字取模、其它字符串取哈希），也是索引广播里判断"这条消息是不是我自己发的"的依据。不配置时回退为 `主机名-PID`，容器里通常也唯一，但节点号不可预测：两个实例哈希撞到同一个节点号，同一毫秒内可能生成重复 ID。

5. `FAQ_CONSOLE_LOGIN_RATE_LIMIT_STORE=redis`：登录限流跨实例共享。prod 或 `FAQ_CLUSTER_ENABLED=true` 时如果仍是 `memory`，启动直接失败，避免每台各算一份。`FAQ_TRUSTED_PROXIES` 填 Ingress/Nginx 的 CIDR 后才会读取 `X-Forwarded-For`。

`prod` 已强制 Redis；非 prod 单实例可用 `memory`，进程内 nonce 与限流在单实例下语义等价。Redis 不可用时限流按拒绝处理（fail-closed），不会因为存储故障放开后端。

WebHook 投递不需要额外配置即可多实例运行：每次发送前用条件更新把记录从 `PENDING` 抢占成 `SENDING`（`UPDATE ... WHERE id = ? AND status = 'PENDING'`），只有受影响行数为 1 的实例才发 HTTP，其余实例直接跳过。持有者崩溃会留下 `SENDING` 记录，调度任务按 `locked_at` 的租约（`max(60s, 单次超时 × 3)`）把它回收成 `PENDING` 重新排队，不会永久卡死；回收不清零 `attempts`，避免反复崩溃导致无限重试。正在投递中的记录不允许手工重投（返回 `FAQ409S`），避免与投递方重复发送。

## 可观测性

`management.server.port=8081`，Actuator 独立监听本机回环，业务端口 8080 不再暴露 `/actuator/*`。`management.endpoints.web.exposure.include = health,info,metrics,prometheus`，K8s 探针分组已开（`/actuator/health/liveness`、`/actuator/health/readiness`）。

以下端点均在管理端口 `8081`：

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
      - targets: ["10.0.0.12:8081"]
```

建议告警两条：`faq_webhook_delivery{status="PENDING"} > 100` 持续 10 分钟（投递积压）、`rate(faq_qa_requests_total{source="REJECTED"}[5m])` 突增（签名或限流异常）。

## 性能基线

单机、单接口（`POST /openapi/v1/qa/ask` 全链路）的性能数据、规格档位与成本折算见 [docs/benchmark.md](docs/benchmark.md)。规格档位：

- **最低规格 2C4G**：应用 + MySQL + Redis 同机，覆盖 5,000 条 FAQ、120–160 QPS，为推荐下限
- **2C2G 只适合演示**：几百条 FAQ，MySQL 与应用的堆抢内存
- **十万级换 `es-search`**：内存插件的召回是 O(N) 全扫，十万条就掉到 112 QPS / P99 128 ms，加 CPU 救不回来

千级以内的数据在 6 核 12 线程参考机上测得（1,199 QPS / P99 25 ms），2C 档位由单核数据折算，文档中逐条标注实测与外推。

复现命令见文档，`scripts/bench/Bench.java` 零依赖并复用 SDK 的签名实现。

## 安全基线

- **两套凭据彻底隔离**：`/api/v1/tenant/**` 只认 `X-Admin-Token`，`/api/v1/platform/**` 只认 `X-Platform-Token`。拿平台令牌打租户接口、或拿租户令牌打平台接口，一律 401。
- 管理端：令牌绑定租户，缺失或错误 401，跨租户 403；审计的 `operator` 取自令牌 `name`，请求头 `X-App-Id` 不再参与身份判定。`role: READONLY` 的令牌发任何非 GET 请求返回 403 `ACCESS403`。`faq.admin.enabled=false` 仅供本地调试，启动告警。
- 开放接口：HMAC-SHA256 签名（覆盖 appId / method / path / timestamp / nonce / body）+ 时间戳窗口（默认 300s）+ nonce 防重放 + 限流（应用 `max_qps` → 租户 `max_qps` → 默认值，超限 429）+ 凭据 `expires_at` 到期即拒。
- 请求体上限 1MB，超限在验签前返回 413，避免超大报文在鉴权前占满堆内存。
- 被安全策略拦截的提问只记录 `[已拦截] 长度=N`，原文不落库。
- 实例内标识（traceId、集群实例标识）统一使用雪花 ID（41 位时间戳 + 10 位节点 + 12 位序列，十进制 19 位），可排序、可按时间回溯。
- 租户校验：不存在 / 已禁用 / 已过期一律拒绝；租户信息本地缓存（`faq.tenant.cache-ttl`，默认 60 秒），停用后最迟该时长生效。
- **种子数据不含凭据**：Flyway 迁移完成后，库中不存在任何默认应用密钥。
- **接入凭据加密入库**：V7 起 appId 与密钥落在 `tenant_app`，密钥用 AES-256-GCM 加密（`v1:` 前缀，随机 IV，带完整性 tag），主密钥 `FAQ_APP_SECRET_KEY` 只存在于部署环境。密文被篡改或主密钥不匹配时该应用直接不可用。平台端列表接口只返回掩码，密钥明文仅在签发响应中出现一次。
- **停用不可被配置文件覆盖**：表里设为 `DISABLED` 的 appId，解析时会明确返回不可用，不会回退到 `faq.openapi.apps` 中的同名条目。
- **prod 下默认密钥拒绝启动**：`SecurityBaselineCheck` 在 `prod` / `production` profile 生效，检测到仓库自带的默认令牌/密钥（`local-admin-token` / `local-platform-token` / `demo-secret-please-change`）或空值时直接抛异常让上下文启动失败，并在报错里点名是哪个配置项；不带 prod profile 时只打 WARN。密钥长度不做强制校验，长度要求由部署侧的密钥管理负责。

```bash
# 生产启动最少要给这三个值
export FAQ_ADMIN_TOKEN=$(openssl rand -hex 24)
export FAQ_PLATFORM_TOKEN=$(openssl rand -hex 24)
export FAQ_DEMO_APP_SECRET=$(openssl rand -hex 24)
java -jar faq-platform-server.jar --spring.profiles.active=prod
```

## Roadmap

按优先级排列，具体节奏见 [CHANGELOG](CHANGELOG.md) 与 Issues。

**下一阶段**

- 语义召回扩展：bge 等非 OpenAI 兼容 embedding 实现，配合重排做混合召回评测与阈值校准
- 重排评测：`rerank-openai` 的命中率与时延基准，校准 `recall-factor` 与截断参数
- 会话治理：`qa_session_turn` 的保留期与归档脚本，多轮场景下控制表增长
- 文档解析扩展：从 txt/md 扩展到 PDF / Word，接入完整文档切分与问答对提炼

**中期**

- 管理台升级：方案 C 的 Vue3 管理后台与 Starter 嵌入模式，现有单页管理台保持可用，方案对比见 [docs/前端方案-A-B-C.md](docs/前端方案-A-B-C.md)
- 全局插件管理：平台端已具备套餐、订阅、余额、账单与支付闭环，后续补插件版本与灰度管理
- 依赖大版本迁移：Spring Boot 3.5、springdoc 3、testcontainers 2、spotless 3（跟踪 issue #10）
- 多实例端到端验证：`docker-compose-cluster.yml` 纳入 CI，覆盖共享 nonce、限流与索引失效广播

**长期**

- 多语言 SDK：目前只有 Java 客户端，Python / Node 按实际接入需求补齐
- 跨时区租户的日界切分（当前统一按 `Asia/Shanghai` 统计）

## 支持与交流

这个项目是一个人在真实业务里磨出来的：没有销售团队，也没有增长预算，能被需要它的人找到，基本只靠 Star 和 Issue 里的真实使用记录。所以——

**觉得有用**：点个 [Star](https://github.com/smallanorak/faq-platform)，顺手把仓库转给正在被「客服每天回答同样 20 个问题」或「FAQ 靠一份共享文档人工维护」折腾的同行，比写推荐语有用。

**遇到问题**：提 [Issue](https://github.com/smallanorak/faq-platform/issues)，请写清三样东西——版本（`git rev-parse --short HEAD`，或管理端口 `:8085/actuator/info` 的 `build.version`，或 `GET /api/v1/tenant/capabilities` 里的 `buildVersion`，三处是同一个号）、复现步骤（调哪个接口、有没有带签名、`dryRun` 传了什么）、期望结果与实际结果。能贴日志就贴日志：每次问答响应里的 `traceId` 是排障抓手，用 `GET /api/v1/tenant/call-log/{traceId}` 能反查出那一次调用走了哪条链路、命中几条、`source` 是 `FAQ` 还是 `FALLBACK`，服务端日志里打的也是同一个号，粘上就能定位。贴请求时把 `X-Signature` 和 `secret` 去掉，多租户问题带租户 ID 后几位就够。

**想要功能**：同样走 Issue，标题写「需求：xxx」，说清业务场景和现在卡在哪一步。判断标准不复杂——会被多个租户用到、且不破坏接入契约（HMAC 签名、多租户隔离、计费口径）的，才进 [Roadmap](#roadmap)；只为一家的特殊流程改主干，不做，那种情况走定制。

**需要定制**：私有化或纯内网部署、历史 FAQ 与帮助中心迁移（Confluence / 语雀 / 旧工单系统导出）、对接已有工单与 CRM、自定义计费与对账口径、ISV 白标与 OEM、行业词库与话术模板、模型网关适配（内网网关、信创环境）。可以在 Issue 里留言，说明行业、租户规模、期望上线时间；不方便公开的，直接发邮件到 [cxb_work@aliyun.com](mailto:cxb_work@aliyun.com)，标题带「FAQ Platform 定制」。评估后回复能不能做、大概周期、是否收费，不接「先做出来试试」的需求。

**想提 PR**：先读 [CONTRIBUTING.md](CONTRIBUTING.md)，里面有环境、构建、分支与提交，以及会被直接拒的架构红线（依赖方向、租户隔离、Flyway 只新增、开放接口契约不破坏）。改动超过一个模块的，先开 Issue 对齐方向，避免写完发现思路不一致。提交前 `mvn -B verify` 要过（含 JaCoCo 覆盖率门禁），前端改动跑对应目录的 `npm run verify`（typecheck + lint + 单测 + build）。用户可见的变化顺手补 `CHANGELOG.md` 的 `[Unreleased]`。

**安全问题**：不要开公开 Issue，走 [SECURITY.md](SECURITY.md) 里的 **Security → Report a vulnerability**，只有维护者可见。

定制与商用都允许（MIT，见下），不需要授权，也不需要挂我的名字——真上线了，回来提个 Issue 说一声，我会在 README 里记一笔（可匿名）。

## License

[MIT](LICENSE)。商用、闭源二次开发、SaaS 分发都不需要额外授权，只要求随分发保留版权声明与许可副本。

仓库里的 [NOTICE](NOTICE) 不是 MIT 要求的，是主动留的归属说明：第三方组件清单，以及 MySQL Connector/J 的 GPL 边界提醒，把容器镜像分发给第三方之前需要确认。
