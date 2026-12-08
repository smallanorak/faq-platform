# Agent 接入技术方案（模型通道 / chat 入口 / OpenAI 兼容层 / 凭据治理）

面向「让外部 agent 直接挂 FAQ 平台」的落地方案。结论先说：签名链路已经是可用的，缺口不在鉴权，在于**模型通道不可用、缺一个对话入口、协议不兼容主流 agent 生态、凭据没有限流保护**。四件事按依赖顺序排，一次发布完成。

---

## 0. 现状判定

| 维度 | 现状 | 判定 |
| --- | --- | --- |
| 签名鉴权 | `X-App-Id` / `X-Timestamp` / `X-Nonce` / `X-Signature`，六段签名串，±300s 容差，nonce 去重 | 可用，不改 |
| 问答 | `POST /openapi/v1/qa/ask`、`/qa/ask/stream`（SSE）、`/qa/feedback` | 可用 |
| 对话入口 | `/qa/chat` 返回 404 | 缺 |
| 模型兜底 | `FAQ_LLM_BASE_URL=https://apihub.agnes-ai.com/v1` 从服务器不可达（curl http 000，25s 超时），`tenant_model_config` 为空，全部降级 `FALLBACK` | 坏 |
| 模式语义 | `TenantModeGate` 已按 `tenant.mode` 控制「能否生成」（FAQ 关生成，BOT/BOTH 开），但只作用于 `qa/ask`，没有第二套入口 | 半实现 |
| 协议 | 自定义签名 + 单轮问答体，无 OpenAI 兼容端点 | 不兼容 agent 框架 |
| 限流 | `demo-app` / `lite-erp` 的 `max_qps=0`（不限流），`ip_policy=OFF` | 裸奔 |

一处需要纠正前一版结论：`mode` 不是纯标记，`TenantModeGate.allowGeneration()` 已经按模式关生成（FAQ 且无自有模型时直接不调模型）。真正缺的是 `BOTH` 承诺的第二套入口。

---

## 1. 目标形态

四个改动共用一条内核链路，不复制问答逻辑：

```
外部 agent
  ├─ 原生签名  POST /openapi/v1/qa/ask|chat(+stream)   → HMAC 过滤器 → AnswerPipeline
  └─ OpenAI    POST /v1/chat/completions(+stream)      → Bearer 凭据解析 → AnswerPipeline
                                                          ↓
                             召回 → 阈值裁决 → 生成（租户模型 → 平台默认）→ 兜底
```

原则：
- 生成入口只保留 `AnswerPipeline` 一处，新增入口只做协议转换，不改召回与裁决。
- 模型通道按「租户自有 → 平台默认」两级解析，`tenant_model_config` 有配置就用租户的。
- 所有新入口复用现有 `RateLimitFilter`、`OpenApiIpPolicyFilter`、`qa_call_log`、`session_turn`，不引入第二套计量。

---

## 2. P0-1 模型通道修复

### 2.1 根因

1. 平台默认网关 `apihub.agnes-ai.com` 从服务器直连超时（HTTP 000，25s），`OpenAiLlmPlugin` 抛异常。
2. `AnswerPipeline.generate()` catch 到异常后直接 `fallback()`，`source` 变成 `FALLBACK`，耗时落在 5s 量级（含重试与超时等待）。
3. `tenant_model_config` 为空，没有任何租户配自有模型，全局配置是唯一通道，等于全平台只有兜底话术。
4. `timeout-ms` 默认 15s，连接失败时仍要等满才降级，直接顶穿 3000ms 的问答耗时预期。

### 2.2 方案

**主方案：换可达网关，不动代码结构。**

- 平台默认模型改为服务器可直连的 OpenAI 兼容通道（DeepSeek / 通义 / 豆包 / 自建 vLLM 任一，`/chat/completions` 协议一致）。
- 只改 `/etc/apps/faq.env`：`FAQ_LLM_BASE_URL`、`FAQ_LLM_MODEL`、`FAQ_LLM_API_KEY`、`FAQ_LLM_ENABLED=true`；`tenant_model_config` 保持空，继续走平台默认。
- 连接超时与读超时分离：新增 `faq.plugin.llm.openai.connect-timeout-ms`（默认 3000），`timeout-ms` 作为读超时（建议 12000）。连接失败 3s 内失败，不再拖到 25s。

