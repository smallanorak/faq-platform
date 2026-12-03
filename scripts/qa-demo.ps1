param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$AppId = "demo-app",
    [string]$AppSecret = "demo-secret-please-change",
    [string]$Question = "怎么开通账号",
    [int]$TopK = 3
)

$ErrorActionPreference = "Stop"

$body = @{ question = $Question; topK = $TopK } | ConvertTo-Json -Compress
$method = "POST"
$path = "/openapi/v1/qa/ask"
$timestamp = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$nonce = [guid]::NewGuid().ToString("N")
# 签名串六段：appId\nmethod\npath\ntimestamp\nnonce\nbody
$content = "$AppId`n$method`n$path`n$timestamp`n$nonce`n$body"

$hmac = [System.Security.Cryptography.HMACSHA256]::new()
$hmac.Key = [Text.Encoding]::UTF8.GetBytes($AppSecret)
$hash = $hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($content))
$signature = -join ($hash | ForEach-Object { $_.ToString("x2") })

$headers = @{
    "X-App-Id"    = $AppId
    "X-Timestamp" = "$timestamp"
    "X-Nonce"     = $nonce
    "X-Signature" = $signature
}

Write-Host "POST $BaseUrl/openapi/v1/qa/ask" -ForegroundColor Cyan
Write-Host "question = $Question" -ForegroundColor DarkGray

$response = Invoke-RestMethod -Method Post `
    -Uri "$BaseUrl/openapi/v1/qa/ask" `
    -ContentType "application/json; charset=utf-8" `
    -Headers $headers `
    -Body ([Text.Encoding]::UTF8.GetBytes($body))

$response | ConvertTo-Json -Depth 8
