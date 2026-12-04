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

## 扩副本前必须先做的三件事

1. WebHook 投递扫描加原子占用（`PENDING → SENDING` 的条件更新），否则多副本重复投递；
2. `FAQ_OPENAPI_STORE=redis`，让 nonce 与限流跨副本共享；
3. `FAQ_CLUSTER_ENABLED=true` 并部署 Redis，避免本地缓存与统计聚合各自为政。

在此之前请保持 `replicas: 1`。
