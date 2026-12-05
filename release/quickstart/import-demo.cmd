@echo off
rem 把 500 条演示 FAQ 导入正在运行的实例（默认 http://127.0.0.1:8080）。
rem
rem 用法：
rem   import-demo.cmd
rem 覆盖默认值：
rem   set FAQ_ADMIN_TOKEN=xxx
rem   set FAQ_BASE_URL=http://127.0.0.1:18080
setlocal

if "%FAQ_ADMIN_TOKEN%"=="" set "FAQ_ADMIN_TOKEN=local-admin-token"
if "%FAQ_BASE_URL%"=="" set "FAQ_BASE_URL=http://127.0.0.1:8080"

curl -fsS -X POST "%FAQ_BASE_URL%/api/v1/tenant/faq/import?dryRun=false" -H "X-Admin-Token: %FAQ_ADMIN_TOKEN%" -H "Content-Type: text/plain; charset=utf-8" --data-binary "@faq-demo-500.csv"
