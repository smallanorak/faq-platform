# ERP 客服知识库初始化

`seed-erp-faqs.py` 把 LiteERP 帮助手册拆成 FAQ 灌进 FAQ Platform，用于给 ERP 内置智能客服做冷启动。
内容来源是 `lite-erp-web/public/manual.html`（15 章），加上业务名词解释和常见故障处置。

## 内容构成

| 类别 | 条数 | 说明 |
| --- | --- | --- |
| 操作流程 | 35 | 各模块建单、确认、红冲、导入导出等路径与前置条件 |
| 名词解释 | 31 | 账套、主数据、批次、移动加权成本、账龄、核销、票单勾稽等 |
| 故障处理 | 10 | 登录锁定、库存账实不符、导出无响应、打印空白、智能助手 network error 等 |

每条 FAQ 带 3~9 个同义问法，覆盖口语化提问；菜单路径对着 `lite-erp-web/src/router/index.js`
与 `AppLayout.vue` 的真实菜单核对过。

## 用法

```bash
FAQ_BASE=http://127.0.0.1:8082 \
FAQ_ADMIN_TOKEN=<租户管理令牌> \
FAQ_TENANT_ID=1 \
python3 seed-erp-faqs.py
```

三个变量都有默认值（指向本机 8082 与演示租户），线上执行时显式传入。

## 幂等规则

按问句比对：答案与标签一致则跳过，不一致走 `PUT /api/v1/tenant/faq/{id}` 更新。
列表接口不返回 `synonyms`，所以只改同义词时不会触发更新，需要单独 PUT 一次。

## 踩过的坑

- 列表 `GET /api/v1/tenant/faq?size=500` 会 400，`size` 上限是 200。
- 早期按问句只做新增，改文案不会生效；现在改为答案+标签比对后更新。
- 过于通用的问句会串答案（「核销是什么意思」曾命中「账期是什么意思」），
  问句要带业务限定词。