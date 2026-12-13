# 贡献指南

感谢你愿意改进 FAQ Platform。这个项目的第一目标是**可被别的系统依赖**，所以门槛不在"写更多功能"，而在"改动不破坏契约"。

## 环境

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17 | 项目用 record / sealed / switch 模式匹配 |
| Maven | 3.8+ | 构建与测试 |
| MySQL | 8.0 | 本地启动需要，库名 `faq_platform` |
| Docker | 可选 | 跑 Testcontainers 集成测试；没有也能用外部库替代 |

## 构建与测试

```bash
mvn -B -pl faq-platform-server -am clean package -DskipTests   # 打包
mvn -B test                                                    # 全量单测
```

集成测试需要 MySQL：

```bash
# 有 Docker：什么都不用配，Testcontainers 自己起 mysql:8.0
# 没有 Docker：指向一个已存在的库（该库会被测试写入并清理固定租户 9001/9002）
export FAQ_IT_JDBC_URL='jdbc:mysql://127.0.0.1:3306/faq_platform_it?...'
mvn -B -pl faq-platform-server -am test -Dtest=TenantIsolationItTest -Dsurefire.failIfNoSpecifiedTests=false
```

两者都没有时集成测试整类跳过，`mvn test` 仍然通过；本地开发与 CI 使用同一套命令。

## 分支与提交

- `main` 是唯一主干，功能从 `main` 切 `feat/<topic>`，缺陷切 `fix/<topic>`，不直接往 `main` 提
- 合并方向只有一条：`feat/* → main`，用 `--no-ff` 保留分支形状
- 提交信息按 `type(scope): 说明` 写，`type` 用 `feat` / `fix` / `chore` / `docs` / `perf` / `test`
- 完整流程（含版本号与发布顺序）见 [docs/分支与发布流程.md](docs/分支与发布流程.md)

## 架构约束（PR 会被拒的红线）

1. **依赖方向单一**：`core` 不依赖任何业务模块；`admin` 不依赖 `openapi`。新增跨模块能力走 SPI 或事件，不走反向 import。
2. **租户隔离**：任何读写租户数据的 SQL 必须显式带 `tenant_id`；缓存 key、幂等键、索引设计都要体现租户维度。
3. **Flyway 只新增**：已合并的 `V*.sql` 不再修改，改表一律新增版本号。历史迁移是线上库的事实记录。
4. **不引入外部 CDN**：`admin.html` 与 `demo.html` 必须零外部依赖，离线可用。
5. **不破坏开放接口契约**：`/openapi/v1/**` 的签名串、请求/响应字段变更属于破坏性变更，需要新版本路径或向后兼容的过渡期。
6. **不提交运行产物**：`*.log` / `*.err` / `*.out` / `*.hprof` / `backups/` / `target/` 已在 `.gitignore` 覆盖，请勿用 `git add -f` 绕过。本地调试日志与错误输出留在工作区，不进仓库。

## 代码风格

- 换行 LF，编码 UTF-8（无 BOM），缩进 4 空格（Java）/ 2 空格（HTML/JS/YAML/Markdown）
- 类与公开方法写 Javadoc，说明**为什么这么做**，而不是复述方法名
- 指标、日志、审计不加高基数标签（`tenantId`、`traceId`、原始问题文本一律不进标签）
- 注释用中文，标识符用英文
- 管理台前端（`web/admin`）的样式只走 `src/tokens.css` 的变量：页面里不写 hex 颜色、不写小数 px 字号，`npm run lint:css` 会拦下来；列表页表格高度交给 `useTableFill`，不要按页面写 `calc(100vh - Npx)`

## 分支模型与提交 PR

`main` 只放发布态，改动先落功能分支：

1. 从 `main` 切分支：`feat/xxx`、`fix/xxx`、`docs/xxx`
2. 提交信息遵循 Conventional Commits：`feat(openapi): 支持按应用维度配置限流`
3. 合并方向只有一条：`feat/* → main`，用 `git merge --no-ff` 合回。**不要直接在 `main` 上提交**，仓库自带的 `pre-commit` 钩子会拦下来
4. PR 描述里写清：**改了什么 / 为什么 / 怎么验证**，贴关键命令输出或截图
5. CI 必须绿；新增行为要带测试
6. 用户可见的变化同步更新 `CHANGELOG.md` 的 `[Unreleased]` 段

每次 clone 后装一次钩子：

```bash
git config core.hooksPath scripts/hooks
```

钩子会拦 `main` 上的 `commit` 与 `rebase`，`--no-ff` 合并提交（`MERGE_HEAD` 存在时）放行——正常节奏就是分支上随便提交，合回 `main` 的那一次才写正式信息。

GitHub 侧 `main` 已开分支保护（2026-12-09 起）：禁止强推、禁止删除、要求通过 PR，并要求以下三项检查全绿才能合并，`enforce_admins` 打开，维护者自己也不能绕过：

- `Build & test (JDK 17)`：`-Pqa spotless:check` + `mvn -B verify` + K8s preflight
- `Frontend (typecheck, lint, unit, e2e)`：门户前端，含「提交的 static/console 与构建结果一致」校验
- `Admin frontend (typecheck, lint, build)`：管理台前端，含型检、ESLint、stylelint（`lint:css`）与 static/admin 一致性校验

直接 `git push origin main` 会被拒（`protected branch hook declined`）。Gitee 镜像侧没有等价规则，合并后 `git push gitee main` 快进即可。

涉及安全修复请不要走公开 PR，见 [SECURITY.md](SECURITY.md)。

## 好的第一个 issue

带 `good first issue` 标签的任务都限定在单个模块内、有明确验收标准。如果文档与实现不一致，那本身就是一个值得提的 issue。
