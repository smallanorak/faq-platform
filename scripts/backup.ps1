<#
.SYNOPSIS
    备份 faq_platform 数据库，产出可直接回灌的 .sql、校验文件与元信息。

.DESCRIPTION
    为什么要单独写脚本而不是让客户自己敲 mysqldump：
    1) 参数容易漏。--single-transaction 保证 InnoDB 一致性快照且不锁表；漏了就可能拿到半新半旧的数据。
    2) 回灌靠 mysql < file，Windows 下用管道会走 PowerShell 的字符串编码，中文会乱；这里用文件句柄直连。
    3) 备份必须带 flyway_schema_history。少了它，回滚后应用启动会以为一个迁移都没跑过。
    4) 备份没校验等于没备份。这里同时产出 .sha256 与 .meta.json（含 Flyway 最高版本、构建来源）。

.PARAMETER OutDir
    备份目录，默认 <仓库>/backups。

.PARAMETER Keep
    保留最近几份（按文件时间倒序），默认 7。超出的连同 .sha256/.meta.json 一并清理。

.PARAMETER NoTablespaces
    默认 $true，给 mysqldump 加 --no-tablespaces，避免非 root 账号因缺 PROCESS 权限而失败。
    MySQL 5.7.30 以前的客户端不认识该参数，遇到 "unknown option" 时传 -NoTablespaces:$false。

.EXAMPLE
    .\scripts\backup.ps1

.EXAMPLE
    .\scripts\backup.ps1 -OutDir E:\db-backup -Keep 14 -Password 'xxx'
#>
param(
    [string]$OutDir = (Join-Path (Split-Path $PSScriptRoot -Parent) "backups"),
    [int]$Keep = 7,
    [string]$DbHost = $(if ($env:FAQ_DB_HOST) { $env:FAQ_DB_HOST } else { "127.0.0.1" }),
    [int]$DbPort = 3306,
    [string]$Database = "faq_platform",
    [string]$User = $(if ($env:FAQ_DB_USER) { $env:FAQ_DB_USER } else { "faq" }),
    [string]$Password = $(if ($env:FAQ_DB_PASSWORD) { $env:FAQ_DB_PASSWORD } else { "faq123456" }),
    [string]$MysqlBin = "",
    [bool]$NoTablespaces = $true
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
    # 密码走 MYSQL_PWD 而不是命令行：命令行会出现在进程列表和审计日志里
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

$dump = Resolve-MysqlTool "mysqldump"
$mysql = Resolve-MysqlTool "mysql"

if (-not (Test-Path $OutDir)) {
    New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
}

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$base = Join-Path $OutDir "$Database-$stamp"
$sqlPath = "$base.sql"
$errPath = "$base.err.txt"
$metaPath = "$base.meta.json"
$sumPath = "$base.sha256"

Write-Host "备份 $Database @ $DbHost`:$DbPort → $sqlPath" -ForegroundColor Cyan
$sw = [System.Diagnostics.Stopwatch]::StartNew()

$dumpArgs = @(
    "--host=$DbHost", "--port=$DbPort", "--user=$User",
    "--default-character-set=utf8mb4",
    "--single-transaction", "--quick",
    "--routines", "--triggers", "--events",
    "--set-gtid-purged=OFF",
    "--hex-blob"
)
if ($NoTablespaces) { $dumpArgs += "--no-tablespaces" }
# 不带 --databases：输出里就没有 CREATE DATABASE / USE，回灌目标库由 restore.ps1 显式指定，
# 避免"手滑灌到生产另一个库"这类事故。
$dumpArgs += $Database

$env:MYSQL_PWD = $Password
try {
    $proc = Start-Process -FilePath $dump -ArgumentList $dumpArgs `
        -RedirectStandardOutput $sqlPath -RedirectStandardError $errPath `
        -NoNewWindow -Wait -PassThru
} finally {
    Remove-Item Env:\MYSQL_PWD -ErrorAction SilentlyContinue
}

if ($proc.ExitCode -ne 0) {
    $detail = if (Test-Path $errPath) { (Get-Content $errPath -Encoding utf8 -ErrorAction SilentlyContinue) -join "`n" } else { "" }
    Remove-Item $sqlPath -Force -ErrorAction SilentlyContinue
    throw "mysqldump 失败（exit=$($proc.ExitCode)）：$detail"
}

$sw.Stop()
$file = Get-Item $sqlPath
if ($file.Length -lt 1024) {
    # 几百字节的 dump 基本只有表头，说明库是空的或连错了库
    Write-Host "警告：备份文件仅 $($file.Length) 字节，请确认库名与账号是否正确。" -ForegroundColor Yellow
}

# 校验：sha256 用来在回灌前确认文件没被截断/改过
$hash = (Get-FileHash -Path $sqlPath -Algorithm SHA256).Hash.ToLower()
"$hash  $($file.Name)" | Set-Content -Path $sumPath -Encoding ascii

$flywayVersion = Invoke-Scalar "SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1"
$tableCount = Invoke-Scalar "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()"
$dumpVersion = (& $dump --version 2>$null | Select-Object -First 1)

$meta = [ordered]@{
    database       = $Database
    host           = "${DbHost}:${DbPort}"
    createdAt      = (Get-Date).ToString("yyyy-MM-ddTHH:mm:sszzz")
    elapsedSeconds = [math]::Round($sw.Elapsed.TotalSeconds, 1)
    bytes          = $file.Length
    tableCount     = $tableCount
    flywayVersion  = $flywayVersion
    sha256         = $hash
    mysqldump      = $dumpVersion
    operator       = "$env:USERDOMAIN\$env:USERNAME"
    machine        = $env:COMPUTERNAME
}
$meta | ConvertTo-Json -Depth 3 | Set-Content -Path $metaPath -Encoding utf8

Remove-Item $errPath -Force -ErrorAction SilentlyContinue

# 保留策略：只清理本脚本产出的同名模式文件
$all = Get-ChildItem -Path $OutDir -Filter "$Database-*.sql" | Sort-Object LastWriteTime -Descending
if ($all.Count -gt $Keep) {
    $expired = $all | Select-Object -Skip $Keep
    foreach ($old in $expired) {
        $oldBase = [System.IO.Path]::ChangeExtension($old.FullName, $null)
        Remove-Item $old.FullName -Force
        Remove-Item "$oldBase.sha256" -Force -ErrorAction SilentlyContinue
        Remove-Item "$oldBase.meta.json" -Force -ErrorAction SilentlyContinue
        Write-Host "  清理过期备份 $($old.Name)" -ForegroundColor DarkGray
    }
}

Write-Host ""
Write-Host "备份完成" -ForegroundColor Green
Write-Host "  文件      $sqlPath"
Write-Host "  大小      $([math]::Round($file.Length / 1MB, 2)) MB（$tableCount 张表，Flyway V$flywayVersion）"
Write-Host "  耗时      $([math]::Round($sw.Elapsed.TotalSeconds, 1))s"
Write-Host "  校验      $sumPath"
Write-Host "  回灌      .\scripts\restore.ps1 -File `"$sqlPath`" -Force"
