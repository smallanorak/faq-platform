@echo off
rem FAQ Platform quickstart 启动脚本（Windows）
rem
rem 前置条件：
rem   1. 本机有 JDK 17，java 在 PATH 里
rem   2. 本机 MySQL 8.0 已建库 faq_platform，用户 faq，口令通过 FAQ_DB_PASSWORD 环境变量提供
rem
rem 覆盖默认值的方式：启动前 set 同名环境变量，例如：
rem   set FAQ_DB_PASSWORD=你的密码
rem   set FAQ_ADMIN_TOKEN=你的管理令牌
setlocal

if "%FAQ_DB_URL%"=="" set "FAQ_DB_URL=jdbc:mysql://127.0.0.1:3306/faq_platform?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false"
if "%FAQ_DB_USER%"=="" set "FAQ_DB_USER=faq"
if "%FAQ_DB_PASSWORD%"=="" set "FAQ_DB_PASSWORD=example-app-pwd"
if "%FAQ_ADMIN_TOKEN%"=="" set "FAQ_ADMIN_TOKEN=local-admin-token"
if "%FAQ_PLATFORM_TOKEN%"=="" set "FAQ_PLATFORM_TOKEN=local-platform-token"
if "%FAQ_SERVER_PORT%"=="" set "FAQ_SERVER_PORT=8080"
if "%JAVA_OPTS%"=="" set "JAVA_OPTS=-Xms256m -Xmx512m"

java %JAVA_OPTS% -jar faq-platform-server.jar