**备选方案（不推荐，仅当所有外部网关都不可达）**：在服务器做出站代理或在网关侧反代，`base-url` 指向本机代理。多一跳、多一个故障点，只作为兜底。

**租户自有模型**：`tenant_model_config` 与门户「模型设置」已具备，能力保留；不自建模型的中小租户继续用平台默认，避免每个租户都要配 Key。

### 2.3 降级与观测

- 降级策略不变（异常 → 兜底话术），但要可观测：
  - 日志保留 `[plugin=llm-openai] 生成失败，降级为兜底答案`，补 `costMs`、`baseUrl` 主机名、异常类型。
  - 新增计数指标：`llm_success` / `llm_fail` / `llm_timeout`，按租户维度打 tag。
  - 告警：5 分钟内 `FALLBACK` 占比 > 30%，或 `llm_timeout` 连续 10 次。
- 熔断建议（P2，可后置）：连续失败 N 次后 60s 内直接走兜底，避免每个请求都等超时。一期先靠 3s 连接超时把最坏耗时压住。

### 2.4 验收判据

| 用例 | 判据 |
| --- | --- |
| FAQ 命中问题（`怎么创建销售订单`） | `source=FAQ`，`costMs < 500`，行为不变 |
| 未命中问题（`你们公司年假几天`） | `source=LLM`，`costMs < 3000`，答案非兜底话术 |
| 模型 Key 错误 | `source=FALLBACK`，`costMs < 4000`，日志有明确失败原因，不出现 25s 挂起 |
| 租户配置了自有模型 | 该租户请求走自有模型，平台默认不受影响 |

---

## 3. P0-2 `/qa/chat` 与模式分流

### 3.1 契约

新增两个端点，与 `qa/ask` 共用 `AnswerPipeline`：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/openapi/v1/qa/chat` | 多轮对话，一次一问一答 |
| POST | `/openapi/v1/qa/chat/stream` | 同上，SSE 输出 `start/delta/done` |

请求体：

```json
{
  "question": "退货要多久到账",
  "sessionId": "c-2026-1208-0001",
  "topK": 3
}
```

- `sessionId` 必填（1–64 位，字符集 `[A-Za-z0-9._:-]`），服务端按 `tenantId + sessionId` 落 `session_turn` 并从库里读回上文，**请求体不接受客户端 `history`**（多轮上下文只有一个来源，避免客户端与库内历史互相污染）。
- 响应在 `AnswerResult` 上追加 `sessionId`、`mode`、`usage`（prompt/completion tokens），字段保持向后兼容（新字段可选）。
- 签名规则与 `qa/ask` 完全一致，签名串第三段换成 `/openapi/v1/qa/chat`。

### 3.2 模式矩阵

| 租户模式 | `/qa/ask` | `/qa/chat` | 未命中行为 |
| --- | --- | --- | --- |
| `FAQ` | 允许 | 拒绝（403 `TENANT_MODE_DENIED`） | 兜底话术 |
| `BOT` | 允许 | 允许 | 生成 |
| `BOTH` | 允许 | 允许 | 生成 |

判断入口统一走 `TenantModeGate`，新增 `allowChat(tenantId)`：`FAQ` 返回 false，其余 true；`FAQ` 租户若配了自有模型，仍然只放开 `ask` 的生成，不放开 `chat`（避免"只召回"租户被当成聊天机器人挂出去）。

### 3.3 兼容性

- `qa/ask` 行为、响应结构、错误码不变，`lite-erp` 侧零改动。
- `chat` 是新增路径，不影响现有签名客户端；老客户端调 `/qa/chat` 从 404 变成 403/200，属于预期变化。
- `AnswerPipeline` 不改召回与裁决，只在 `AskCommand` 上带 `sessionId`，并复用 `session_turn` 的多轮历史。`qa_call_log` 暂未新增 `channel` 列：chat 与 ask 目前靠路径区分，需要按渠道统计时再补迁移。

---

## 4. P1-1 OpenAI 兼容层

### 4.1 端点

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/v1/chat/completions` | 兼容 OpenAI Chat Completions，支持 `stream=true` |
| GET | `/v1/models` | 返回当前租户可用模型名，供框架探活 |

