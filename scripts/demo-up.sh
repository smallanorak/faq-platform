#!/usr/bin/env bash
# 与 demo-up.ps1 等价的 Linux/macOS 入口：有 jar 就直接起，没有就构建。
# 用法：./scripts/demo-up.sh [--rebuild]
set -euo pipefail

PORT="${PORT:-8080}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAR="$ROOT/faq-platform-server/target/faq-platform-server.jar"
LOG="$ROOT/faq-platform-server/target/run-$PORT.log"

if [[ ! -f "$JAR" || "${1:-}" == "--rebuild" ]]; then
  echo "构建中（首次会下载依赖，约 1-2 分钟）..."
  mvn -B -q -f "$ROOT/pom.xml" -pl faq-platform-server -am package -DskipTests
fi

if curl -fsS "http://127.0.0.1:$PORT/actuator/health" >/dev/null 2>&1; then
  echo "端口 $PORT 已有服务在跑，直接复用。"
else
  FAQ_SERVER_PORT="$PORT" nohup java -jar "$JAR" >"$LOG" 2>&1 &
  echo "启动中（PID $!，日志 $LOG）..."
  for _ in $(seq 1 40); do
    sleep 1.5
    curl -fsS "http://127.0.0.1:$PORT/actuator/health/readiness" >/dev/null 2>&1 && break
  done
fi

echo "在线体验  http://127.0.0.1:$PORT/"
echo "管理台    http://127.0.0.1:$PORT/admin.html   （Token: local-admin-token）"
echo "接口文档  http://127.0.0.1:$PORT/swagger-ui.html"
