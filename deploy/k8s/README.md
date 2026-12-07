# 在 Kubernetes 上跑 FAQ Platform

清单按 Kustomize 分层：

```text
deploy/k8s/
  base/                 # 单副本、开发配置
  overlays/dev/         # 本地/测试集群
  overlays/prod/        # 2 副本 + HPA/PDB/NetworkPolicy + prod 开关
```

## 前置条件

- 集群已有 MySQL 8.0（库名 `faq_platform`，字符集 `utf8mb4`）与 Redis；地址按实际改 `base/configmap.yaml`
- 镜像 tag 必须与根 `pom.xml` 版本一致，例如 `faq-platform:0.5.0`
- 生产 Secret 用 External Secrets / Sealed Secrets / Vault 注入，禁止直接使用 `base/secret.example.yaml`

```bash
docker build -f docker/Dockerfile -t faq-platform:0.5.0 .
```

## 部署

开发环境：

```bash
kubectl apply -k deploy/k8s/overlays/dev
kubectl -n faq-platform rollout status deploy/faq-platform
kubectl -n faq-platform port-forward svc/faq-platform 8080:80
```

生产环境：

```bash
# 先把 overlays/prod/configmap-patch.yaml 里的 FAQ_TRUSTED_PROXIES 与
# networkpolicy.yaml 里的节点网段改成集群实际值
scripts/k8s-preflight.sh prod
kubectl apply -k deploy/k8s/overlays/prod
kubectl -n faq-platform rollout status deploy/faq-platform
```

prod overlay 会强制：`SPRING_PROFILES_ACTIVE=prod`、2 副本、Redis 共享 OpenAPI 状态与登录限流、关闭管理台/短信 mock/验证码日志/沙箱支付。

生产 Secret 至少要提供以下键（值均需 24 位以上随机串，除非注明）：

```text
FAQ_DB_PASSWORD
FAQ_ADMIN_TOKEN
FAQ_PLATFORM_TOKEN
FAQ_DEMO_APP_SECRET          # 默认开放接口 demo-app 的密钥
FAQ_APP_SECRET_KEY           # 64 位 hex，凭据加密与 OpenAPI 签名
FAQ_CONSOLE_PHONE_PEPPER
FAQ_CONSOLE_SECRET_KEY
FAQ_CONSOLE_SMS_TOKEN        # 真实短信网关令牌
```

`FAQ_CONSOLE_SMS_URL` 放在 `configmap-patch.yaml`，指向真实短信网关；`mock-enabled=false` 且 URL 为空时服务会拒绝启动。`base/secret.example.yaml` 只是字段示例，prod 禁止引用，preflight 会拦截。

## 端口与探针

| 端口 | 用途 | 暴露范围 |
| --- | --- | --- |
| 8080 | 业务 API、管理台、挂件 | Service 只暴露该端口 |
| 8081 | Actuator health/metrics/prometheus | 仅集群内；NetworkPolicy 只允许监控命名空间与节点网段 |

探针使用 8081：

| 端点 | 用途 |
| --- | --- |
| `/actuator/health/liveness` | 进程是否卡死，失败触发重启 |
| `/actuator/health/readiness` | 能否接流量（含 DB 连通性） |
| `/actuator/prometheus` | Prometheus 抓取端点 |

Prometheus 抓取示例：

```yaml
scrape_configs:
  - job_name: faq-platform
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["faq-platform.faq-platform.svc.cluster.local:8081"]
```

## 扩副本前提

prod overlay 已带 HPA/PDB/NetworkPolicy，但以下配置必须按集群实际情况确认：

1. `FAQ_OPENAPI_STORE=redis`，nonce 与开放接口限流跨副本共享。
2. `FAQ_CONSOLE_LOGIN_RATE_LIMIT_STORE=redis`，登录限流跨副本共享；prod 启动时强制校验。
3. `FAQ_CLUSTER_ENABLED=true`；prod overlay 已用 Pod 名注入 `FAQ_INSTANCE_ID`，避免雪花节点号撞车。
4. NetworkPolicy 的节点网段与 `FAQ_TRUSTED_PROXIES` 必须替换成实际 CIDR，否则探针可能被挡或 XFF 不被信任。

WebHook 投递通过 `UPDATE ... WHERE status='PENDING'` 抢占为 `SENDING`，多副本不会重复投递；持有者崩溃后按 `locked_at` 租约回收。

## 发布前检查

```bash
scripts/k8s-preflight.sh prod
```

脚本校验：镜像 tag 与 POM 版本一致、prod 开关、未引用示例 Secret、弱占位值、多副本配套资源；安装 `kubeconform` 后同时做 schema 校验。