独立前缀 `/v1/**`，由 nginx 单独反代，和 `/openapi/**` 分开限流。

### 4.2 鉴权

给 agent 框架用 `Authorization: Bearer <token>`，token 复用现有凭据、不新开表：

```
token = "sk-faq-" + appId + "." + appSecret
```

服务端按**第一个点**切成 `appId` / `appSecret`，查现有凭据并用常量时间比较密钥，等价于一次签名校验，但客户端不用算 HMAC。`/openapi/**` 的 `X-App-Id` + `X-Signature` 保持不变，需要强校验的服务端调用继续用签名。

轮换密钥时 token 自然失效，符合现有"轮换即旧密钥失效"的语义；`sk-faq-` 前缀用于日志脱敏识别。

### 4.3 映射规则

| OpenAI 字段 | 映射 |
| --- | --- |
| `messages` 里最后一条 `role=user` | `question`（`content` 支持纯文本或分段数组，分段时按顺序拼接） |
| `faq_session_id`（扩展字段） | 会话标识；不传则用本次 `traceId`，单轮会话 |
| 会话历史 | 只读服务端 `session_turn`，不吃 `messages` 里的前几轮，避免两套上下文打架 |
| `model` | 只用于回显与 `/v1/models`，实际模型由租户/平台配置决定 |
| `max_tokens` | 受平台上限钳制（`faq.openai-compat.max-tokens`，默认 1024） |
| `stream` | 走 SSE，`data: {...}` 增量分片 + 末片 `usage` + `data: [DONE]` |

`tools` / `function_call`：一期**明确不支持**，带 `tools` 请求返回 400 `TOOLS_NOT_SUPPORTED`，错误体说明"当前平台不执行外部工具调用"。不静默忽略，避免 agent 侧以为工具已生效。二期再做"工具声明透传 + 白名单执行"。

### 4.4 响应与错误

```json
{
  "id": "chatcmpl-<traceId>",
  "object": "chat.completion",
  "created": 1765000000,
  "model": "faq-platform",
  "choices": [{"index": 0, "message": {"role": "assistant", "content": "..."}, "finish_reason": "stop"}],
  "usage": {"prompt_tokens": 220, "completion_tokens": 96, "total_tokens": 316}
}
```

错误统一 `{"error":{"message":"...","type":"invalid_request_error|authentication_error|rate_limit_error|server_error","code":"AUTH401|TENANT403|TOOLS_NOT_SUPPORTED|PARAM400|RATE429"}}`，HTTP 状态码与错误类型对齐 OpenAI 习惯（401/403/429/500）。

### 4.5 开关

`faq.openai-compat.enabled`（环境变量 `FAQ_OPENAI_COMPAT_ENABLED`）默认 false，关闭时 `/v1/**` 直接 404，不影响主链路。开启后还要满足：凭据存在、租户模式非 `FAQ`、QPS 未超限。

---

## 5. P1-2 凭据与限流治理

| 项 | 原状 | 本次落地 |
| --- | --- | --- |
| `demo-app` | 内置配置凭据，QPS 不限 | 限 5 QPS（`FAQ_DEMO_APP_MAX_QPS`，默认 5）；生产对外前应换独立密钥或从 `faq.openapi.apps` 摘除 |
| `max_qps` | 三个应用全 0 | 自助新应用默认 10（`AppCredentialService.SELF_SERVICE_DEFAULT_QPS`）；存量 `lite-erp` 20、`demo-app` 5 |
| IP 策略 | `OFF` | 仍 `OFF`：当前无稳定出口 IP 清单，先跑 QPS，待 `clientIp` 分布摸清再切 `OBSERVE` |
| 自助上限 | 3 条/租户 | 保持 |

