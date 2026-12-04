<#
.SYNOPSIS
    用 backup.ps1 产出的 .sql 回灌数据库，带校验、自动前置备份与结果核对。

.DESCRIPTION
    Flyway 只能向前，没有 down 脚本。生产上某个迁移跑错（比如 V12 建了错的索引、
    V13 加列加错类型），唯一可靠的退路就是「停服务 → 回灌上一份备份 → 修复迁移脚本 → 再启动」。

    这个脚本刻意做成两段式：
    - 不带 -Force：只做校验和预检，打印将要发生的事，不动库。
    - 带 -Force：校验通过后先自动备份当前状态（失败即中止），再回灌。

    回灌不删库、不建库：目标库必须已存在，否则直接报错。这样"灌错库"会在第一步就暴露。

.PARAMETER File
    backup.ps1 产出的 .sql 路径。

.PARAMETER Force
    真正执行回灌。不加时只预检。

.PARAMETER SkipPreBackup
    跳过回灌前的自动备份。仅在当前库已经损坏、mysqldump 无法完成时使用。

.EXAMPLE
    .\scripts\restore.ps1 -File .\backups\faq_platform-20261204-101500.sql

.EXAMPLE
    .\scripts\restore.ps1 -File .\backups\faq_platform-20261204-101500.sql -Force
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$File,
    [switch]$Force,
    [switch]$SkipPreBackup,
    [string]$DbHost = $(if ($env:FAQ_DB_HOST) { $env:FAQ_DB_HOST } else { "127.0.0.1" }),
    [int]$DbPort = 3306,
    [string]$Database = "faq_platform",
    [string]$User = $(if ($env:FAQ_DB_USER) { $env:FAQ_DB_USER } else { "faq" }),
    [string]$Password = $(if ($env:FAQ_DB_PASSWORD) { $env:FAQ_DB_PASSWORD } else { "faq123456" }),
    [string]$MysqlBin = ""
)

$ErrorActionPreference = "Stop"

function Resolve-MysqlTool([string]$name) {
    if ($MysqlBin) {
        $candidate = Join-Path $MysqlBin "$name.exe"
        if (Test-Path $candidate) { return $candidate }
    }
    $cmd = Get-Command "$name.exe" -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($guess in @("D:\MySQL\MySQL Server 26.10\bin", "C:\Program Files\MySQL\MySQL Server 8.0\bin", "C:\Program Files\MySQL\MySQL Server 5.7\bin")) {
        $candidate = Join-Path $guess "$name.exe"
        if (Test-Path $candidate) { return $candidate }
    }
    throw "找不到 $name.exe。请安装 MySQL 客户端，或用 -MysqlBin 指定 bin 目录。"
}

