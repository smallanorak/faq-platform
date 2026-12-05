# 终端挂件（悬浮球）接入

一个 **10KB 内、零依赖**的悬浮问答挂件，内置 SSE 流式输出。接入方在自己的网页里贴两段脚本即可，不用引框架、不用构建。

## 文件

| 文件 | 作用 |
| --- | --- |
| `faq-platform-server/src/main/resources/static/faq-widget.js` | 挂件本体（随 jar 一起托管，也可拷到自己的静态目录） |
| `faq-platform-server/src/main/resources/static/widget-demo.html` | 同源演示页：`http://localhost:8080/widget-demo.html` |
| `examples/widget-proxy/proxy.js` | 零依赖签名代理（生产推荐，密钥不落前端） |

## 两种接入方式

### 方式一：代理模式（生产推荐）

密钥只存在你的服务端，浏览器页面拿不到 `appSecret`，泄露面最小。挂件只调你的同源代理，代理负责签名并透传 SSE。

1. 起代理：

```bash
FAQ_APP_ID=demo-app FAQ_APP_SECRET=你的密钥 node proxy.js
```

2. 页面接入：

```html
<script src="http://localhost:8080/faq-widget.js"></script>
<script>
  FaqWidget.mount({
    proxyUrl: "/faq/ask",
    title: "智能客服"
  });
</script>
```

代理收到 `POST /faq/ask` 后签名转发到 `/openapi/v1/qa/ask/stream`，并把 `text/event-stream` 原样透传。需要跨域时可给 `proxy.js` 加一行 CORS 头，或让挂件页面与代理同源部署。

### 方式二：直连模式（内网 / 演示）

挂件在浏览器里用 Web Crypto 算 HMAC-SHA256 签名，直接打 FAQ 开放接口。**`appSecret` 会出现在页面源码里**，任何访问者都能看到，因此只适合内网或演示；生产环境请用代理模式。

```html
<script src="http://localhost:8080/faq-widget.js"></script>
<script>
  FaqWidget.mount({
    baseUrl: "http://localhost:8080",
    appId: "demo-app",
    appSecret: "demo-secret-please-change",
    title: "智能客服"
  });
</script>
```

直连是跨域请求，FAQ 服务默认不开启 CORS。需要先在 `application.yml` 打开来源白名单：

```yaml
faq:
  openapi:
    cors-allowed-origins:
      - "http://localhost:3000"
      - "https://crm.example.com"
```

两个前提：

- 页面必须运行在 secure context（`https` 或 `localhost`），`crypto.subtle` 才可用；普通 `http://内网 IP` 会拿不到 Web Crypto，只能走代理。
- 用最小权限思路：给挂件单独签发一个 `appId`，密钥泄露也只影响该应用的问答能力，不影响其它接入方。

## 配置项

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `proxyUrl` | 代理模式必填 | 同源代理地址，`POST` 返回 `text/event-stream` |
| `baseUrl` | 直连模式必填 | FAQ 服务地址，不含尾部 `/` |
| `appId` | 直连模式必填 | 接入应用标识 |
| `appSecret` | 直连模式必填 | 签名密钥 |
| `title` | 否 | 面板标题，默认「智能客服」 |
| `placeholder` | 否 | 输入框占位文案 |
| `greeting` | 否 | 开场白 |
| `sessionId` | 否 | 会话标识，不传自动生成（用于多轮上下文） |

## 与 Java 客户端的关系

`examples/java-signature` 与 `sdk/faq-client` 面向服务端 / 客户端程序；本挂件面向浏览器页面，签名规则完全一致（六段串、HMAC-SHA256、小写十六进制），只是把密钥从后端换到了浏览器（直连）或留在代理（生产）。
