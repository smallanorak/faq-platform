"""FAQ Platform Executa：把租户自己的 FAQ 知识库接进 Anna。

协议（Anna Executa Protocol，stdio JSON-RPC 单行）：
  describe -> result 直接是工具 manifest 对象
  invoke   -> result 是业务信封 {"success": bool, "data"|"error"}

凭据由宿主在 params.context.credentials 传入，取值来自 manifest.credentials 的声明。
"""

import hashlib
import hmac
import json
import sys
import time
import urllib.error
import urllib.request
import uuid

TOOL_NAME = "faq-platform-assistant"
TOOL_VERSION = "0.1.0"
ASK_PATH = "/openapi/v1/qa/ask"

TOOL_MANIFEST = {
    "name": TOOL_NAME,
    "display_name": "FAQ Platform",
    "version": TOOL_VERSION,
    "description": (
        "Ask the user's own FAQ Platform knowledge base. Answers come from the tenant's "
        "standard Q&A pairs when a match is found, otherwise from the model with the "
        "retrieved context, and the response always reports which of the two happened."
    ),
    "tools": [
        {
            "name": "ask",
            "description": (
                "Ask one question against the configured FAQ Platform tenant and return the "
                "answer, its source (FAQ / GENERATED / FALLBACK / REJECTED), the trace id for "
                "later feedback, and the retrieved candidate questions."
            ),
            "parameters": [
                {
                    "name": "question",
                    "type": "string",
                    "description": "The user's question, up to 500 characters.",
                    "required": True,
                },
                {
                    "name": "top_k",
                    "type": "integer",
                    "description": "How many candidates to retrieve. Omit to use the tenant default.",
                    "required": False,
                    "default": 5,
                },
                {
                    "name": "session_id",
                    "type": "string",
                    "description": "Optional business session id, echoed back for multi-turn bookkeeping.",
                    "required": False,
                    "default": "",
                },
            ],
            "timeout": 30,
        }
    ],
    "credentials": [
        {
            "name": "base_url",
            "description": "FAQ Platform service origin, e.g. https://faq.example.com (no trailing /openapi).",
            "required": True,
            "sensitive": False,
        },
        {
            "name": "app_id",
            "description": "Access app id issued by the FAQ Platform console (Applications page).",
            "required": True,
            "sensitive": False,
        },
        {
            "name": "app_secret",
            "description": "Access app secret issued together with the app id. Stored in the host, never logged.",
            "required": True,
            "sensitive": True,
        },
    ],
    "host_capabilities": [],
    "runtime": {"type": "binary"},
}

MAX_QUESTION = 500
HIT_ANSWER_PREVIEW = 240


class CredentialError(Exception):
    """凭据缺失或形状不对，属于用户侧配置问题。"""


def _credential(creds, key):
    value = (creds or {}).get(key)
    if isinstance(value, dict):
        value = value.get("value")
    if value is None or str(value).strip() == "":
        raise CredentialError(
            f"未配置 {key}。请在 Anna 的 App 设置里填写 FAQ Platform 的 base_url、app_id、app_secret 三项凭据。"
        )
    return str(value).strip()


def _signed_post(base_url, app_id, app_secret, path, body, timeout):
    """按平台六段签名串调开放接口：appId\\nPOST\\npath\\ntimestamp\\nnonce\\nbody。"""
    payload = json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    timestamp = str(int(time.time()))
    nonce = uuid.uuid4().hex
    to_sign = "\n".join([app_id, "POST", path, timestamp, nonce, payload.decode("utf-8")])
    signature = hmac.new(app_secret.encode("utf-8"), to_sign.encode("utf-8"), hashlib.sha256).hexdigest()
    request = urllib.request.Request(
        url=base_url.rstrip("/") + path,
        data=payload,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "Accept": "application/json",
            "X-App-Id": app_id,
            "X-Timestamp": timestamp,
            "X-Nonce": nonce,
            "X-Signature": signature,
        },
    )
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def _error_hint(code, message):
    """把平台的业务错误码翻译成用户能自己动手的提示。"""
    hints = {
        "AUTH401": "签名校验失败：app_id / app_secret 与平台签发的不一致，或 base_url 指向了别的环境。",
        "AUTH402": "请求时间戳超出允许范围：本机时钟偏差过大，请校准系统时间。",
        "AUTH403": "请求来源不在该应用的 IP 白名单内，请在平台「应用」页补充出口 IP。",
        "TENANT403": "租户已禁用或接入模式不允许该入口，请在平台门户确认租户状态。",
        "TENANT429": "租户配额已用尽，请在平台查看用量或升配。",
        "PARAM400": "问题为空或超过 500 字，请精简后重试。",
    }
    return hints.get(code, f"{message}（{code}）")


