## 改了什么

<!-- 一句话说清，细节放下面 -->

## 为什么

<!-- 关联 issue：Closes #123；没有 issue 就写清业务场景 -->

## 怎么验证

<!-- 贴命令与关键输出。UI 变更请附截图或 GIF -->

```bash
mvn -B test
```

## 自查清单

- [ ] `mvn -B test` 通过（集成测试按需提供 `FAQ_IT_JDBC_URL`）
- [ ] 新增/修改的租户表查询显式带 `tenant_id`
- [ ] Flyway 只新增了 `V{n}__*.sql`，没有改历史迁移
- [ ] 没有引入外部 CDN 依赖（`admin.html` / `demo.html`）
- [ ] 用户可见的变更已更新 `CHANGELOG.md` 的 `[Unreleased]`
- [ ] 没有提交密钥、令牌、真实客户数据
