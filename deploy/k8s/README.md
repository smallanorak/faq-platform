# 在 Kubernetes 上跑 FAQ Platform

单副本最小清单，目标是"能在集群里起来、能被探活、能被打指标"，不是生产高可用方案。

## 前置条件

- 集群里已有 MySQL 8.0（库名 `faq_platform`，字符集 `utf8mb4`），地址按实际改 `configmap.yaml` 里的 `FAQ_DB_URL`
- 本地已构建镜像并推到集群可拉取的仓库，或直接 `docker build -t faq-platform:0.1.0 .` 后 `kind load` / `minikube image load`

```bash
docker build -f docker/Dockerfile -t faq-platform:0.1.0 .
```

## 部署

```bash
kubectl apply -f deploy/k8s/namespace.yaml
kubectl apply -f deploy/k8s/configmap.yaml
# 先按 secret.example.yaml 顶部的命令创建真实 Secret，再继续
kubectl apply -f deploy/k8s/deployment.yaml

kubectl -n faq-platform rollout status deploy/faq-platform
kubectl -n faq-platform port-forward svc/faq-platform 8080:80
```

打开 <http://127.0.0.1:8080/admin.html>，用 Secret 里的 `FAQ_ADMIN_TOKEN` 登录。

## 探针与指标

| 端点 | 用途 |
| --- | --- |
| `/actuator/health/liveness` | 进程是否卡死，失败触发重启 |
| `/actuator/health/readiness` | 能否接流量（含 DB 连通性） |
| `/actuator/prometheus` | Prometheus 抓取端点 |

自定义指标：

- `faq_qa_requests_total{source="FAQ\|GENERATED\|FALLBACK\|REJECTED"}`
- `faq_qa_latency_seconds`（Timer，含 `_count` / `_sum` / bucket）
- `faq_webhook_delivery{status="PENDING\|FAILED"}`（Gauge，直接查表得到，进程重启不丢）

抓取配置示例：

```yaml
scrape_configs:
  - job_name: faq-platform
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["faq-platform.faq-platform.svc.cluster.local:80"]
```

建议告警：`faq_webhook_delivery{status="PENDING"} > 100` 持续 10 分钟（投递积压），`rate(faq_qa_requests_total{source="REJECTED"}[5m])` 突增（签名或限流异常）。

## 扩副本前必须先做的两件事

1. `FAQ_OPENAPI_STORE=redis`，让 nonce 与限流跨副本共享。内存实现是进程内的，两台机器各算各的——同一个签名能在第二台上重放一次，限流也会被放大成 N 倍。
2. `FAQ_CLUSTER_ENABLED=true` 并部署 Redis，让 FAQ 变更通过 `faq:index:invalidate` 广播到其它实例（按 faqId 精确失效）；同时给每个 Pod 配不同的 `FAQ_INSTANCE_ID`，否则雪花节点号可能撞车，同一毫秒内生成重复 ID。

WebHook 投递**不需要额外改造**：发送前用 `UPDATE ... WHERE id = ? AND status = 'PENDING'` 把记录抢占成 `SENDING`，只有影响行数为 1 的实例真正发 HTTP，其余实例跳过；持有者崩溃后按 `locked_at` 租约（`max(60s, 单次超时 × 3)`）回收成 `PENDING` 重新排队，不会永久卡死。

在此之前请保持 `replicas: 1`。