function Invoke-Scalar([string]$sql) {
    $env:MYSQL_PWD = $Password
    try {
        $out = & $mysql "--host=$DbHost" "--port=$DbPort" "--user=$User" "--database=$Database" `
            "--batch" "--skip-column-names" "-e" $sql 2>$null
        return (($out | Select-Object -First 1) -as [string])
    } catch {
        return $null
    } finally {
        Remove-Item Env:\MYSQL_PWD -ErrorAction SilentlyContinue
    }
}

$mysql = Resolve-MysqlTool "mysql"

if (-not (Test-Path -LiteralPath $File)) { throw "备份文件不存在：$File" }
$sqlFile = Get-Item -LiteralPath $File
if ($sqlFile.Length -lt 1024) { throw "备份文件只有 $($sqlFile.Length) 字节，不像是完整备份，拒绝执行。" }

# 库必须存在：这一步同时验证了账号密码、网络与库名
$tableCount = Invoke-Scalar "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
if ($null -eq $tableCount) {
    throw "连不上 $DbHost`:$DbPort/$Database，或账号无权限。请先用 mysql 手工验证连接。"
}

# 校验和：有 .sha256 就强制比对，文件被截断或改动过一律拒绝
$sumPath = [System.IO.Path]::ChangeExtension($sqlFile.FullName, ".sha256")
if (Test-Path -LiteralPath $sumPath) {
    $expected = ((Get-Content -LiteralPath $sumPath -Encoding ascii) -split "\s+")[0].ToLower()
    $actual = (Get-FileHash -LiteralPath $sqlFile.FullName -Algorithm SHA256).Hash.ToLower()
    if ($expected -ne $actual) {
        throw "校验失败：$($sqlFile.Name) 的 sha256 与 $([System.IO.Path]::GetFileName($sumPath)) 不一致（文件已损坏或被修改）。"
    }
    Write-Host "校验通过  sha256=$($actual.Substring(0, 16))…" -ForegroundColor Green
} else {
    Write-Host "未找到 .sha256，跳过校验（不推荐）" -ForegroundColor Yellow
}

$currentFlyway = Invoke-Scalar "SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1"
$backupFlyway = $null
$metaPath = [System.IO.Path]::ChangeExtension($sqlFile.FullName, ".meta.json")
if (Test-Path -LiteralPath $metaPath) {
    $backupFlyway = (Get-Content -LiteralPath $metaPath -Raw -Encoding utf8 | ConvertFrom-Json).flywayVersion
}

Write-Host ""
Write-Host "即将回灌" -ForegroundColor Cyan
Write-Host "  目标库    $DbHost`:$DbPort/$Database（当前 $tableCount 张表，Flyway V$currentFlyway）"
Write-Host "  备份文件  $($sqlFile.FullName)（$([math]::Round($sqlFile.Length / 1MB, 2)) MB，Flyway V$backupFlyway）"
Write-Host "  影响      文件里的表会被 DROP 后重建，库中其它表不受影响；回灌期间服务应停止写入"
Write-Host ""

if ($backupFlyway -and $currentFlyway -and $backupFlyway -ne $currentFlyway) {
    Write-Host "注意：备份的 Flyway 版本(V$backupFlyway) 与当前库(V$currentFlyway) 不同。" -ForegroundColor Yellow
    Write-Host "      回灌后应用启动会从 V$backupFlyway 继续向前迁移；若备份版本更新，需要换回对应版本的程序。" -ForegroundColor Yellow
    Write-Host ""
}

if (-not $Force) {
    Write-Host "预检结束，未做任何修改。确认无误后加 -Force 执行：" -ForegroundColor Yellow
    Write-Host "  .\scripts\restore.ps1 -File `"$($sqlFile.FullName)`" -Force"
    return
}

if (-not $SkipPreBackup) {
    Write-Host "回灌前先备份当前状态…" -ForegroundColor Cyan
    $backupScript = Join-Path $PSScriptRoot "backup.ps1"
    try {
        & $backupScript -DbHost $DbHost -DbPort $DbPort -Database $Database -User $User -Password $Password -Keep 30 -MysqlBin $MysqlBin
        if ($LASTEXITCODE -ne 0) { throw "backup.ps1 退出码 $LASTEXITCODE" }
    } catch {
        throw "回灌前备份失败，已中止（当前库未被修改）：$($_.Exception.Message)`n如果当前库确实已损坏、无法备份，确认后用 -SkipPreBackup 重试。"
    }
}

Write-Host "开始回灌…" -ForegroundColor Cyan
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$errPath = Join-Path $env:TEMP ("faq-restore-{0}.err.txt" -f (Get-Date -Format "yyyyMMddHHmmss"))
$env:MYSQL_PWD = $Password
try {
    $proc = Start-Process -FilePath $mysql `
        -ArgumentList @("--host=$DbHost", "--port=$DbPort", "--user=$User", "--database=$Database", "--default-character-set=utf8mb4") `
        -RedirectStandardInput $sqlFile.FullName -RedirectStandardError $errPath `
        -NoNewWindow -Wait -PassThru
} finally {
    Remove-Item Env:\MYSQL_PWD -ErrorAction SilentlyContinue
}
$sw.Stop()

$detail = if (Test-Path $errPath) { (Get-Content $errPath -Encoding utf8 -ErrorAction SilentlyContinue) -join "`n" } else { "" }
Remove-Item $errPath -Force -ErrorAction SilentlyContinue

if ($proc.ExitCode -ne 0) {
    throw "回灌失败（exit=$($proc.ExitCode)），库可能处于中间状态：`n$detail`n上一次备份仍在 backups 目录，可修复后重试。"
}

# 核对：表数量与 Flyway 版本是否与备份一致
$afterTables = Invoke-Scalar "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
$afterFlyway = Invoke-Scalar "SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1"

Write-Host ""
Write-Host "回灌完成（$([math]::Round($sw.Elapsed.TotalSeconds, 1))s）" -ForegroundColor Green
Write-Host "  表数量    $tableCount → $afterTables"
Write-Host "  Flyway    V$currentFlyway → V$afterFlyway"
if ($backupFlyway -and $afterFlyway -ne $backupFlyway) {
    Write-Host "  警告：回灌后 Flyway 版本与备份记录不一致，请检查 dump 是否完整。" -ForegroundColor Yellow
}
Write-Host ""
Write-Host "下一步：启动服务，确认 Flyway 从 V$afterFlyway 继续迁移且无报错。" -ForegroundColor Cyan
