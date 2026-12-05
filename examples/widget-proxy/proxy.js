/**
 * FAQ Platform 终端挂件的同源签名代理（零依赖，Node 16+）。
 *
 * 作用：把浏览器挂件 POST 的问题签名后转发到 FAQ 开放接口，并把 SSE 流原样透传。
 * 密钥只存在于服务端，不落浏览器页面，是生产环境推荐接入方式。
 *
 * 环境变量：
 *   FAQ_BASE_URL   FAQ 服务地址，默认 http://localhost:8080
 *   FAQ_APP_ID     接入应用标识，默认 demo-app
 *   FAQ_APP_SECRET 签名密钥，默认 demo-secret-please-change
 *   PORT           监听端口，默认 3000
 *
 * 挂件侧配置：FaqWidget.mount({ proxyUrl: '/faq/ask' })
 */
const http = require('http');
const crypto = require('crypto');

const BASE_URL = (process.env.FAQ_BASE_URL || 'http://localhost:8080').replace(/\/$/, '');
const APP_ID = process.env.FAQ_APP_ID || 'demo-app';
const APP_SECRET = process.env.FAQ_APP_SECRET || 'demo-secret-please-change';
const PORT = Number(process.env.PORT || 3000);
const TARGET = new URL('/openapi/v1/qa/ask/stream', BASE_URL);

function sign(body, timestamp, nonce) {
  const raw = [APP_ID, 'POST', TARGET.pathname, timestamp, nonce, body].join('\n');
  return crypto.createHmac('sha256', APP_SECRET).update(raw, 'utf8').digest('hex');
}

http
  .createServer((req, res) => {
    if (req.method !== 'POST') {
      res.writeHead(405, { 'Content-Type': 'application/json' });
      return res.end('{"code":"PARAM400","message":"仅支持 POST"}');
    }
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const body = Buffer.concat(chunks).toString('utf8');
      const timestamp = Math.floor(Date.now() / 1000).toString();
      const nonce = 'n' + crypto.randomBytes(8).toString('hex');
      const upstream = http.request(
        TARGET,
        {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'Content-Length': Buffer.byteLength(body),
            'X-App-Id': APP_ID,
            'X-Timestamp': timestamp,
            'X-Nonce': nonce,
            'X-Signature': sign(body, timestamp, nonce)
          }
        },
        (upRes) => {
          res.writeHead(upRes.statusCode, {
            'Content-Type': upRes.headers['content-type'] || 'text/event-stream',
            'Cache-Control': 'no-cache'
          });
          upRes.pipe(res);
        }
      );
      upstream.on('error', (err) => {
        res.writeHead(502, { 'Content-Type': 'application/json' });
        res.end('{"code":"NETWORK","message":"上游服务不可用：' + err.message + '"}');
      });
      upstream.end(body);
    });
  })
  .listen(PORT, () => {
    console.log('faq widget proxy on http://localhost:' + PORT + ' -> ' + BASE_URL);
  });