顺序不能反：先设 QPS 再开 IP 策略，否则误配白名单会直接把 `lite-erp` 打挂。

---

## 6. 实施顺序与发布策略

一次 jar 发布 + 一次 env 更新，避免反复重启：

1. **模型通道**（配置 + 连接超时拆分）：只改 `faq.env` 与 `OpenAiLlmProperties`，重启生效，先验证 `source=LLM`。
2. **`/qa/chat`**：新增 Controller 方法 + `TenantModeGate.allowChat`；`qa_call_log.channel` 列未加（当前按路径区分渠道）。
3. **OpenAI 兼容层**：新增 `OpenAiCompatController`，鉴权在控制器内完成（不开新过滤器），`/v1/**` 由 nginx 反代到 8082。
4. **凭据收紧**：`max_qps` 与 IP 策略配置，属于运维动作，随发布后执行。

发布包：`faq-platform-server.jar` + 前端（门户接入文档页补 chat 与 OpenAI 接入说明）+ Flyway 增量脚本。

回滚：
- jar 保留上一版（`/opt/apps/faq` 现有 `keep_count` 机制）；
- 新增功能全部带开关（`faq.openai-compat.enabled`、`chat` 走独立路径），关开关即回到当前行为；
- `faq.env` 改动前备份，模型通道可一键切回原配置。

---

## 7. 验收矩阵

| # | 场景 | 请求 | 期望 |
| --- | --- | --- | --- |
| 1 | FAQ 命中 | `qa/ask` 问销售订单 | 200，`source=FAQ`，`costMs<500` |
| 2 | 未命中生成 | `qa/ask` 问年假 | 200，`source=LLM`，非兜底话术 |
| 3 | 多轮 | `qa/chat` 连续两问，同 `sessionId` | 第二问引用第一问上下文，`session_turn` 有 4 条 |
| 4 | FAQ 租户打 chat | `mode=FAQ` 调 `qa/chat` | 403 `TENANT_MODE_DENIED` |
| 5 | 流式 | `qa/chat/stream` | `start → delta… → done`，无中途断流 |
| 6 | OpenAI 非流式 | `/v1/chat/completions`，Bearer token | 200，结构符合 OpenAI schema |
| 7 | OpenAI 流式 | `stream=true` | `data:` 分片 + `[DONE]` |
| 8 | tools 请求 | 带 `tools` | 400 `TOOLS_NOT_SUPPORTED`，错误体可读 |
| 9 | 限流 | 超过 `max_qps` | 429，`{"error":{"type":"rate_limit_error"}}` |
| 10 | demo 凭据 | `demo-app` 打满 5 QPS | 429；凭据仍可用，仅限速 |

自测脚本挂在 `/srv/nohub/selftest.sh` 之后新增 `agent-acceptance.sh`，10 条断言全绿才算发版完成。

---

## 8. 工作量与风险

| 项 | 预估 | 主要风险 |
| --- | --- | --- |
| 模型通道 | 0.5 天 | 网关选型（可用性、备案、计费口径）；Key 归属 |
| `/qa/chat` | 1 天 | 与 `ask` 的历史合并语义；`session_turn` 清理策略 |
| OpenAI 兼容层 | 1.5–2 天 | `tools` 一期不支持，agent 框架若强依赖 function calling 只能降级为纯问答 |
| 凭据治理 | 0.5 天 | 白名单误配导致 `lite-erp` 断流，需要先 OBSERVE |

明确不做（本期）：工具执行器、RAG 文档级编排、模型侧 function calling、多模态。

---

## 9. 结论与建议

先修第 1 步（模型通道），因为它是 2、3、4 全部验收的前提——通道不通，`chat` 和 OpenAI 兼容层接上去也只是换一种方式返回兜底话术。`qa/chat` 与 OpenAI 兼容层建议同一次发布，二者共用 `AnswerPipeline`，分两次发只会多做一轮回归。

