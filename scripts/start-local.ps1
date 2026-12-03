param(
    [int]$Port = 8080,
    [switch]$Rebuild
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
$maven = if ($env:MAVEN_HOME) { Join-Path $env:MAVEN_HOME "bin\mvn.cmd" } else { "mvn" }
$jar = Join-Path $root "faq-platform-server\target\faq-platform-server.jar"

if ($Rebuild -or -not (Test-Path $jar)) {
    Write-Host "构建中：$maven" -ForegroundColor Cyan
    & $maven -B -q -f (Join-Path $root "pom.xml") -pl faq-platform-server -am package -DskipTests
}

$env:FAQ_SERVER_PORT = "$Port"
Write-Host "启动 FAQ Platform，端口 $Port（Ctrl+C 停止）" -ForegroundColor Green
& $java -jar $jar
