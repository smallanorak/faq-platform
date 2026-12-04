# Java 接入客户端

一个可以直接放进项目里用的客户端，不是演示脚本。**零依赖**：只用 JDK 自带的 `HttpClient` 与 `javax.crypto`，JDK 17 编译即可。

包含：连接复用、请求超时、按错误类型退避重试、`Idempotency-Key` 封装、错误码枚举化。

## 文件

| 文件 | 作用 |
| --- | --- |
| `FaqClient.java` | 客户端本体：签名、发送、重试、幂等、错误封装 |
| `Example.java` | 调用示例：提问 → 反馈 → 幂等复放 |
| `run.cmd` | Windows 一键编译 + 运行 |

## 运行

```bat
:: Windows
run.cmd "怎么重置密码"
```

```bash
# Linux / macOS
javac -encoding UTF-8 -d out FaqClient.java Example.java
java -cp out Example "怎么重置密码"
```

**为什么不能再用 `java Example.java` 了**：JDK 的单文件源码启动模式只编译指定的那一个文件，不会连带编译同目录的 `FaqClient.java`，会报 `找不到符号 FaqClient`；`--source-path` 在单文件模式下也不被接受。多文件就必须走 `javac`。

**`-encoding UTF-8` 不能省**：Windows 上 `javac` 默认按 GBK 读源文件，源码里有中文注释就会直接报「编码 GBK 的不可映射字符」。这不是代码问题，是平台默认编码问题。

环境变量：

| 变量 | 默认值 |
| --- | --- |
| `FAQ_BASE_URL` | `http://localhost:8080` |
| `FAQ_APP_ID` | `demo-app` |
| `FAQ_APP_SECRET` | `demo-secret-please-change` |

实测输出：

```
问     : 怎么重置密码
来源   : FALLBACK   (FAQ=命中 / GENERATED=生成 / FALLBACK=兜底 / REJECTED=拦截)
答案   : 这个问题我暂时没有答案，已为你转接人工客服。
耗时   : 2 ms
traceId: 387229397216923648
反馈   : 已提交（useful=true）
幂等   : key=example-2087736054 → 两次返回同一 traceId，重复请求被服务端吸收
```

## 客户端行为

```java
try (FaqClient client = new FaqClient(baseUrl, appId, appSecret)) {
    FaqClient.AskResult r = client.ask("怎么重置密码");          // 自动生成幂等键
    client.feedback(r.traceId(), null, true, "答案有帮助");

    // 需要自己控制幂等（比如订单号、会话轮次）就显式传
    client.ask("怎么重置密码", "session-42-turn-3");
}
```

`new FaqClient(baseUrl, appId, appSecret, Duration.ofSeconds(5), 3, 200L)` 可配超时、最多尝试次数、退避基数。第 n 次重试等待 `200 * 2^(n-1)` 毫秒。

### 重试：按业务码判断，不按 HTTP 状态

| 情况 | 是否重试 | 原因 |
| --- | --- | --- |
| `NETWORK`（连接失败、读超时） | 是 | 网络抖动，重发大概率能成 |
| `SYS500` / `PLUGIN503` | 是 | 服务端临时故障 |
| `RATE429` | 是 | 触发限流，退避后重试有意义 |
| `IDEMPOTENT409` | 是 | 服务端明确要求「用同一个键重试」 |
| `TENANT429` | **否** | HTTP 429，但语义是「配额已用尽」，重试无解 |
| `AUTH401/402/403` | **否** | 签名、时间戳、nonce 问题，重试只会刷日志 |
| `PARAM400` / `FAQ409` | 否 | 请求本身有问题 |

`TENANT429` 和 `IDEMPOTENT409` 是这里最容易做错的两个：一个状态码像可重试其实不能，一个状态码像不可重试其实必须。只看 HTTP 状态会两条都判断反。

### 重试时换什么、不换什么

- **`X-Nonce` 要换新**。它是防重放的一次性凭证，复用会被判 `AUTH403`。
- **`Idempotency-Key` 必须保持不变**。保持不变，服务端才把重发识别成同一个操作，不会记两次调用。
- **`X-Timestamp` 要重取**。重试可能跨过 300 秒容差。