def ask(args, creds):
    question = str(args.get("question") or "").strip()
    if not question:
        return {"success": False, "error": "question 不能为空"}
    if len(question) > MAX_QUESTION:
        return {"success": False, "error": f"question 超过 {MAX_QUESTION} 字，请精简后重试"}

    base_url = _credential(creds, "base_url")
    app_id = _credential(creds, "app_id")
    app_secret = _credential(creds, "app_secret")

    body = {"question": question}
    top_k = args.get("top_k")
    if isinstance(top_k, int) and top_k > 0:
        body["topK"] = top_k
    session_id = str(args.get("session_id") or "").strip()
    if session_id:
        body["sessionId"] = session_id

    try:
        envelope = _signed_post(base_url, app_id, app_secret, ASK_PATH, body, timeout=25)
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", "replace")
        try:
            parsed = json.loads(raw)
        except ValueError:
            return {"success": False, "error": f"FAQ Platform 返回 HTTP {exc.code}：{raw[:200]}"}
        return {
            "success": False,
            "error": _error_hint(parsed.get("code", ""), parsed.get("message", f"HTTP {exc.code}")),
        }
    except urllib.error.URLError as exc:
        return {"success": False, "error": f"连不上 {base_url}：{exc.reason}。请确认地址可公网访问。"}
    except TimeoutError:
        return {"success": False, "error": "FAQ Platform 响应超时（25s），请稍后重试。"}

    if envelope.get("code") != "OK":
        return {
            "success": False,
            "error": _error_hint(envelope.get("code", ""), envelope.get("message", "未知错误")),
        }

    data = envelope.get("data") or {}
    hits = [
        {
            "question": hit.get("question"),
            "answer": (hit.get("answer") or "")[:HIT_ANSWER_PREVIEW],
            "score": round(float(hit.get("score") or 0), 4),
            "matchedBy": hit.get("matchedBy"),
        }
        for hit in (data.get("hits") or [])
    ]
    return {
        "success": True,
        "data": {
            "answer": data.get("answer"),
            "source": data.get("source"),
            "suggestion": data.get("suggestion"),
            "trace_id": data.get("traceId") or envelope.get("traceId"),
            "cost_ms": data.get("costMs"),
            "hits": hits,
        },
    }


def invoke(method, args, creds):
    if method == "ask":
        try:
            return ask(args, creds)
        except CredentialError as exc:
            return {"success": False, "error": str(exc)}
    return {"success": False, "error": f"unknown method: {method}"}


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            request = json.loads(line)
        except ValueError:
            continue
        method = request.get("method")
        params = request.get("params") or {}
        try:
            if method == "describe":
                result = TOOL_MANIFEST
            elif method == "health":
                result = {"status": "ready"}
            elif method == "invoke":
                creds = (params.get("context") or {}).get("credentials") or {}
                result = invoke(params.get("tool"), params.get("arguments") or {}, creds)
            else:
                raise ValueError(f"unknown rpc: {method}")
            reply = {"jsonrpc": "2.0", "id": request.get("id"), "result": result}
        except Exception as exc:  # noqa: BLE001 - 协议层任何异常都要回包，否则宿主等超时
            reply = {"jsonrpc": "2.0", "id": request.get("id"), "error": {"code": -32000, "message": str(exc)}}
        sys.stdout.write(json.dumps(reply, ensure_ascii=False) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
