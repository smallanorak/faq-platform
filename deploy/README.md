# 部署方式总览

六条启动路径最终只产出两种东西：**fat jar** 和 **Linux 容器镜像**。选型取决于三件事：有没有容器运行时、要不要多实例、运维能否接受「进程 + systemd」。

## 先决条件（所有路径共有）

| 组件 | 是否必需 | 说明 |
| --- | --- | --- |
| JDK / JRE 17 | 必需 | 单测与本地开发用 JDK；运行只要 JRE |
| MySQL 8.0 | **必需** | 运行时只认 MySQL。`h2` 依赖是 `test` scope，`application.yml` 的 driver 硬编码为 `com.mysql.cj.jdbc.Driver`，**不支持「零依赖单文件」模式** |
| Redis 7 | 可选 | 多实例共享 nonce/限流、索引失效广播；单实例 `store=memory` 不连也能跑 |
| ES / 向量库 / 大模型 | 不需要 | 内置 `memory` 召回插件，`rerank` / `generate` 未装配 |

## 六条路径

| # | 路径 | 启动命令 | 适合 | 验证状态 |
| --- | --- | --- | --- | --- |
| 1 | 裸机 jar · Windows | `scripts/start-local.ps1` 或 `java -jar` | 本地开发、演示、Windows 客户现场 | 已验证 |
| 2 | 裸机 jar · Linux | `java -jar app.jar`（配 systemd，见下） | 没有 K8s 的 Linux 生产机 | 未端到端验证，产物与 #1 相同 |
| 3 | Docker 单容器 | `docker run -e ... faq-platform:local` | 已有容器平台但只用单实例 | 镜像已验证 |
| 4 | Compose 单机 | `docker compose -f docker-compose-lite.yml up -d --build` | 一台机器、需要一条命令启动全套组件 | 清单就绪，未整体验证 |
| 5 | Compose 多实例 | `docker-compose-cluster.yml` | 单机压测多副本、验证集群逻辑 | 清单就绪，未端到端验证 |
| 6 | Kubernetes | `kubectl apply -f deploy/k8s/*` | 已有集群、需要探针与指标 | 清单就绪，未在真实集群验证 |

路径 1 与 3 已端到端验证；路径 2、4、5、6 提供完整清单，尚未端到端验证，上线前需按自身环境验证一遍。

### 1 / 2 · 裸机 jar

```bash
# 构建（Linux / macOS / Windows 通用，产物同名）
mvn -pl faq-platform-server -am clean package -DskipTests

# 启动
java -jar faq-platform-server/target/faq-platform-server.jar
# 生产：加 profile，仓库内置的默认凭据会被拒绝启动
java -jar faq-platform-server/target/faq-platform-server.jar --spring.profiles.active=prod
```

Windows 上用 `scripts/start-local.ps1`（会自动读 `JAVA_HOME` / `MAVEN_HOME`，支持 `-Port`、`-Rebuild`）；演示场景用 `scripts/demo-up.ps1`，它额外等就绪并打开演示页。

> **Windows 打包前必须先停服务**：`java -jar` 持有 jar，`spring-boot:repackage` 覆盖时抛 `PluginExecutionException`，Maven 的提示信息会把真实原因吞掉，表现为 `mvn test` 正常、`package` 在 server 模块失败。

### 3 · Docker 单容器

```bash
docker build -f docker/Dockerfile -t faq-platform:local .
docker run -d --name faq-app -p 8080:8080 \
  -e FAQ_DB_URL='jdbc:mysql://host:3306/faq_platform?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false' \
  -e FAQ_DB_USER=faq -e FAQ_DB_PASSWORD=xxx \
  -e FAQ_ADMIN_TOKEN=xxx -e FAQ_PLATFORM_TOKEN=xxx \
  faq-platform:local
```

镜像基于 `eclipse-temurin:17-jre`，以 `10001:10001` 非 root 运行，自带 `HEALTHCHECK`（30s 间隔、40s 启动宽限）。容器里没有 shell 工具，排查用 `docker exec -it --user root faq-app sh`。

### 4 / 5 · Compose

```bash
cd docker
docker compose -f docker-compose-lite.yml up -d --build      # MySQL + app
docker compose -f docker-compose-cluster.yml up -d --build   # MySQL + Redis + app1/app2 + Nginx
```

lite 对外 8080；cluster 对外也是 8080（Nginx 80），两个 app 实例不映射宿主机端口。多实例四个开关见 README「多实例部署」。

### 6 · Kubernetes

```bash
# 按 Kustomize 分层部署；prod 前先改 FAQ_TRUSTED_PROXIES 与 NetworkPolicy 节点网段
kubectl apply -k deploy/k8s/overlays/dev
kubectl -n faq-platform rollout status deploy/faq-platform
kubectl -n faq-platform port-forward svc/faq-platform 8080:80
```

`base/` 单副本、`overlays/dev` 开发配置、`overlays/prod` 2 副本 + HPA/PDB/NetworkPolicy。详细说明、Secret 清单与 Prometheus 抓取配置见 [k8s/README.md](k8s/README.md)。

## 裸机 + systemd（Linux 生产）

`systemd/` 下两个文件：