这三条是「重试」和「幂等」能同时成立的前提，代码里逐条注释了。

### 连接复用

`HttpClient` 内部持有连接池，一个客户端实例复用到进程结束即可。每次请求 `HttpClient.newBuilder().build()` 是常见写法，但它会让连接池失效、每请求一次 TCP + TLS 握手。

## 签名规则

签名串固定六段，换行连接：

```
appId + "\n" + method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + body
```

- `HmacSHA256`，密钥为 `appSecret`，输出**小写十六进制**。
- 请求头：`X-App-Id`、`X-Timestamp`、`X-Nonce`、`X-Signature`。
- `timestamp` 10 位秒或 13 位毫秒均可，容差默认 300 秒。
- `nonce` 每次不同，去重窗口默认 5 分钟；多实例部署需 Redis 存储。
- `path` 取请求 URI，**不含查询串**，**不做尾部斜杠归一化**（`/x` 与 `/x/` 是两个签名）。
- `body` 必须是实际发出的那个字符串。先签名再让 JSON 库重新序列化（字段顺序、空格变化）就会验签失败。

## 常见错误

下表「返回码」是响应体里的 `code` 字段实际值（不是枚举名）。

| 返回码 | HTTP | 含义 | 处理 |
| --- | --- | --- | --- |
| `AUTH401` | 401 | 签名校验失败 | 打印参与签名的原始串逐段比对，多数是 body 被重新序列化或 path 带了 `?` |
| `AUTH402` | 401 | 时间戳超出 300 秒容差 | 校准时钟，或调大 `FAQ_OPENAPI_TIMESTAMP_TOLERANCE` |
| `AUTH403` | 401 | nonce 重复 | nonce 用 UUID，不要写死 |
| `TENANT403` | 403 | 租户被停用 | 平台端「租户管理」把状态改回启用 |
| `TENANT429` | 429 | 租户配额用尽 | 平台端「改配额」调大 `maxFaq` / `maxQps` |
| `RATE429` | 429 | 超过应用 QPS | 降低并发 |
| `IDEMPOTENT409` | 409 | 相同幂等键的请求还在处理 | 用同一个键重试（客户端已自动做） |
| `PARAM400` | 400 | 参数校验失败 | 检查 `question` 非空、长度上限 |
| `FAQ409` | 409 | 同租户已存在相同问题 | 只在写 FAQ 时出现，提问不受影响 |

实测：密钥填错时立刻返回 `[AUTH401] HTTP 401：签名校验失败`，不重试；地址不通时退避重试满 3 次后抛 `[NETWORK]`。

## 还差什么才叫 SDK

这个客户端解决了「可用」，但离发布到 Maven Central 还有一段：

1. **DTO 与 JSON**：现在用正则从响应里取扁平字段（够用、零依赖），正式 SDK 应该用 Jackson 绑定完整模型，并把 `hits[]` 解出来。
2. **工程化**：`pom.xml`、`module-info.java`、javadoc jar、sources jar、GPG 签名、Central Portal 发布流程。
3. **可观测**：请求耗时埋点、`traceId` 透传进日志 MDC、可选 Micrometer 指标。
4. **兼容性契约**：服务端错误码增删时客户端的处理策略（未知 code 应降级为普通异常而不是崩溃），以及版本兼容矩阵。

### 这四项在 `sdk/faq-client` 里的进度

1. ✅ 已做 —— Jackson 绑定 `AskResult` / `Hit` / `AskPayload`，`hits[]` 是 `List<Hit>`。
2. 🟡 一半 —— `pom.xml`、sources/javadoc/GPG 插件齐了（在 `release` profile 里），`module-info.java` 没加，Central 尚未真正发布。
3. ❌ 未做。
4. 🟡 一半 —— 未知 `code` 不崩溃（`FaqException.code()` 是字符串），但没有版本兼容矩阵。

也就是说，**想直接用就去 `sdk/faq-client`；想理解签名串怎么来的、重试为什么这么判，就留在这个目录**。这个目录不会删，它是契约的教学副本。
