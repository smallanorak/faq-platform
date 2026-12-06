#requires -version 7
<#
.SYNOPSIS
    为外部系统（默认 LiteERP）开通 FAQ Platform 接入：注册控制台账号 → 申请 appId/appSecret → 输出配置。

.DESCRIPTION
    走的是门户自带的「注册 + 自助申请凭据」接口，不发 SQL、不碰加密列：
    平台用同一套代码生成 appId、加密落库，脚本只负责把三步串起来并把结果打印成
    可以直接填进接入方后台的 JSON。

    账号已存在时自动转为登录，重复执行是安全的（但每次都会新申请一条凭据，
    受 faq.console.max-apps-per-tenant 限制，默认 3 条）。

.PARAMETER BaseUrl
    FAQ Platform 地址，如 http://127.0.0.1:8080

.PARAMETER Phone
    控制台账号手机号（11 位）

.PARAMETER Password
    口令，8-64 位；账号已存在时必须与注册时一致

.PARAMETER SmsCode
    短信验证码。不传时脚本会调发码接口，若服务端开了 FAQ_CONSOLE_LOG_SMS_CODE 则直接回显验证码

.PARAMETER TenantName
    首次注册时创建的租户名

.PARAMETER AppName
    凭据名称，便于在门户列表里区分

.PARAMETER OutFile
    把结果写到文件（JSON），不传只打印

.EXAMPLE
    pwsh scripts/onboard-erp.ps1 -BaseUrl http://127.0.0.1:8080 -Phone 13800000009 -Password 'Erp@2026pass' -TenantName 'LiteERP 企业版'
#>
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [Parameter(Mandatory = $true)][string]$Phone,
    [Parameter(Mandatory = $true)][string]$Password,
    [string]$SmsCode,
    [string]$TenantName = 'LiteERP 企业版',
    [string]$AppName = 'LiteERP 生产对接',
    [string]$OutFile
)

$ErrorActionPreference = 'Stop'
$BaseUrl = $BaseUrl.TrimEnd('/')

function Write-Step($text) { Write-Host "==> $text" -ForegroundColor Cyan }

function Invoke-Json($method, $path, $body, $session, $headers = @{}) {
    $params = @{
        Uri         = "$BaseUrl$path"
        Method      = $method
        ContentType = 'application/json; charset=utf-8'
    }
    if ($body) { $params.Body = ($body | ConvertTo-Json -Depth 5) }
    if ($session) { $params.WebSession = $session }
    if ($headers.Count -gt 0) { $params.Headers = $headers }
    return Invoke-RestMethod @params
}

# ---------- 1. 发码（需要时） ----------
if (-not $SmsCode) {
    Write-Step "发送注册验证码到 $Phone"
    $send = Invoke-Json POST '/api/v1/console/auth/sms/send' @{ phone = $Phone; scene = 'REGISTER' }
    $SmsCode = $send.data.devCode
    if (-not $SmsCode) {
        throw '服务端没有回显验证码（FAQ_CONSOLE_LOG_SMS_CODE=false）。请带上 -SmsCode 参数重跑。'
    }
}

# ---------- 2. 注册（已存在则登录） ----------
Write-Step '注册控制台账号并开通租户'
$registered = $false
try {
    Invoke-Json POST '/api/v1/console/auth/register' @{
        phone      = $Phone
        smsCode    = $SmsCode
        password   = $Password
        tenantName = $TenantName
    } | Out-Null
    $registered = $true
    Write-Host '    账号创建成功'
} catch {
    $message = $_.ErrorDetails.Message
    if ($message -match '已注册|已存在') {
        Write-Host '    账号已存在，转为登录'
    } else {
        throw "注册失败：$message"
    }
}

Write-Step '登录控制台'
$login = Invoke-RestMethod "$BaseUrl/api/v1/console/auth/login" -Method Post `
    -ContentType 'application/json' -SessionVariable session `
    -Body (@{ phone = $Phone; password = $Password } | ConvertTo-Json)
$tenantId = $login.data.tenantId
Write-Host "    租户：$($login.data.tenantName) ($tenantId)"

# CSRF 双提交：写请求要带与会话 Cookie 配套的令牌
$csrf = ($session.Cookies.GetCookies($BaseUrl) | Where-Object { $_.Name -like '*csrf*' } | Select-Object -First 1).Value
if (-not $csrf) { throw '没拿到 CSRF Cookie，检查 FAQ 平台会话配置' }

# ---------- 3. 申请凭据 ----------
Write-Step "申请接入凭据：$AppName"
$issued = Invoke-Json POST '/api/v1/console/apps' @{
    name   = $AppName
    remark = '由 onboard-erp.ps1 自动申请'
} $session @{ 'X-CSRF-Token' = $csrf }

# ---------- 4. 输出配置 ----------
$config = [ordered]@{
    baseUrl   = $BaseUrl
    appId     = $issued.data.app.appId
    appSecret = $issued.data.secret
    tenantId  = $tenantId
}

Write-Host ''
Write-Host '把下面三个值填进接入方的「智能助手接入」页面（appSecret 只显示这一次）：' -ForegroundColor Yellow
$config | ConvertTo-Json | Write-Host

if ($OutFile) {
    $config | ConvertTo-Json | Set-Content -Path $OutFile -Encoding utf8
    Write-Host "已写入 $OutFile" -ForegroundColor Green
}

if ($registered) {
    Write-Host ''
    Write-Host '提示：新租户默认 TRIAL 套餐，到期后远程调用会被平台拒绝，注意在门户里续费或升级。' -ForegroundColor DarkGray
}