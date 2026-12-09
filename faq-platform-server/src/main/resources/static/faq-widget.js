/* FAQ Platform 终端挂件：无依赖悬浮球 + SSE 流式问答。
 * 两种接入：direct（前端 Web Crypto 签名直连，需 CORS）与 proxy（同源代理签名转发）。
 * 用法：FaqWidget.mount({ baseUrl, appId, appSecret }) 或 FaqWidget.mount({ proxyUrl })。
 */
(function (global) {
  'use strict';

  var PATH = '/openapi/v1/qa/ask/stream';

  function mount(cfg) {
    cfg = cfg || global.FAQ_WIDGET_CONFIG || {};
    var sessionId = cfg.sessionId || ('w-' + Math.random().toString(36).slice(2) + Date.now().toString(36));
    var root = buildUi(cfg);
    var input = root.q('.fq-input');
    var list = root.q('.fq-list');
    var sendBtn = root.q('.fq-send');
    var busy = false;

    function send() {
      var text = input.value.trim();
      if (!text || busy) return;
      busy = true;
      input.value = '';
      addMsg('user', text);
      var pending = addMsg('assistant', '');
      pending.classList.add('fq-typing');
      ask(text, pending);
    }

    function ask(text, pending) {
      var done = function () {
        busy = false;
        input.focus();
      };
      var fail = function (msg) {
        pending.classList.remove('fq-typing');
        if (!pending.textContent) pending.textContent = msg || '请求失败，请重试';
        done();
      };
      var body = JSON.stringify({ question: text, topK: null, sessionId: sessionId });

      var req;
      if (cfg.proxyUrl) {
        req = fetch(cfg.proxyUrl, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: body
        });
      } else {
        req = directRequest(cfg, body);
      }
      req
        .then(function (resp) {
          if (!resp.ok) return resp.text().then(function (t) { throw new Error(t || resp.status); });
          return consumeSse(resp, function (evt) {
            if (evt.event === 'delta') {
              var d = evt.data || {};
              pending.classList.remove('fq-typing');
              pending.textContent += d.text || '';
              list.scrollTop = list.scrollHeight;
            } else if (evt.event === 'error') {
              var e = evt.data || {};
              fail(e.message || '服务繁忙，请稍后重试');
            }
          });
        })
        .then(function () {
          pending.classList.remove('fq-typing');
          done();
        })
        .catch(function (err) {
          fail(err && err.message ? err.message : '网络异常，请稍后重试');
        });
    }

    sendBtn.addEventListener('click', send);
    input.addEventListener('keydown', function (e) {
      if (e.key === 'Enter' && !e.shiftKey) {
        e.preventDefault();
        send();
      }
    });

    function addMsg(role, text) {
      var wrap = document.createElement('div');
      wrap.className = 'fq-msg fq-' + role;
      var bubble = document.createElement('div');
      bubble.className = 'fq-bubble';
      bubble.textContent = text;
      wrap.appendChild(bubble);
      list.appendChild(wrap);
      list.scrollTop = list.scrollHeight;
      return bubble;
    }
  }

  function buildUi(cfg) {
    var box = document.createElement('div');
    box.className = 'fq-widget';
    box.innerHTML =
      '<button class="fq-fab" aria-label="打开客服"></button>' +
      '<div class="fq-panel" hidden>' +
      '<header class="fq-head"><span class="fq-title"></span>' +
      '<button class="fq-close" aria-label="关闭"></button></header>' +
      '<div class="fq-list"></div>' +
      '<div class="fq-bar"><textarea class="fq-input" rows="1"></textarea>' +
      '<button class="fq-send" aria-label="发送"></button></div>' +
      '</div>';
    document.head.appendChild(styleEl());
    document.body.appendChild(box);
    var panel = box.querySelector('.fq-panel');
    var fab = box.querySelector('.fq-fab');
    fab.addEventListener('click', function () {
      var show = panel.hidden;
      panel.hidden = !show;
      fab.classList.toggle('fq-open', show);
      if (show) box.querySelector('.fq-input').focus();
    });
    box.querySelector('.fq-close').addEventListener('click', function () {
      panel.hidden = true;
      fab.classList.remove('fq-open');
    });
    box.querySelector('.fq-title').textContent = cfg.title || '智能客服';
    box.querySelector('.fq-input').placeholder = cfg.placeholder || '输入你的问题…';
    var first = document.createElement('div');
    first.className = 'fq-msg fq-assistant';
    var b = document.createElement('div');
    b.className = 'fq-bubble';
    b.textContent = cfg.greeting || '你好，有什么可以帮你？';
    first.appendChild(b);
    box.querySelector('.fq-list').appendChild(first);
    return { q: function (s) { return box.querySelector(s); } };
  }

  function directRequest(cfg, body) {
    var appId = cfg.appId;
    var secret = cfg.appSecret;
    var baseUrl = (cfg.baseUrl || '').replace(/\/$/, '');
    var ts = Math.floor(Date.now() / 1000).toString();
    var nonce = 'n' + Math.random().toString(36).slice(2) + Date.now().toString(36);
    return hmac(secret, appId + '\nPOST\n' + PATH + '\n' + ts + '\n' + nonce + '\n' + body).then(function (sig) {
      return fetch(baseUrl + PATH, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-App-Id': appId,
          'X-Timestamp': ts,
          'X-Nonce': nonce,
          'X-Signature': sig
        },
        body: body
      });
    });
  }

  function hmac(secret, data) {
    var enc = new TextEncoder();
    return crypto.subtle
      .importKey('raw', enc.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign'])
      .then(function (key) {
        return crypto.subtle.sign('HMAC', key, enc.encode(data));
      })
      .then(function (buf) {
        return Array.prototype.map
          .call(new Uint8Array(buf), function (b) { return b.toString(16).padStart(2, '0'); })
          .join('');
      });
  }

  function consumeSse(resp, onEvent) {
    if (!resp.body || !resp.body.getReader) {
      return resp.text().then(function (t) {
        onEvent({ event: 'delta', data: { text: t } });
      });
    }
    var reader = resp.body.getReader();
    var decoder = new TextDecoder();
    var buffer = '';
    function pump() {
      return reader.read().then(function (r) {
        buffer += decoder.decode(r.value || new Uint8Array(), { stream: !r.done });
        var idx;
        while ((idx = buffer.indexOf('\n\n')) >= 0) {
          var chunk = buffer.slice(0, idx);
          buffer = buffer.slice(idx + 2);
          handle(chunk);
        }
        if (r.done) { if (buffer.trim()) handle(buffer); return; }
        return pump();
      });
    }
    function handle(chunk) {
      var event = 'message';
      var data = '';
      chunk.split('\n').forEach(function (line) {
        if (line.indexOf('event:') === 0) event = line.slice(6).trim();
        else if (line.indexOf('data:') === 0) data += line.slice(5).trim();
      });
      if (!data) return;
      var parsed = data;
      try { parsed = JSON.parse(data); } catch (e) { /* 非 JSON 按原文 */ }
      onEvent({ event: event, data: parsed });
    }
    return pump();
  }

  function styleEl() {
    var s = document.createElement('style');
    s.textContent =
      '.fq-widget{--fq:#2563eb;position:fixed;right:22px;bottom:22px;z-index:2147483000;font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}' +
      '.fq-fab{width:54px;height:54px;border:0;border-radius:50%;background:var(--fq);cursor:pointer;box-shadow:0 6px 18px rgba(0,0,0,.22);position:relative}' +
      '.fq-fab::before{content:"";position:absolute;inset:17px;border:3px solid #fff;border-radius:6px}' +
      '.fq-fab.fq-open::before{inset:24px 14px;border-radius:2px;border:0;border-top:3px solid #fff;border-bottom:3px solid #fff}' +
      '.fq-panel{position:absolute;right:0;bottom:66px;width:min(360px,calc(100vw - 44px));height:min(520px,calc(100vh - 120px));background:#fff;border-radius:14px;box-shadow:0 12px 40px rgba(0,0,0,.18);display:flex;flex-direction:column;overflow:hidden}' +
      '.fq-head{display:flex;align-items:center;justify-content:space-between;padding:12px 14px;background:var(--fq);color:#fff}' +
      '.fq-title{font-size:15px;font-weight:600}.fq-close{width:22px;height:22px;border:0;background:none;color:#fff;cursor:pointer;font-size:18px;line-height:1}' +
      '.fq-close::before{content:"\u00d7"}' +
      '.fq-list{flex:1;overflow-y:auto;padding:14px;display:flex;flex-direction:column;gap:10px;background:#f7f8fa}' +
      '.fq-msg{display:flex}.fq-user{justify-content:flex-end}.fq-bubble{max-width:82%;padding:9px 12px;border-radius:12px;font-size:14px;line-height:1.5;white-space:pre-wrap;word-break:break-word}' +
      '.fq-user .fq-bubble{background:var(--fq);color:#fff;border-bottom-right-radius:4px}' +
      '.fq-assistant .fq-bubble{background:#fff;color:#1f2937;border:1px solid #e5e7eb;border-bottom-left-radius:4px}' +
      '.fq-typing::after{content:"\u2026";animation:fq-blink 1s infinite}' +
      '@keyframes fq-blink{50%{opacity:.3}}' +
      '.fq-bar{display:flex;gap:8px;padding:10px;border-top:1px solid #e5e7eb;background:#fff}' +
      '.fq-input{flex:1;resize:none;border:1px solid #d1d5db;border-radius:10px;padding:9px 11px;font-size:14px;font-family:inherit;max-height:96px}' +
      '.fq-input:focus{outline:none;border-color:var(--fq)}' +
      '.fq-send{width:38px;border:0;border-radius:10px;background:var(--fq);color:#fff;cursor:pointer;font-size:16px}' +
      '.fq-send::before{content:"\u2191";font-weight:700}';
    return s;
  }

  global.FaqWidget = { mount: mount };
})(window);
