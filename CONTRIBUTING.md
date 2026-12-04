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

两者都没有时集成测试会整类跳过，不会让 `mvn test` 变红——这是刻意设计，本地开发和 CI 用同一套命令。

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

## 提交 PR

1. 从 `main` 切分支：`feat/xxx`、`fix/xxx`、`docs/xxx`
2. 提交信息遵循 Conventional Commits：`feat(openapi): 支持按应用维度配置限流` 
3. PR 描述里写清：**改了什么 / 为什么 / 怎么验证**，贴关键命令输出或截图
4. CI 必须绿；新增行为要带测试
5. 用户可见的变化同步更新 `CHANGELOG.md` 的 `[Unreleased]` 段

涉及安全修复请不要走公开 PR，见 [SECURITY.md](SECURITY.md)。

## 好的第一个 issue

带 `good first issue` 标签的任务都限定在单个模块内、有明确验收标准。如果文档与实现不一致，那本身就是一个值得提的 issue。