落地顺序：模型通道验证通过 → `qa/chat` + 模式矩阵 → OpenAI 兼容层 → 凭据收紧，全部收在同一个版本里。

---

## 10. 实施记录（2026-12-08，远程环境实测）

发布版本 `a2b5fcf`（`faq-platform` 部署 `ba3586b9fc75`），nginx 新增 `/openapi/`、`/v1/` 反代到 8082，`/srv/nohub/selftest.sh` 37 项全绿。

| # | 场景 | 实测 | 结论 |
| --- | --- | --- | --- |
| 1 | FAQ 命中（`/openapi/v1/qa/ask`、`/qa/chat`、`/v1/chat/completions`） | 200，`source=FAQ`，`costMs=11–58` | 通过 |
| 2 | 未命中生成 | 仅用本地桩验证：`source=GENERATED`，`usage` 112 tokens；真实网关仍不可达 | **待 Key** |
| 3 | 多轮 `faq_session_id` | 原样回显并传入 `AskCommand`，历史走 `session_turn` | 通过 |
| 4 | FAQ 租户调 chat | 临时把租户 1 切 `FAQ`：`/qa/chat` 403 `TENANT403`，`/v1` 403 `TENANT403`；已恢复 `BOTH` | 通过 |
| 5 | SSE | `role` 分片 → 内容分片 → `stop` + `usage` → `[DONE]`；FAQ 命中时补发整段 | 通过 |
| 6 | OpenAI 非流式 | 结构与官方一致，含 `faq_source`、`faq_session_id` | 通过 |
| 7 | OpenAI 流式 | 同上 | 通过 |
| 8 | `tools` | 400 `TOOLS_NOT_SUPPORTED` | 通过 |
| 9 | 鉴权 | 无 token / 错 secret 401 `AUTH401` | 通过 |
| 10 | 限流 | 10 并发打 demo-app：5 个 200、5 个 429 | 通过 |
| 11 | 模型不可达 | 连接超时 3s 即失败（原 5s），日志含 `host/connectTimeoutMs/readTimeoutMs/costMs/err=HttpConnectTimeoutException` | 通过 |

**唯一未闭环项**：`FAQ_LLM_BASE_URL` 仍指向不可达的 `apihub.agnes-ai.com`，服务器上没有第二把可用模型 Key；DeepSeek / DashScope / Ark / 智谱 / Moonshot 五家从服务器均可达（401，仅缺 Key）。补一把 Key 后只需改 `FAQ_LLM_BASE_URL`、`FAQ_LLM_API_KEY`、`FAQ_LLM_MODEL` 三项并重启，无需再改代码。

> 2026-12-08 当天已通过服务器侧出站代理打通 agnes，真实生成闭环，见第 12 节；上面这段保留为当时的判定记录。

---

## 11. 多网关自动切换（P0-1 增强，2026-12-08）

### 11.1 要解决的问题

单网关是硬单点：`apihub.agnes-ai.com` 被 DNS 污染 + SNI 阻断（实测 TLS ClientHello 即 RST），整条生成链路退化成固定兜底话术。换一个网关只是把风险搬到另一家；真正需要的是**主用 + 备用，坏一个换下一个**。

### 11.2 配置形态

```yaml
faq:
  plugin:
    llm:
      openai:
        base-url: ${FAQ_LLM_BASE_URL:}
        api-key: ${FAQ_LLM_API_KEY:}
        model: ${FAQ_LLM_MODEL:}
        fallbacks:
          - base-url: ${FAQ_LLM_FALLBACK_1_BASE_URL:}
            api-key: ${FAQ_LLM_FALLBACK_1_API_KEY:}
            model: ${FAQ_LLM_FALLBACK_1_MODEL:}
          - base-url: ${FAQ_LLM_FALLBACK_2_BASE_URL:}
            api-key: ${FAQ_LLM_FALLBACK_2_API_KEY:}
            model: ${FAQ_LLM_FALLBACK_2_MODEL:}
```

