#!/usr/bin/env bash
# 在应用服务器上检查 OpenAI 兼容模型接口的出站连通性。
# 用法：
#   FAQ_LLM_BASE_URL=https://apihub.agnes-ai.com/v1 \
#   FAQ_LLM_API_KEY=sk-xxx \
#   FAQ_LLM_MODEL=agnes-2.5-flash \
#   bash scripts/check-model-egress.sh
# 只验证网络与 HTTP 可达性，不修改任何配置。

set -uo pipefail

BASE_URL="${FAQ_LLM_BASE_URL:-}"
API_KEY="${FAQ_LLM_API_KEY:-}"
MODEL="${FAQ_LLM_MODEL:-}"

if [ -z "$BASE_URL" ]; then
  echo "缺少 FAQ_LLM_BASE_URL，例如 https://apihub.agnes-ai.com/v1" >&2
  exit 2
fi

BASE_URL="${BASE_URL%/}"
REST="${BASE_URL#*://}"
HOSTPORT="${REST%%/*}"
HOST="${HOSTPORT%%:*}"
if [ "$HOSTPORT" = "$HOST" ]; then
  case "$BASE_URL" in
    http://*) PORT=80 ;;
    *) PORT=443 ;;
  esac
else
  PORT="${HOSTPORT##*:}"
fi

echo "base_url = $BASE_URL"
echo "host     = $HOST:$PORT"
echo "model    = ${MODEL:-<未设置>}"
echo

echo "[1/3] DNS"
if getent ahosts "$HOST" >/dev/null 2>&1; then
  getent ahosts "$HOST" | awk '!seen[$1]++ {print "  " $1}' | head -5
else
  echo "  解析失败：检查 DNS 或 Base URL 拼写" >&2
  exit 1
fi

echo
echo "[2/3] TCP $HOST:$PORT"
if timeout 8 bash -c "cat < /dev/null > /dev/tcp/$HOST/$PORT" 2>/dev/null; then
  echo "  TCP 可达"
else
  echo "  连接失败：安全组、防火墙或出站白名单未放行 $HOST:$PORT" >&2
  exit 1
fi

echo
echo "[3/3] HTTPS + POST /chat/completions"
if [ -z "$API_KEY" ]; then
  echo "  未提供 FAQ_LLM_API_KEY，跳过真实请求；请设置后再测" >&2
  exit 2
fi
if [ -z "$MODEL" ]; then
  echo "  未提供 FAQ_LLM_MODEL，跳过真实请求" >&2
  exit 2
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT
BODY="$TMP_DIR/body.json"
HEADERS="$TMP_DIR/headers.txt"

HTTP_CODE="$(curl -sS --connect-timeout 8 --max-time 20 \
  -o "$BODY" -D "$HEADERS" -w '%{http_code}' \
  -X POST "$BASE_URL/chat/completions" \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $API_KEY" \
  -d "{\"model\":\"$MODEL\",\"max_tokens\":8,\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]}" 2>"$TMP_DIR/curl.err" || echo 000)"

SERVER="$(awk -F': ' 'tolower($1)=="server" {print $2}' "$HEADERS" 2>/dev/null | tail -1 | tr -d '\r')"
echo "  HTTP $HTTP_CODE${SERVER:+ (server: $SERVER)}"
if [ -s "$BODY" ]; then
  echo "  body: $(head -c 600 "$BODY" | tr '\n' ' ')"
fi
if [ -s "$TMP_DIR/curl.err" ]; then
  echo "  curl: $(head -c 600 "$TMP_DIR/curl.err" | tr '\n' ' ')"
fi

case "$HTTP_CODE" in
  2*)
    echo "  结果：通，模型接口已真实返回"
    exit 0
    ;;
  401|403)
    echo "  结果：网络通，Key 或权限被拒绝；检查 API Key、套餐或 IP 白名单"
    exit 1
    ;;
  404)
    echo "  结果：网络通，路径或模型名不对；检查 base-url 是否写到 /v1、模型名是否存在"
    exit 1
    ;;
  429)
    echo "  结果：网络通，供应商限流；降低并发或稍后重试"
    exit 1
    ;;
  503)
    echo "  结果：请求被网关/出站代理拦下或上游不可达；检查服务器出站白名单、代理和供应商状态"
    exit 1
    ;;
  000)
    echo "  结果：没有拿到 HTTP 响应；按上面的 curl 错误排查 DNS、TLS 或连接超时"
    exit 1
    ;;
  *)
    echo "  结果：HTTP $HTTP_CODE，按 body 中的渠道错误继续排查"
    exit 1
    ;;
esac