```bash
useradd --system --home /opt/faq-platform --shell /usr/sbin/nologin faq
mkdir -p /opt/faq-platform && chown faq:faq /opt/faq-platform
cp faq-platform-server.jar /opt/faq-platform/app.jar

mkdir -p /etc/faq-platform
cp deploy/systemd/faq-platform.env.example /etc/faq-platform/env
chown root:faq /etc/faq-platform/env && chmod 640 /etc/faq-platform/env
vi /etc/faq-platform/env            # 填数据库密码 + 三个令牌

cp deploy/systemd/faq-platform.service /etc/systemd/system/
chmod 644 /etc/systemd/system/faq-platform.service   # 带执行位 systemd 会警告；先自检：
systemd-analyze verify /etc/systemd/system/faq-platform.service
systemctl daemon-reload
systemctl enable --now faq-platform
journalctl -u faq-platform -f
```

以下配置项的作用并不直观：

- `ExecStart=/bin/sh -c 'exec /usr/bin/java $JAVA_OPTS ...'`：systemd 不做变量展开，`$JAVA_OPTS` 必须由 shell 拆词；`exec` 让 JVM 成为 1 号进程，否则 SIGTERM 只杀掉 shell，JVM 变孤儿进程，优雅停机不生效。
- `SuccessExitStatus=143`：JVM 正常响应 SIGTERM 时退出码是 143，不写这条 systemd 会认为失败并触发重启循环。
- `EnvironmentFile` 在后、`Environment=` 在前：同名键后者覆盖前者，`JAVA_OPTS` 才能被 env 文件调整。
- `ProtectSystem=strict` + 只读文件系统：日志默认走 journald 不需要额外目录；要把日志落盘得先 `mkdir` 再放开 `ReadWritePaths`，目录不存在会让单元直接启动失败。

升级只需要覆盖 `app.jar` 再 `systemctl restart faq-platform`：Flyway 会在启动时自动向前迁移。

## 生产 checklist

1. 默认值必须换掉：`FAQ_ADMIN_TOKEN`、`FAQ_PLATFORM_TOKEN`、`FAQ_DEMO_APP_SECRET`、`FAQ_CONSOLE_PHONE_PEPPER`、`FAQ_CONSOLE_SECRET_KEY`；开了 `prod` 还留着弱值，启动会被 `SecurityBaselineCheck` 直接拒绝（这是故意的，不是 bug）。
2. 生成主密钥 `openssl rand -hex 32` 填给 `FAQ_APP_SECRET_KEY`，之后才能从平台端签发/轮换接入凭据。
3. 按需关暴露面：`SPRINGDOC_API_DOCS_ENABLED=false`（接口文档）、`FAQ_ADMIN_UI_ENABLED=false`（管理台静态页）。管理台只是页面，关了接口仍可用。
4. 升级前跑一次 `scripts/backup.ps1`（Windows）或 `mysqldump --single-transaction`：Flyway 只向前，没有自动回滚。
5. 探活接 `127.0.0.1:8081/actuator/health`，指标接 `127.0.0.1:8081/actuator/prometheus`；管理端口默认只监听本机，K8s 内由 NetworkPolicy 限制。告警看 `faq_webhook_delivery{status="PENDING"}` 与 `faq_qa_requests_total{source="REJECTED"}`。
6. `prod` 已强制 Redis（OpenAPI nonce + 登录限流），单机也必须装；多实例另需 `FAQ_CLUSTER_ENABLED=true` 与不同 `FAQ_INSTANCE_ID`。前置网关时配 `FAQ_TRUSTED_PROXIES`，否则登录/短信限流只看直连 IP。
7. 生产短信必须设 `FAQ_CONSOLE_SMS_MOCK_ENABLED=false` 并提供 `FAQ_CONSOLE_SMS_URL`；关闭 mock 但 URL 为空会启动失败。
8. MySQL 建议 8.0 / 8.4 LTS。已在 MySQL 26.10 上验证，Flyway 10.10 会打印「版本比支持的新」警告，迁移本身正常。

## 常见问题

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `package` 在 server 模块失败，提示看帮助文档 | jar 被运行中的进程占用（Windows） | 先停服务再打包 |
| 启动即失败：`检测到默认凭据或不安全开关` | 开了 `prod` 但没覆盖默认令牌/密钥或没关 mock | 看日志列出的配置键，补 `FAQ_ADMIN_TOKEN` / `FAQ_PLATFORM_TOKEN` / `FAQ_DEMO_APP_SECRET` / `FAQ_CONSOLE_PHONE_PEPPER` / `FAQ_CONSOLE_SECRET_KEY`，并关 mock、开 Redis |
| 换机器后统计口径偏了 8 小时 | 宿主机时区不是 Asia/Shanghai | 容器已固定 `TZ`；裸机部署在 systemd 里加 `Environment=TZ=Asia/Shanghai` |
| 多副本下同一签名能重放两次 | `store=memory` 是进程内的 | `FAQ_OPENAPI_STORE=redis` |
| 改完 FAQ 另一台实例还返回旧内容 | 没开索引失效广播 | `FAQ_CLUSTER_ENABLED=true` + 每实例不同 `FAQ_INSTANCE_ID` |
| K8s 里扩到 2 副本后 WebHook 重复推送 | 老版本没有原子占用 | 当前版本已用 `PENDING → SENDING` 条件更新抢占，无需改造；升级到含该改动的版本即可 |
