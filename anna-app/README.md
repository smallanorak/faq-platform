# FAQ Platform Anna App

把自建 **FAQ Platform** 的问答能力接进 Anna 的 App 窗口：在窗口里问一句，答案来自你自己部署的知识库，并标明是命中了标准问答，还是由模型基于召回内容生成。

- 前端：`bundle/`（static-spa，单页问答界面）
- 后端工具：`executas/faq-platform-assistant/`（Python，stdio JSON-RPC）
- 声明：`app.json`（展示信息 + bundled executa）、`manifest.json`（schema 4）

## 数据流向

```
Anna 窗口 → host_api tools.invoke → 本地 Executa（stdio）
        → HTTPS POST {base_url}/openapi/v1/qa/ask（HMAC-SHA256 六段签名）
        → FAQ Platform 租户（检索 → 标准问答 / 模型生成 / 兜底 / 拦截）
```

知识库内容、提示词、计费都留在你自己的部署里；本 App 不落库、不代理、不缓存问答内容。

## 凭据

需要在 FAQ Platform 控制台拿到一组接入应用凭据（**应用** 页面新建）：

| 凭据 | 说明 |
| --- | --- |
| `base_url` | 服务地址，例如 `https://faq.example.com`，**不要**带 `/openapi/v1` |
| `app_id` | 应用 ID |
| `app_secret` | 应用密钥，敏感，只存在 Anna 宿主里 |

三项都在 Anna 的 App 设置里填写，代码里没有内置任何租户。

## 签名规则

```
payload = appId \n POST \n /openapi/v1/qa/ask \n timestamp \n nonce \n body
X-Signature = hex(HMAC-SHA256(app_secret, payload))
```

请求另带 `X-App-Id`、`X-Timestamp`、`X-Nonce` 三个头；响应 `code == "OK"` 才算成功。

## 返回字段对照

| 前端展示 | 来源标记 | 含义 |
| --- | --- | --- |
| 命中标准问答 | `FAQ` | 直接返回知识库里的标准答案 |
| 模型生成 | `GENERATED` | 未命中标准问答，模型基于召回内容作答 |
| 闲聊 | `CHITCHAT` | 判定为寒暄，走固定话术 |
| 兜底 | `FALLBACK` | 召回不足且未生成，返回兜底话术 |
| 安全拦截 | `REJECTED` | 命中敏感词或护栏 |

同时显示耗时、召回条数、候选问题与 `traceId`；`traceId` 可直接用于 `/openapi/v1/qa/feedback` 提交反馈。

## 常见错误提示

| 平台码 | 界面提示方向 |
| --- | --- |
| `AUTH401` | 签名不一致，检查 app_secret 是否被轮换 |
| `AUTH402` | 请求时间与服务器偏差过大 |
| `AUTH403` | 来源 IP 不在白名单 |
| `TENANT403/TENANT429` | 租户停用或配额超限 |

Executa 已把上述情况翻译成可自查的中文提示，不用去翻平台日志。

## 本地开发

```bash
npm i -g @anna-ai/cli        # 提供 anna-app 命令
anna-app doctor              # 必需项应全绿；uv 缺失时先装 uv
anna-app dev --no-llm        # 本地 harness，默认 http://localhost:5180/
```

`--no-llm` 只关掉 Anna 的 LLM 桥（本 App 不用它），Executa 与 host_api 链路照常工作。未登录也能跑，便于离线联调。

## 校验与发布

```bash
anna-app validate --strict   # 当前已通过（schema 4）
anna-app apps publish        # 需要先 anna-app login --host <nexus-url>
```

发布二进制版本时，`executa.json` 的 `distribution.profiles.binary.binary_artifacts.linux-x86_64`
指向 `dist/faq-platform-assistant-<version>-linux-x86_64.tar.gz`，入口为同名可执行文件，由 PyInstaller 在 Linux 环境构建。

## 边界

- 只读问答：不做知识库增删改、不做会话管理后台。
- 单轮问答：`session_id` 只做透传，多轮上下文由 FAQ Platform 侧决定。
- 一个问题一次调用，`top_k` 可选，默认取租户配置。

## 目录

```
anna-app/
├── app.json
├── manifest.json
├── bundle/            # index.html / app.css / app.js
└── executas/
    └── faq-platform-assistant/
        ├── executa.json
        ├── pyproject.toml
        └── faq_platform_assistant_plugin.py
```