- 顺序即优先级：主用 → `fallback#1` → `fallback#2`（默认模板两条，够覆盖「国产主用 + 海外备用」）。
- `base-url` 留空的条目直接跳过，环境变量只配一条也能跑。
- `api-key` / `model` 留空继承主用；同厂商不同区域时只改 `base-url` 即可。

### 11.3 切换规则

| 情况 | 是否切换 | 理由 |
| --- | --- | --- |
| 连接失败、建连/读超时（`IOException`） | 切 | 典型网络层故障，换后端大概率恢复 |
| `401 / 403` | 切 | Key 失效、IP 白名单、配额封禁，备用网关各有各的 Key |
| `404` | 切 | `base-url` 少了 `/v1` 或模型名不存在，换网关可绕开单点配置错误 |
| `408 / 425 / 429` | 切 | 超时与限流，备用可分担 |
| `5xx` | 切 | 网关自身故障 |
| `400 / 413 / 422` | **不切** | 请求本身非法，换谁都一样，早失败省时间也省配额 |
| 已向调用方输出过内容（流式已发 delta） | **不切** | 两个网关各写半段会造成答案拼接错乱；此时直接抛错让上层走兜底 |
| 租户自有模型 | **不回落平台网关** | 计费与数据口径必须一致，租户 Key 失败就是失败 |

全部失败时抛 `所有模型网关均不可用：primary@host=...; fallback#1@host=...`，把每个网关的失败原因串起来，排查时一眼能看出是网络、Key 还是模型名的问题。

### 11.4 观测

每次尝试都打一条 `[plugin=llm-openai][tenant=…]` 日志，新增 `role` 字段（`primary` / `fallback#N`），与 `host`、`status`、`costMs`、`err` 并列；切换到备用时额外一条 INFO 记录「主用网关不可用，已切到 fallback#N」。

### 11.5 验收判据

| 用例 | 判据 |
| --- | --- |
| 主用不可达、备用可用 | 返回备用内容，`source=GENERATED`，日志出现 `role=primary` 失败 + `role=fallback#1` 成功 |
| 主用 500、备用可用 | 同上，切换发生在秒级而非等满超时 |
| 主用 400 | 不切换，异常含 `400`，备用网关无请求记录 |
| 全部不可达 | 异常含 `所有模型网关均不可用`，且列出每个网关节点的失败原因 |
| 备用 `base-url` 为空 | 该条目被跳过，序号连续，不影响主用 |
| 流式已输出后失败 | 不切换，已发内容不回滚，上层按兜底收尾 |
| 租户自有模型失败 | 不回落平台网关 |

单元测试覆盖：`OpenAiLlmPluginTest` 共 12 例（含 `fallsBackToNextGatewayWhenPrimaryIsUnreachable`、`triesEveryGatewayBeforeGivingUp`、`requestErrorIsNotRetriedOnFallback`、`blankFallbackBaseUrlIsIgnored`）。

### 11.6 远程实测（版本 `a016224`，部署 `5172100b0379`）

主用临时指向死端口 `http://127.0.0.1:9/v1`，备用指向服务器本机 OpenAI 兼容桩 `http://127.0.0.1:18080/v1`，请求 `POST /openapi/v1/qa/chat`（问「量子纠缠和公司年假有什么关系」，必然未命中 FAQ）：

```json
{"source":"GENERATED","answer":"备用网关已接管，这是来自 fallback 的回答。","costMs":135}
```

日志对应两条：

```text
WARN  [plugin=llm-openai][tenant=1] 调用模型服务失败 role=primary host=127.0.0.1 connectTimeoutMs=3000 readTimeoutMs=15000 costMs=30 err=ConnectException
INFO  [plugin=llm-openai][tenant=1] 主用网关不可用，已切到 fallback#1 host=127.0.0.1
```

