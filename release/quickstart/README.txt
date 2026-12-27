# FAQ Platform quickstart 包

本包内容：

- `faq-platform-server.jar`：可执行服务（JDK 17）
- `start.sh` / `start.cmd`：Linux/macOS 与 Windows 启动脚本
- `import-demo.sh` / `import-demo.cmd`：把 500 条演示 FAQ 导入实例
- `faq-demo-500.csv`：500 条演示 FAQ

## 快速上手

### 1. 准备 MySQL

本机 MySQL 8.0，建库与用户（库名 `faq_platform`）：

```sql
CREATE DATABASE faq_platform DEFAULT CHARACTER SET utf8mb4;
CREATE USER 'faq'@'%' IDENTIFIED BY 'example-app-pwd';
GRANT ALL PRIVILEGES ON faq_platform.* TO 'faq'@'%';
```

> 上面的口令为示例占位，实际请与 `FAQ_DB_PASSWORD` 环境变量保持一致；公网部署务必改成强口令。

启动时 Flyway 会自动建表。

### 2. 启动

Linux / macOS：

```bash
./start.sh
```

Windows：

```bat
start.cmd
```

默认监听 `http://127.0.0.1:8080`，默认令牌与账号只适合本机试用。公网部署前务必改掉下面三项：

- `FAQ_ADMIN_TOKEN`：管理台令牌，默认 `local-admin-token`
- `FAQ_PLATFORM_TOKEN`：平台端令牌，默认 `local-platform-token`
- `FAQ_APP_SECRET_KEY`：接入凭据加密主密钥，生产必须设置

### 3. 导入演示 FAQ（可选）

```bash
./import-demo.sh
```

Windows：

```bat
import-demo.cmd
```

### 4. 体验

- 演示页：`http://127.0.0.1:8080/`
- 管理台：`http://127.0.0.1:8080/admin.html`（填 `FAQ_ADMIN_TOKEN`）
- Swagger：`http://127.0.0.1:8080/swagger-ui.html`

完整文档见仓库 README，或在线演示 https://smallanorak.github.io/faq-platform/ 。
