# CSDN 稿｜FAQ Platform（部署教程向）

标题：从零部署一套 FAQ + 智能客服平台：只依赖 MySQL，1C512M 能跑起来

摘要：一套自部署的 FAQ 与智能客服平台，FAQ 命中直接回答、没命中才交给模型；多租户、接入凭据、套餐计量在同一个系统里。本文给最小部署路径、接入签名怎么写、以及资源规格怎么选。

正文：

客服问答这件事，很多团队最后都做成了"把问题丢给大模型"。上线第一周效果惊艳，第三周开始答错、第四周开始没人敢用。问题不在模型，在于没有"该不该答"的判断，也没有人能维护答案。

我把自己写完并跑了一段时间的一套 FAQ + 智能客服平台开源了，这篇只讲工程侧：怎么部署、怎么接入、资源要多少、边界在哪。

## 一、它解决什么

- FAQ 命中：直接返回人工审核过的答案，不经过模型；
- 没命中：把候选条目作为上下文交给模型改写；一个候选都没有就兜底转人工，不凭空回答；
- 知识治理：草稿 → 待审 → 发布 → 下线，带版本历史与回滚；
- 多租户：一套系统服务多个业务方，各自有接入凭据与额度；
- 计量计费：调用次数、token 用量、账单与支付；
- 网页挂件：`faq-widget.js` 挂到现有站点，密钥不进浏览器。

技术栈：Java 17 / Spring Boot 3.3 / Vue 3 / MySQL 8，MIT。

## 二、最小部署路径

```bash
git clone https://github.com/smallanorak/faq-platform
cd faq-platform

# 1. 建库
mysql -uroot -p -e "CREATE DATABASE faq_platform DEFAULT CHARSET utf8mb4;"

# 2. 配置
cp application-example.yml application-local.yml
# 改 spring.datasource.* 与 faq.jwt.secret

# 3. 启动（第一次会跑建表脚本）
java -jar faq-platform.jar --spring.profiles.active=local
```

前端控制台（`web/console`）是 Vue 3 + Vite，打好包丢给 nginx 即可，注意同源反代 `/api` 到后端。

默认只需要 MySQL。Elasticsearch、向量库、Redis 都是可选项，不装会自动降级到内置实现——不要一上来就堆中间件，先把问答跑通。

## 三、接入方怎么签名

接入不是裸调接口，是 AppKey + HMAC 六段签名：

```text
待签串 = appId + "\n" + timestamp + "\n" + nonce + "\n" + method + "\n" + path + "\n" + bodySha256
signature = base64(hmacSha256(appSecret, 待签串))
```

请求头带 `X-App-Id`、`X-Timestamp`、`X-Nonce`、`X-Signature`。有副作用的调用（问答、反馈）再带 `Idempotency-Key`，重试复用同一个键，平台只计一次；流式接口按说明不带。

配套的风控：nonce 防重放、时间窗校验、应用级与租户级双 QPS、IP 白名单（支持观察模式，先记录不拦）。

## 四、资源要多少（实测口径）

- 只跑应用容器：1C512M 能起来，适合验证与演示；
- 应用 + MySQL 同机：1C2G 起，小团队够用；
- 千级 FAQ、日均几千次调用：2C4G 比较舒服；
- ES / 向量库 / Redis：可选插件，不装自动降级。

真正的瓶颈通常在模型侧的首字延迟，而不是应用本身。

## 五、召回是怎么做的

单字 IDF 余弦 + 二元组 Dice 加权，默认阈值 0.35。命中就直出审核过的答案；低于阈值进"候选改写"；没有候选走兜底。

三档策略按租户切换：

- FAQ：只走知识库，最保守；
- BOT：只走模型；
- BOTH：先 FAQ 后模型。

能力以 `GET /api/v1/tenant/capabilities` 返回为准，别在前端写死。

## 六、边界

- 不做 PDF/Word 深度解析与文档级 RAG 编排；
- 不做人工坐席、语音客服、工单流转、坐席质检；
- 默认召回是字面算法，纯语义近义句会偏题，要靠同义问法补；
- 免费档：1000 次调用 / 50 万 token / 500 条 FAQ / 5 QPS，无试用期，注册即开通。

## 七、地址

- 仓库：https://github.com/smallanorak/faq-platform
- 在线试用：https://www.nohub.site/console/ （演示账号 demo / Demo@2026）
- 管理台：https://www.nohub.site/faq/admin/
- 静态演示：https://smallanorak.github.io/faq-platform/

## 截图

1. 开通引导：选接入模式、建凭据、备 FAQ、标记完成
2. 接入凭据：AppKey / Secret 与 IP 白名单
3. FAQ 管理：状态机与待审条目
4. 模型配置：OpenAI 兼容协议，按租户独立配置

（图片见正文，均为线上演示环境真实界面）
