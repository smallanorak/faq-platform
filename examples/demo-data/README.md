# 演示数据：500 条 FAQ

`faq-demo-500.csv` 是用来把实例填满、让召回效果看得出来的样例数据。默认只带 4 条 demo FAQ 时，问什么都走兜底，容易被误判成「不准」。

## 数据构成

| 部分 | 条数 | 来源 | 说明 |
|---|---|---|---|
| 手写高频问答 | 100 | 按企业 IT 常见场景撰写 | 覆盖账号、邮箱、网络、硬件、办公、财务、审批、合同、安全、入职离职，答案带具体入口与步骤 |
| 场景矩阵 | 400 | 由 `generate-demo-faq.ps1` 组合生成 | 12 个系统 × 10 类操作、10 类外设 × 5 类故障等，句式有规律地重复 |

两点说明：

- **这是演示数据，不是行业标准答案。** 里面的域名统一用 `example.com`（IANA 保留域名），任何数字、流程、标准都是虚构的，不要当作公司制度引用。
- 矩阵部分是刻意重复的，目的是撑出体量、让召回排序有区分度，不是为了内容质量。

## 怎么导入

**方式一：管理台（推荐）**

1. 打开 `http://localhost:8080/admin.html`，用管理令牌登录
2. 进「FAQ 管理」→「导入」
3. 先勾「仅校验」跑一次 dry-run，确认 `created=500`、`errors=0`
4. 取消勾选再导一次，正式写入

**方式二：接口**

```bash
# 先校验
curl -X POST 'http://localhost:8080/api/v1/tenant/faq/import?dryRun=true' \
  -H "X-Admin-Token: local-admin-token" \
  -H "Content-Type: text/plain; charset=utf-8" \
  --data-binary @faq-demo-500.csv

# 再写入
curl -X POST 'http://localhost:8080/api/v1/tenant/faq/import?dryRun=false' \
  -H "X-Admin-Token: local-admin-token" \
  -H "Content-Type: text/plain; charset=utf-8" \
  --data-binary @faq-demo-500.csv
```

导入完成后等 1-2 秒，内存索引按 faqId 增量更新，不需要重启。用一个手写段的问题去验证，例如「忘记企业邮箱密码怎么办」。

## CSV 格式

首行表头，字段用双引号包裹：

```
question,answer,answerType,tags,synonyms,weight,status
```

| 列 | 说明 |
|---|---|
| `question` | 标准问题，租户内唯一；重复导入同一问题会走更新而不是新建 |
| `answer` | 答案正文 |
| `answerType` | `TEXT` / `MARKDOWN` / `LINK` |
| `tags` | 逗号分隔，导入后按单个标签检索 |
| `synonyms` | 同义问法，**竖线**分隔 |
| `weight` | 0-100，只做 ≤1% 的排序微调 |
| `status` | `PUBLISHED` 导入即发布，其它值进草稿 |

单次导入上限 5000 行；租户 `max_faq` 默认 5000，先确认配额。

## 重新生成

```powershell
pwsh -File examples/demo-data/generate-demo-faq.ps1
```

脚本会断言产出恰好 500 条，条数对不上直接报错，避免悄悄少数据。
