# FAQ Platform

**自部署的 FAQ + 智能客服平台：FAQ 命中直接回答，没命中交给模型；多租户、接入凭据、套餐计量与账单在同一套系统里。**

`Java 17` · `Spring Boot 3.3` · `Vue 3` · `MySQL 8` · `MIT`

[![build](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml/badge.svg)](https://github.com/smallanorak/faq-platform/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![demo](https://img.shields.io/badge/demo-%E5%9C%A8%E7%BA%BF%E8%AF%95%E7%94%A8-2563eb)](https://www.nohub.site/console/)
[![Stars](https://img.shields.io/github/stars/smallanorak/faq-platform?style=social)](https://github.com/smallanorak/faq-platform/stargazers)

![自助门户 · 开通引导](docs/assets/console-onboarding.png)

企业手里通常已经有几十到几千条 FAQ，缺的不是又一个模型接口，而是一套能审、能查、能按租户收费的问答系统。FAQ Platform 把这些放在一起：知识库有状态流转、版本与审计，回答走「召回 → 阈值裁决 → 生成补位」，接入靠签名凭据与 IP 白名单，用量进套餐、账单和支付。默认只依赖 MySQL：应用容器 1C512M 可跑，应用与 MySQL 同机建议 1C2G，2C4G 是千级 FAQ 的舒适档（[规格分三层](docs/benchmark.md)）。

> 如果你也在为「FAQ 治理 + 多租户 + 计费」重复搭轮子，欢迎点个 [Star](https://github.com/smallanorak/faq-platform)，你的认可对我们很重要。

## 在线体验与界面

| 入口 | 地址 | 账号 |
| --- | --- | --- |
| 自助门户 | <https://www.nohub.site/console/> | `demo` / `Demo@2026`（只读演示租户） |
| 管理台 | <https://www.nohub.site/faq/admin/> | 平台运营视角，需管理员账号 |
| 静态演示 | <https://smallanorak.github.io/faq-platform/> | 500 条 FAQ 跑在浏览器里，零安装 |

注册即开通免费档：1,000 次调用 / 50 万 token / 500 条 FAQ / 5 QPS，无试用期。走「开通引导」四步（选接入模式 → 建凭据 → 备 FAQ 内容 → 标记完成）就能发出第一个签名请求。

| 开通引导 | 接入凭据 | 用量与账单 |
| --- | --- | --- |
| ![开通引导](docs/assets/console-onboarding.png) | ![申请接入凭据](docs/assets/console-access-create.png) | ![费用管理](docs/assets/console-billing.png) |

| FAQ 治理 | 未命中待办 | 模型设置 |
| --- | --- | --- |
| ![FAQ 管理](docs/assets/admin-faq.png) | ![未命中待办](docs/assets/admin-todo.png) | ![模型设置](docs/assets/console-model.png) |

管理台还有同义问法工作台、敏感词库、话术配置与手机端卡片视图，见 [docs/前端-管理台.md](docs/前端-管理台.md)；门户的注册、引导与账单页见 [docs/前端-自助门户.md](docs/前端-自助门户.md)。

## 为什么选它

| | FAQ Platform | 只做问答的接口 | 通用 RAG 平台 |
| --- | --- | --- | --- |
| 回答可控性 | 命中直出人工审核过的答案，未命中才生成 | 全部交给模型 | 全部交给模型 |
| 治理能力 | 状态流转、版本回滚、审计、批量导入导出 | 无 | 部分有 |
| 多租户 | 租户级知识、凭据、配额、账单 | 自己做 | 企业版 |
| 计费 | 套餐、计量、余额、账单、支付、退款、对账 | 无 | 无 |
| 依赖 | MySQL 8（ES / 向量 / Redis 可选） | 一个模型 Key | 一堆组件 |

## 交付形态与租户模式

| 形态 | 交付方式 | 适用对象 | 计费方式 |
| --- | --- | --- | --- |
| 私有化问答 / 客服平台 | 单租户或少量租户私有部署，接入官网、App、内部系统 | 中大型企业、政企、数据敏感行业 | license / 项目制，可关闭在线支付 |
| 托管多租户 SaaS | 平台统一运维，租户自助注册、订阅、充值、出账 | 中小企业、行业客户、区域服务商 | 套餐 + 超额按量 |
| ISV 嵌入式能力 | ISV 在自己产品里按客户开租户、发凭据 | SaaS 厂商、行业软件商、系统集成商 | 按租户批发 / 分成 |

三种形态共用同一套 FAQ 治理、对话调度、租户隔离与计费，差别只在部署位置、支付通道和运营方式。租户内部再按回答策略分三档：

| 模式 | 回答行为 | 典型场景 |
| --- | --- | --- |
| `FAQ` | 只走召回、阈值裁决与兜底，不调用生成 | 制度、流程、产品参数等要求答案稳定的场景 |
| `BOT` | FAQ 命中直出；未命中走 LLM 生成，支持多轮与闲聊 | 面向终端用户的售前 / 售后客服 |
| `BOTH` | 同一接口保留 FAQ 命中，同时允许生成补位与多轮对话 | 既有知识库，又要覆盖长尾问题 |

模式可在门户随时切换，运行时能力以 `GET /api/v1/tenant/capabilities` 返回为准。

## 快速开始

不编译，直接用 GHCR 镜像（需要 Docker）：

```bash
git clone https://github.com/smallanorak/faq-platform.git
cd faq-platform
docker compose -f docker/docker-compose-ghcr.yml up -d
```

约 40 秒后打开 `http://localhost:8080/`，根路径会跳到演示页；页面上直接提问即可走完签名、限流、召回、组装答案、提交反馈整条链路。

不想 clone：到 [Releases](https://github.com/smallanorak/faq-platform/releases/latest) 下载 `faq-platform-quickstart-<版本>.zip`，解压后 `sh start.sh`（Windows 用 `start.cmd`），包里已有 jar、启动脚本与 500 条演示 FAQ。

源码方式（JDK 17 + Maven 3.8+ + MySQL 8）：

```bash
mvn -pl faq-platform-server -am clean package -DskipTests
java -jar faq-platform-server/target/faq-platform-server.jar   # 健康检查 127.0.0.1:8081/actuator/health
```

首次启动执行 Flyway 建表；种子数据只有默认租户和 3 条 FAQ，不含任何应用凭据。生产部署加 `--spring.profiles.active=prod`，会校验默认令牌与默认密钥，命中即拒绝启动（见 [SECURITY.md](SECURITY.md)）。六种部署路径（裸机 jar / systemd / 单容器 / Compose / 多实例 / K8s）见 [deploy/README.md](deploy/README.md)。

## 架构

```
平台层（租户、套餐、配额、全局插件、审计）
  └─ 租户层（分类、FAQ、同义词、模型配置、接入应用、统计）
       └─ 接入层（/openapi/v1：签名 → 防重放 → 租户上下文 → 限流）
            └─ 调度层（AnswerPipeline：过滤 → 召回 → 重排 → 阈值裁决 → 生成/兜底）
                 └─ SPI 插件层（Search / Rerank / Llm / Embedding / Filter）
                      └─ 存储层（MySQL + 可选 ES / 向量库 / Redis）
```

11 个 Maven 模块（插件层下再分 memory-search / es-search / vector-search / llm-openai / rerank-openai 五个子模块）的职责与运行时能力开关见 [docs/架构与模块.md](docs/架构与模块.md)。

## 功能地图

| 能力 | 说明 |
| --- | --- |
| 知识库治理 | 状态流转（草稿→待审→发布→下线）、版本历史与回滚、同义问法、关联问题、有效期、批量导入导出（CSV / TXT）、txt/md 文档导入生成草稿 |
| 问答链路 | 单字 IDF 余弦 + 二元组 Dice 加权召回，默认阈值 0.35；未命中可转生成或走兜底话术 |
| 多轮与流式 | `sessionId` 保留 3 轮历史、问题改写、SSE 流式输出 |
| 接入与鉴权 | AppKey + HMAC 六段签名、防重放 nonce、`Idempotency-Key`、应用级与租户级 QPS、IP 白名单（观察 / 强制） |
| 多租户 | 行级隔离、独立凭据与配额、租户启停、跨租户审计 |
| 计费 | 套餐订阅、调用与 token 计量、余额账单、在线支付、退款、催缴、渠道对账 |
| 统计审计 | 调用日志按 traceId 反查、命中率与未命中聚合、token 用量、操作审计 |
| 前端与挂件 | 门户 + 管理台两套 Vue 3 前端；`faq-widget.js` 悬浮挂件配同源签名代理，密钥不进浏览器 |

接口清单在 [docs/接口-管理端.md](docs/接口-管理端.md)、[docs/接口-平台端.md](docs/接口-平台端.md)、[docs/接口-契约与错误码.md](docs/接口-契约与错误码.md)；调用示例见 [docs/接入示例.md](docs/接入示例.md)。

## 可扩展能力（SPI 插件位，装配即用）

检索、重排、生成、向量化、过滤、会话存储均为 SPI 接口，业务代码不绑定具体厂商；插件未装配时自动降级到默认行为，问答链路不中断，`/api/v1/tenant/capabilities` 如实披露当前实例实际装配了什么。

- **召回可插拔**：默认内存字面召回开箱即用；可叠加 `es-search`（Elasticsearch）、`vector-search`（向量语义召回），多插件按顺序退让，单个故障不影响整体问答。
- **模型可替换**：`llm-openai` 走 OpenAI 兼容协议，DeepSeek / Qwen / 豆包 / 本地 vLLM 只改 `base-url` 与 `model`；按租户独立配置，密钥不入库。
- **重排 / 改写 / 闲聊可选**：`rerank-openai` 重排、多轮查询改写、闲聊插件按需装配；不装就走默认召回顺序与兜底话术，不报错。

## 产品边界（明确不在本中台范围）

- **不做文档级 RAG 编排**：支持 txt/md 导入，由模型提炼 FAQ 草稿、经人工审核后发布；不做 PDF / Word 深度解析、长文档切块与文档级问答编排。
- **不做人工坐席与全渠道客服**：面向接入方提供文本问答接口与网页挂件；不含坐席工作台、渠道消息接入、语音客服、工单流转与坐席质检。
- **不做脱离知识来源的自由生成**：默认 FAQ 命中直出、生成只基于召回候选补位；无候选不凭空回答。需要「答得上优先于答得准」可切 `hybrid` 策略并接受幻觉风险。
- **默认召回为轻量字面算法**：完全不共享词汇的近义句可能偏题；补同义问法，或装配 ES / 向量召回插件即可提升语义覆盖。

若核心需求是「把一堆 PDF 变成问答机器人」，选通用 RAG 平台更直接；需要「几百坐席、全渠道、人工协同」，选商业客服 SaaS。逐条实现口径（阈值校准数据、幂等语义、多实例限制、时区处理等 30 余条）见 [docs/已知限制.md](docs/已知限制.md)。

## 质量与自测

在线上环境跑完 **122 条接口级用例**（P0 28 / P1 68 / P2 26），覆盖门户认证、凭据准入、开放接口签名、问答主链路、知识库、模型配置、计费与多租户隔离。

- 本轮结果：**通过 122、失败 0、未执行 0**，达到上线验收标准。
- 修复 3 个代码缺陷：平台模型非流式调用空指针、计量回填重复入账、免费档额度用尽误报「余额不足」；另有 2 处环境缺陷（上游域名不可达、稳定档未启用）与 1 处历史重复计量数据已处理。
- 用例清单见 [docs/自测用例-2026-12-26.md](docs/自测用例-2026-12-26.md)，逐条证据与复跑记录在[在线执行台账](https://my.feishu.cn/sheets/TVhTsd9RAhnvnltNbqIca2G36Vr)，结论与遗留配置见[验收报告](docs/验收报告-2026-12-26.md)。

![自测执行汇总](docs/assets/selftest-summary-2026-12-26.png)

## 文档

| 文档 | 内容 |
| --- | --- |
| [使用手册](docs/使用手册-2026-12-17.md) | 门户与管理台的操作流程 |
| [接入指南-外部系统](docs/接入指南-外部系统.md) | 签名协议、凭据申请、IP 白名单、联调排错 |
| [接入示例](docs/接入示例.md) | curl / Java / Python 调用与现成客户端 |
| [能力配置](docs/能力配置.md) | 召回、生成、多轮、流式的开关与参数 |
| [接口-管理端](docs/接口-管理端.md) / [平台端](docs/接口-平台端.md) / [契约与错误码](docs/接口-契约与错误码.md) | 接口字典 |
| [配置手册](docs/配置手册.md) | 全部配置项与环境变量 |
| [运维手册](docs/运维手册.md) | 备份回滚、多实例、可观测性、性能与安全基线 |
| [架构与模块](docs/架构与模块.md) | 模块职责与运行时能力 |
| [前端-管理台](docs/前端-管理台.md) / [前端-自助门户](docs/前端-自助门户.md) | 页面能力与界面规范 |
| [产品定位与业务形态](docs/产品定位与业务形态.md) | 业务形态与商业化设计 |
| [计费闭环-实现说明](docs/计费闭环-实现说明.md) | 套餐、计量、账单与支付的上线检查 |
| [部署在线演示](docs/部署在线演示.md) | 一台 2C4G 的公网演示站（应用本身 1C1G 起） |
| [开发与测试](docs/开发与测试.md) | 构建注意、CI 与覆盖率门禁、分支约定 |

<div align="center">

**如果 FAQ Platform 帮你省下了从零搭一套「FAQ 治理 + 多租户 + 计费」的两三周，欢迎点个 Star；每一份认可都是继续维护下去的动力。**

[![Star](https://img.shields.io/github/stars/smallanorak/faq-platform?style=social)](https://github.com/smallanorak/faq-platform/stargazers)

</div>

## 联系与咨询

- 联系邮箱：[cxb_work@aliyun.com](mailto:cxb_work@aliyun.com)
- 可承接：软件定制、运维托管、生产问题排查
- 了解更多：[smallanorak.github.io](https://smallanorak.github.io/)

## 许可

MIT，见 [LICENSE](LICENSE)。变更记录见 [CHANGELOG.md](CHANGELOG.md)，安全策略见 [SECURITY.md](SECURITY.md)，问题与需求走 [Issues](https://github.com/smallanorak/faq-platform/issues)。

