param(
    [int]$Port = 8080,
    [switch]$NoBrowser,
    [switch]$Rebuild
)

# 一条命令把 demo 跑起来：构建（按需）→ 启动 → 等就绪 → 打开 /demo.html
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
$maven = if ($env:MAVEN_HOME) { Join-Path $env:MAVEN_HOME "bin\mvn.cmd" } else { "mvn" }
$serverDir = Join-Path $root "faq-platform-server"
$jar = Join-Path $serverDir "target\faq-platform-server.jar"

if ($Rebuild -or -not (Test-Path $jar)) {
    Write-Host "构建中（首次会下载依赖，约 1-2 分钟）..." -ForegroundColor Cyan
    & $maven -B -q -f (Join-Path $root "pom.xml") -pl faq-platform-server -am package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "构建失败，请看上面的 Maven 输出" }
}

$listening = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
if ($listening) {
    Write-Host "端口 $Port 已有服务在跑，直接复用。" -ForegroundColor Yellow
} else {
    $log = Join-Path $serverDir "target\run-$Port.log"
    $env:FAQ_SERVER_PORT = "$Port"
    Write-Host "启动服务..." -ForegroundColor Cyan
    Start-Process -FilePath $java -ArgumentList @('-jar', $jar) `
        -RedirectStandardOutput $log -RedirectStandardError "$log.err" -WindowStyle Hidden | Out-Null

    $health = "http://127.0.0.1:$Port/actuator/health/readiness"
    $ready = $false
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep -Milliseconds 1500
        try {
            $r = Invoke-WebRequest -Uri $health -UseBasicParsing -TimeoutSec 2
            if ($r.StatusCode -eq 200) { $ready = $true; break }
        } catch { }
    }
    if (-not $ready) {
        Write-Host "服务在 90 秒内没有就绪，日志：$log" -ForegroundColor Red
        Get-Content "$log.err" -Encoding Default -Tail 20 -ErrorAction SilentlyContinue
        throw "启动失败"
    }
}

$demo = "http://127.0.0.1:$Port/demo.html"
Write-Host ""
Write-Host "就绪：" -ForegroundColor Green
Write-Host "  在线体验   $demo"
Write-Host "  管理台     http://127.0.0.1:$Port/admin.html   （Token: local-admin-token）"
Write-Host "  指标端点   http://127.0.0.1:$Port/actuator/prometheus"
Write-Host ""
if (-not $NoBrowser) { Start-Process $demo }
