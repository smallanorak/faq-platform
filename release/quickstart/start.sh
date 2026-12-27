#!/usr/bin/env sh
# FAQ Platform quickstart 启动脚本（Linux / macOS）
#
# 前置条件：
#   1. 本机有 JDK 17，`java` 在 PATH 里
#   2. 本机 MySQL 8.0 已建库 `faq_platform`，用户 `faq`，口令通过 FAQ_DB_PASSWORD 环境变量提供
#
# 覆盖默认值的方式：启动前 export 同名环境变量，例如：
#   export FAQ_DB_PASSWORD=你的密码
#   export FAQ_ADMIN_TOKEN=你的管理令牌
set -eu

DIR=$(cd "$(dirname "$0")" && pwd)
cd "$DIR"

: "${FAQ_DB_URL:=jdbc:mysql://127.0.0.1:3306/faq_platform?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false}"
: "${FAQ_DB_USER:=faq}"
: "${FAQ_DB_PASSWORD:=example-app-pwd}"
: "${FAQ_ADMIN_TOKEN:=local-admin-token}"
: "${FAQ_PLATFORM_TOKEN:=local-platform-token}"
: "${FAQ_APP_SECRET_KEY:=}"
: "${FAQ_SERVER_PORT:=8080}"
: "${JAVA_OPTS:=-Xms256m -Xmx512m}"

export FAQ_DB_URL FAQ_DB_USER FAQ_DB_PASSWORD FAQ_ADMIN_TOKEN FAQ_PLATFORM_TOKEN FAQ_APP_SECRET_KEY FAQ_SERVER_PORT

exec java ${JAVA_OPTS} -jar faq-platform-server.jar
