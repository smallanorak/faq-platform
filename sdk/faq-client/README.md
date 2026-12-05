# faq-client

FAQ Platform 的官方 Java 客户端。**这不是示例脚本**：它有自己的 Maven 坐标、DTO 模型和单测，`mvn install` 之后可以直接被别人当依赖引。

```xml
<dependency>
  <groupId>com.faqplatform</groupId>
  <artifactId>faq-client</artifactId>
  <version>0.2.1</version>
</dependency>
```

JDK 17+。运行时依赖只有 `jackson-databind`。

## 和 `examples/java-signature` 什么关系

两份实现，目的不同，暂时都保留：

| | `examples/java-signature` | `sdk/faq-client` |
| --- | --- | --- |
| 依赖 | 零依赖，单个 `.java` 文件 | Jackson，标准 Maven 工程 |
| 解析 | 正则抠字段 | Jackson 绑定 DTO |
| 用途 | 从零理解签名与重试，`javac` 三个文件就能跑 | 真接进项目 |
| 发布 | 不发布 | 准备发布 |

示例版是「读懂契约」的教学版，SDK 是「拿来就用」的工程版。二者的签名算法、重试策略、错误封装完全一致。

## 用法

```java
try (FaqClient client = FaqClient.builder()
        .baseUrl("http://localhost:8080")
        .appId("demo-app")
        .appSecret("demo-secret-please-change")
        .build()) {

    AskResult r = client.ask("怎么重置密码");                 // 自动生成幂等键
    println(r.source());        // FAQ / GENERATED / FALLBACK / REJECTED
    println(r.answer());
    println(r.hitFaq());        // 是否命中 FAQ
    r.hits().forEach(h -> println(h.faqId() + " " + h.score() + " " + h.matchedBy()));

    client.feedback(r.traceId(), null, true, "答案有帮助");

    // 自己控制幂等（订单号、会话轮次）就显式传
    client.ask("怎么重置密码", "session-42-turn-3");
}
```

`FaqClient` 实现了 `AutoCloseable`，`close()` 会关掉底层 `HttpClient` 的线程池。一个实例复用到进程结束。

可配项：

| Builder 方法 | 默认 | 说明 |
| --- | --- | --- |
| `baseUrl` | 必填 | 不带 `/openapi`，尾部斜杠会自动去掉 |
| `appId` / `appSecret` | 必填 | 开放平台凭据 |
| `requestTimeout` | 5s | 单次请求超时（含连接） |
| `maxAttempts` | 3 | 含首次，`1` 表示不重试 |
| `backoffMillis` | 200 | 第 n 次重试等待 `backoff * 2^(n-1)`，封顶 2s |

缺 `baseUrl`/`appId`/`appSecret` 在 `build()` 阶段就抛 `IllegalArgumentException`，不会拖到第一次请求。

## 重试

按**业务码**判断，不按 HTTP 状态。两个反直觉的点：

| 情况 | 重试 | 原因 |
| --- | --- | --- |
| `IDEMPOTENT409` | **是** | HTTP 409，但服务端语义是「用同一个键再来」 |
| `TENANT429` | **否** | HTTP 429，但语义是「配额已用尽」，重试无解 |

完整表见 `examples/java-signature/README.md`，两个版本共用同一套策略，`FaqClientTest` 里逐条固化。

重试三原则：`X-Nonce` 换新、`Idempotency-Key` 不变、`X-Timestamp` 重取。切换 `nonce` 后签名必须重算——`retriesIdempotentInProgress` 和 `rotatesNonceButKeepsIdempotencyKey` 两条单测就是守这个的。

## 错误处理

```java
try {
    client.ask("...");
} catch (FaqException e) {
    e.code();        // "AUTH401" / "SYS500" / "NETWORK" ...
    e.httpStatus();  // 网络异常时是 -1
    e.retryable();   // 客户端已重试过，仍然失败；这里告诉你这类错误重试有没有意义
}
```

未知 `code` 不崩溃：`FaqException` 原样带着字符串，调用方按前缀自己判即可。这也是兼容性契约的一部分——服务端新增错误码不会让老客户端抛 `NullPointerException`。

## 构建与测试

```bash
mvn -o test        # 15 项单测，用 com.sun.net.httpserver 起假服务端，不依赖真实服务
mvn -o package     # 产出 target/faq-client-0.2.1.jar
mvn -o install     # 装到本地仓库，供其他工程引用
```

单测覆盖：签名可被独立复算、DTO 解析、幂等键透传与自动生成、尾斜杠、`AUTH401` 不重试、`SYS500` 重试成功、打满 `maxAttempts`、`IDEMPOTENT409` 重试、`TENANT429` 不重试、重试换 nonce 保持 key、网络异常、反馈体省略空字段、builder 校验、空问题不发请求。

**离线构建注意事项**：`<profile id="release">` 里的 `maven-source-plugin` / `maven-javadoc-plugin` / `maven-gpg-plugin` 在离线仓库里没有，所以只在不激活的 profile 里。不要把它们挪进 `<build>`，否则 `mvn -o` 直接失败。

## 发布到 Maven Central

需要四件外部东西，都不在仓库里：

1. **GPG 密钥**（`gpg --gen-key`，公钥推到 `keys.openpgp.org`，私钥口令进 `~/.m2/settings.xml` 的 `<server id="gpg.passphrase">`）
2. **Central Portal 账号** + 已验证的 `com.faqplatform` namespace（或换成自己的域名）
3. **Portal token**，写进 `settings.xml` 的 `<server id="central">`
4. **联网**（这一步 offline 必失败，插件本身要下载）

流程：

```bash
mvn -Prelease clean deploy
```

`release` profile 会额外产出 `-sources.jar`、`-javadoc.jar` 并对全部构件做 GPG 签名——Central 硬性要求这三样齐全、签名可验证。`javadoc` 关了 `doclint`（`-Xdoclint:none`），因为中文注释里带 `<` `>` 的会报错。

**`pom.xml` 里 `distributionManagement` 是注释状态，故意留空**。真发之前必须选一条路，否则 `deploy` 会打到一个不存在的地址上报错：

- **A. 新版 Central Portal**：加 `org.sonatype.central:central-publishing-maven-plugin`，`settings.xml` 配 `<server id="central">` 用 Portal token。这条不需要 `distributionManagement`。
- **B. 私有 Nexus / 老 OSSRH**：把 pom 末尾注释里那段 `distributionManagement` 取消注释，`url` 换成自己的仓库。

不打算发布也完全可用：`mvn install` 之后同一台机器上的工程就能依赖，或者直接把 jar 塞进 `lib/`。私有 Nexus 只需要 `distributionManagement` 指向它、跳过 GPG。

## 还没做

- `module-info.java`（JPMS）。JDK 17 上不加也能用，加了会限制下游的反射式框架。
- 可观测：没有埋点、没有 Micrometer 指标、`traceId` 也不自动进 MDC。
- 版本兼容矩阵。目前只有 0.2.1，服务端接口本身也没有版本化。
- 重试没做抖动（jitter）。多客户端同时重试会同步打过来，高并发下建议在 `backoffMillis` 之外自己加随机。