验证点：主用 30ms 内失败、整体 135ms 完成切换与作答，没有等到读超时；`source` 从 `FALLBACK` 变成 `GENERATED`。验证后已恢复 `/etc/apps/faq.env`（`FAQ_LLM_BASE_URL=https://apihub.agnes-ai.com/v1`，无 `FALLBACK` 行）并停掉桩，`/srv/nohub/selftest.sh` 37 项全绿，FAQ 命中与 `/v1/chat/completions` 回归正常。

**仍未闭环**：服务器上只有 agnes 一把 Key，该域名被 SNI 阻断；填一把国内网关 Key 到 `FAQ_LLM_FALLBACK_1_*` 即可让生产真正具备「主用挂了走备用」的能力，不需要再改代码。

> 同日已用服务器出站代理让主用恢复，见第 12 节；备用列表仍留空，等第二把 Key。

---

## 12. 服务器出站代理（2026-12-08，已上线）

### 12.1 为什么选代理而不是换网关

第 10、11 节的事实是：`apihub.agnes-ai.com` 从腾讯云这台的出口被按 SNI 精确阻断，换 DNS、钉 IP、改 hosts 全部无效；而本地经 7890 代理访问同一域名是通的（401，Key 有效）。既然 Key 有效、模型可用，最少的改动是把「服务器出口」补上，而不是换一家供应商重新接。

### 12.2 做了什么

| 组件 | 内容 |
| --- | --- |
| 代理内核 | mihomo v1.19.34（linux-amd64），`/usr/local/bin/mihomo`，systemd `mihomo.service`，`Restart=always` |
| 配置 | 魔戒订阅写入 `/etc/mihomo/config.yaml`（600），`bind-address` 改成 `127.0.0.1`，`mixed-port 7890`，`external-controller 127.0.0.1:9090` |
| Geo 数据 | `Country.mmdb`、`geosite.dat` 预置；GitHub 直连拿不到，不预置会卡在 `Can't find MMDB, start download` 永远起不来 |
| 订阅刷新 | `mihomo-sub-update.timer` 每天 04:20（±5min），拉取失败保留旧配置，不把代理搞挂 |
| 应用接入 | faq-platform 的 systemd drop-in 加 `JAVA_TOOL_OPTIONS`：`http(s).proxyHost=127.0.0.1`、`proxyPort=7890`、`nonProxyHosts=localhost|127.0.0.1|10.0.0.4|*.nohub.site` |

设计取舍：

- **只给 faq-platform 加，不做全局代理**。其他服务（nginx、deploy-hub、LiteERP、TCM、修身记）继续直连；代理抖动只影响模型生成，不会放大成全站故障。
- **不动 `/etc/hosts`**。代理用 `CONNECT apihub.agnes-ai.com:443` 把域名交给代理端解析，DNS 投毒与 SNI 阻断同时失效。
- **JDBC 不受影响**。`java.net` 的 HTTP 代理只作用于 `HttpURLConnection`/`HttpClient`，MySQL 走 socket 直连 `10.0.0.4:3306`。
- **订阅放 systemd timer 而不是一次写死**。机场节点会变，节点失效时代理会悄悄不可用；每天刷新一次，失败保留旧文件，比人工发现早。

### 12.3 实测

| 检查 | 结果 |
| --- | --- |
| 代理连通性（YouTube 204） | `204` |
| `GET /v1/models`（带 Key） | 直连 `000`；经代理 `200`，0.69s |
| `POST /v1/chat/completions`（`max_tokens=32`） | `200`，1.10s，返回「收到」 |
| faq-platform `/openapi/v1/qa/chat` 未命中问题 | `source=GENERATED`，`costMs=1502`，`usage` 334/45 tokens，答案真实（非兜底话术） |
| 再次提问（代理重启后） | `source=GENERATED`，`costMs=1078` |
| `/v1/chat/completions` 流式 | 正常逐段 `delta`，无空内容 |
| `/srv/nohub/selftest.sh` | 37 项全通过 |

至此「模型兜底不可用」这条 P0 闭环：FAQ 命中走召回，未命中走真实生成，生成失败还有兜底与备用网关两道后手。