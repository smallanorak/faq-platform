#!/usr/bin/env sh
# 把 500 条演示 FAQ 导入正在运行的实例（默认 http://127.0.0.1:8080）。
#
# 用法：
#   ./import-demo.sh
# 覆盖默认值：
#   FAQ_ADMIN_TOKEN=xxx FAQ_BASE_URL=http://127.0.0.1:18080 ./import-demo.sh
set -eu

DIR=$(cd "$(dirname "$0")" && pwd)
TOKEN="${FAQ_ADMIN_TOKEN:-local-admin-token}"
BASE="${FAQ_BASE_URL:-http://127.0.0.1:8080}"

curl -fsS -X POST "${BASE}/api/v1/tenant/faq/import?dryRun=false" \
  -H "X-Admin-Token: ${TOKEN}" \
  -H "Content-Type: text/plain; charset=utf-8" \
  --data-binary "@${DIR}/faq-demo-500.csv"
