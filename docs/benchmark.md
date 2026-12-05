# Benchmark：单机、单接口

这份文档记录的是**本机跑出来的数字**，不是估算，也不是「理想机房」的推算。

先说清楚环境差异：**机器不是 4 核 8G**。实测环境是 6 核 12 线程、13.8 GB 内存的笔记本（AMD Ryzen 5 5600U），
应用、MySQL、Redis 全部跑在同一台机器上，压测客户端也在同一台机器上跟服务端抢 CPU。
换句话说，下面每个数字都比「干净的单机 4C8G」更差，可以当下界用。

## 环境

| 项 | 值 |
|---|---|
| CPU | AMD Ryzen 5 5600U，6 核 12 线程 |
| 内存 | 13.8 GB（压测时可用约 4.1 GB） |
| OS | Windows 11 |
| JDK | Temurin 17 |
| 应用 | `faq-platform-server.jar` 0.2.0，默认堆（约 5 GB 上限），未调优 |
| MySQL | 8.x 本机，`innodb_buffer_pool` 默认 |
| Redis | 本机，单实例，集群模式开启（`FAQ_CLUSTER_ENABLED=true`、`FAQ_OPENAPI_STORE=redis`） |
| 召回插件 | `memory`（字符二元组 Jaccard，`min-score` 默认） |
| 限流 | 压测期间把租户配额调到 90000，避免 429 干扰测量 |
| 接口 | `POST /openapi/v1/qa/ask` 全链路：签名 → 防重放 → 限流 → 召回 → 组装 → 落库 |

## 方法

`scripts/bench/Bench.java`，零依赖，签名逻辑直接复用 `examples/java-signature/FaqClient.java`（压测脚本自己算错签名，测出来的数字没有意义）。

- 预热 20 次再开始计时
- 每线程独立缓冲，避免压测自己的锁竞争污染延迟
- 延迟按客户端侧 RTT 统计，含签名字符串拼接与 HTTP 往返

## 结果

### 规模对比（8 线程 × 20 秒）

| FAQ 条数 | 成功请求 | QPS | P50 | P95 | P99 | P999 | max |
|---|---|---|---|---|---|---|---|
| 4 条（demo 数据） | 23,972 | **1,199** | 4.9 ms | 16.3 ms | **25.4 ms** | 42.8 ms | 75.8 ms |
| 100,000 条 | 2,235 | **111.8** | 66.0 ms | 109.9 ms | **127.6 ms** | 148.5 ms | 158.7 ms |
| 1,000,000 条 | — | *外推 ~11* | — | — | *外推 ~1.2 s* | — | — |

两次实测都是 0 失败。第三行是外推，不是实测，原因见下。

### 单线程（看清单次召回成本）

10 万条、1 线程 × 3 秒：19 QPS，P50 49.3 ms，P95 70.2 ms，P99 86.3 ms。
单线程下 QPS 与「1 / P50」基本吻合，说明瓶颈在服务端的召回计算，不在并发调度。

### 内存占用（RSS）

| 时点 | RSS |
|---|---|
| 启动完成，未查询任何租户 | 279 MB |
| 首次查询 10 万条租户（惰性建索引） | 791 MB |
| 10 万条压测跑完 | 1,024 MB |

10 万条 FAQ 的索引约 500–700 MB：每条问题要存一份字符二元组集合（20 字的问题 ≈ 19 个二元组），
外加 `Entry` 对象与 `ArrayList` 的扩容余量。

## 怎么读这组数字

**1. 千级以内，内存插件很够用。** 4 条数据下 1,199 QPS、P99 25 ms，瓶颈已经不在召回，
而在签名校验、Redis 限流与调用日志落库这几步固定开销上。

**2. 十万级开始掉一个数量级。** 111.8 QPS 不是框架变慢，是 `TenantIndex.search` 每次要把 10 万条全扫一遍算 Jaccard：

```java
for (List<Entry> group : byFaqId.values()) {   // O(N)，每条都要算集合交集
    for (Entry entry : group) {
        double score = score(normalized, queryGrams, entry);
        ...
    }
}
```

这是刻意的设计取舍——Lite 模式的定位是「千级 FAQ、零外部依赖」，用简单换部署成本。
但它在十万级就已经掉到百 QPS 量级，再往上没有意义。

**3. 百万级内存插件跑不动，这是 es-search 存在的理由。** 按实测线性外推：QPS 约 11、P99 约 1.2 秒、
堆占用 5 GB 以上。本机可用内存 4.1 GB，**根本建不起 100 万条的索引**——不是慢，是起不来。
这也是没有实测这一行的原因，而不是数字不好看。

同样的 100 万条换到 `es-search`：召回交给 ES 的倒排索引，应用侧只持有 HTTP 连接，
堆占用回到 300 MB 量级，延迟由 ES 的 `top_k` 检索决定（通常个位数到几十毫秒）。
`docker/docker-compose-es.yml` 就是给这个场景准备的。

**4. 单机部署的真实上限。** 在 6 核机器上、MySQL 与 Redis 同机的情况下，
千级 FAQ 的合理预期是 **千 QPS 级**；到 4C8G 的干净机器上，数据库和 Redis 单独部署，
这个数字还会更高。文档里不写「十万 QPS」这种数字，因为那需要另一套硬件。

## 复现

```bash
# 1. 编译（注意 -encoding UTF-8，源码里有中文注释）
javac -encoding UTF-8 -d out examples/java-signature/FaqClient.java scripts/bench/Bench.java

# 2. 跑（默认 8 线程 20 秒）
java -cp out Bench \
  --base http://127.0.0.1:8080 \
  --app demo-app --secret demo-secret-please-change \
  --threads 8 --seconds 20 --question "如何重置密码"

# 3. 堆占用另取
curl -s http://127.0.0.1:8080/actuator/metrics/jvm.memory.used
```

压测前记得把租户 `max_qps` 调高，否则测到的只是限流器的上限（默认 20，我们第一轮就踩了这个坑）。
