# 安全策略

## 报告漏洞

**请不要开公开 Issue。** 使用仓库的 **Security → Report a vulnerability**（GitHub Security Advisories）提交，只有维护者可见。

报告里尽量包含：

- 受影响的版本 / commit
- 复现步骤或 PoC（最小化，不要附带真实数据）
- 影响面判断（能否跨租户读取、能否越权写入、是否需要已认证）

我们会在 7 天内确认收到，30 天内给出修复计划或说明。修复发布后会在 CHANGELOG 与 Release Notes 中致谢（除非你要求匿名）。

## 支持范围

| 版本 | 安全修复 |
| --- | --- |
| `0.1.x` | 是 |
| `< 0.1` | 否 |

## 部署时必须改的默认值

这些默认值只适用于本地开发，生产环境沿用会直接暴露风险：

| 配置 | 默认值 | 风险 |
| --- | --- | --- |
| `faq.openapi.apps[].secret` | `demo-secret-please-change` | 任何人可伪造签名调用开放接口 |
| `FAQ_ADMIN_TOKEN` | `local-admin-token` | 可读写任意租户 FAQ |
| `FAQ_PLATFORM_TOKEN` | `local-platform-token` | 可签发接入凭据、跨租户检索审计 |
| `FAQ_APP_SECRET_KEY` | 空 | 未配置时平台端无法加密存储凭据，只能依赖配置文件明文凭据 |
| `docker-compose-lite.yml` 里的 MySQL 密码 | `root123456` / `faq123456` | 仅限本机开发 |

上线检查清单：

1. 三个令牌全部换成 32 位以上随机串，通过 Secret 注入，不进镜像、不进 git
2. 配置 `FAQ_APP_SECRET_KEY`（`openssl rand -hex 32`），并纳入密钥轮换流程
3. 关闭 Swagger（`springdoc.api-docs.enabled=false`）与管理台（`FAQ_ADMIN_UI_ENABLED=false`），或置于内网网关之后
4. 前置 TLS，`/openapi/**` 仅对内网或网关开放
5. 数据库账号最小权限，不要用 root

### 启动期兜底：prod profile

以 `--spring.profiles.active=prod` 启动时，服务会校验上面三项是否仍是仓库内置的默认值，命中即**拒绝启动**（退出码 1），日志直接列出配置键：

```
IllegalStateException: 生产环境检测到已知默认密钥，拒绝启动：
faq.admin.tokens[local-admin].token、faq.platform.tokens[local-platform].token、
faq.openapi.apps[demo-app].app-secret
```

本地与测试环境不受影响（它们本来就该用默认值）。私有化交付请务必带上 `prod` profile，否则这层保护不生效。

`FAQ_ADMIN_UI_ENABLED=false` 同时关闭 `/admin.html` 与 `/demo.html`。后者内置演示凭据，只关管理台而保留演示页，凭据仍然对外可用。

## 已知设计取舍

- **WebHook 投递无原子占用**：多副本部署可能重复投递，因此 `deploy/k8s` 固定单副本。修好之前不要水平扩容。
- **幂等键默认存内存**：单实例足够；多实例需切 `redis` 存储，否则幂等只在单节点生效。
- **限流按应用维度**：不做租户级配额扣减，配额能力仍在演进中。
