# Java 接入示例

一个跑通「签名 → 提问 → 反馈」的最小工程。**零依赖、无需 Maven**：只用 JDK 自带的 `HttpClient` 和 `javax.crypto`，JDK 17 可以直接单文件运行。

## 前置条件

1. 服务已启动（`http://localhost:8080`，`/actuator/health` 返回 `UP`）。
2. 有一个可用的接入凭据。仓库默认配置里的演示凭据是：

| 项 | 值 |
| --- | --- |
| appId | `demo-app` |
| appSecret | `demo-secret-please-change`（可用环境变量 `FAQ_DEMO_APP_SECRET` 覆盖） |
| tenantId | `1` |

生产环境请用平台端签发凭据（`POST /api/v1/platform/app`），拿签发结果里的 `appSecret` 跑本例。

## 运行

```bash
cd examples/java-signature

# 用默认凭据问一句
java Example.java "怎么重置密码"

# 指定地址与凭据（Linux / macOS）
FAQ_BASE_URL=http://192.168.1.20:8080 \
FAQ_APP_ID=demo-app \
FAQ_APP_SECRET=你的密钥 \
java Example.java "忘记密码了怎么办"

# PowerShell
$env:FAQ_BASE_URL="http://192.168.1.20:8080"
$env:FAQ_APP_SECRET="你的密钥"
java Example.java "忘记密码了怎么办"
```

预期输出：

```
问     : 怎么重置密码
来源   : FAQ   (FAQ=命中 / GENERATED=生成 / FALLBACK=兜底 / REJECTED=拦截)
答案   : 在登录页点击「忘记密码」，输入注册邮箱，系统会发送重置链接…
traceId: 387224405640503296
反馈   : 已提交（useful=true），负反馈会出现在管理台「未命中待办」
```

`来源` 是 `FALLBACK` 说明没命中——这正好是「未命中待办」页签要处理的那类问题，可以把这个问法转成 FAQ 草稿。

## 签名规则

签名串固定六段，用换行连接：

```
appId + "\n" + method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + body
```

- 算法 `HmacSHA256`，密钥是 `appSecret`，输出**小写十六进制**。
- 请求头：`X-App-Id`、`X-Timestamp`、`X-Nonce`、`X-Signature`。
- `timestamp` 秒（10 位）或毫秒（13 位）都接受，容差默认 300 秒。
- `nonce` 每次必须不同，去重窗口默认 5 分钟，多实例部署要用 Redis 存储。

四个最容易踩的坑，示例代码里都有对应注释：

1. **`path` 不含查询串**，也不做尾部斜杠归一化：`/x` 与 `/x/` 是两个签名。
2. **`body` 必须是实际发送的那个字符串**。先签名再让 JSON 库重新序列化（字段顺序、空格变了）就会验签失败。
3. **`method` 与 `path` 参与签名**，不能拿 A 接口的签名去请求 B 接口。
4. **机器时钟要准**。时间戳超出容差直接 `AUTH_TIMESTAMP_EXPIRED`，容器里没配 NTP 时经常踩。

## 常见错误

| 返回码 | 原因 | 处理 |
| --- | --- | --- |
| `AUTH_SIGN_INVALID` | 签名串某一段不一致（最常见是 body 被重新序列化、path 带了 `?a=1`） | 打印出参与签名的原始字符串逐段比对 |
| `AUTH_TIMESTAMP_EXPIRED` | 客户端与服务端时钟偏差超过 300 秒 | 对时，或调大 `FAQ_OPENAPI_TIMESTAMP_TOLERANCE` |
| `AUTH_NONCE_REPLAY` | 同一个 nonce 用了第二次 | nonce 用 UUID，不要复用固定值 |
| `AUTH_RATE_LIMITED` | 超过应用 / 租户 QPS | 降低并发，或调大 `max_qps` |
| `TENANT_INACTIVE` | 租户被停用或凭据过期 | 平台端检查租户状态与凭据 `expires_at` |

## 用 SDK 之前

这个示例就是"官方 SDK 应该长什么样"的最小版本：签名、发送、错误判断、反馈闭环。如果要在项目里落地，建议把 `sign()` 与 `post()` 抽成两个工具类，再加上重试与 `Idempotency-Key`（`/qa/ask` 与 `/qa/feedback` 都支持，键空间按应用 + 端点隔离）。
