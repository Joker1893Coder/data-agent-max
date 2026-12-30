[CmdletBinding()]
param(
    [ValidateSet('kimi','minimax')][string]$Provider,
    [string]$BaseUrl = 'http://127.0.0.1:8066',
    [string]$ModelName,
    [string]$ApiBaseUrl,
    [ValidateSet('OPENAI','ANTHROPIC')][string]$Protocol = 'ANTHROPIC',
    [int]$MaxTokens = 4096,
    [switch]$SetDefault,
    [switch]$SkipConnectionTest
)
$ErrorActionPreference = 'Stop'
if (-not $Provider) { throw 'Specify -Provider kimi or -Provider minimax.' }
$defaults = @{
    kimi = @{ model = 'k3-pro'; base = 'https://api.kimi.com/coding/'; env = @('KIMI_API_KEY','MOONSHOT_API_KEY'); title = 'Kimi Coding k3-pro' }
    minimax = @{ model = 'MiniMax-M4'; base = 'https://api.minimaxi.com/anthropic'; env = @('MINIMAX_API_KEY'); title = 'MiniMax M4 (Anthropic)' }
}
if (-not $ModelName) { $ModelName = $defaults[$Provider].model }
if (-not $ApiBaseUrl) { $ApiBaseUrl = $defaults[$Provider].base }
$secret = $null
foreach ($name in $defaults[$Provider].env) {
    $candidate = [Environment]::GetEnvironmentVariable($name)
    if ($candidate) { $secret = $candidate; break }
}
if (-not $secret) { throw "Set one of these environment variables first: $($defaults[$Provider].env -join ', '). No key is printed or written to disk." }

$session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
$adminPassword = if ($env:MAX_ADMIN_PASSWORD) { $env:MAX_ADMIN_PASSWORD } else { 'Admin@123' }
$loginBody = @{ username = 'admin'; password = $adminPassword } | ConvertTo-Json
$login = Invoke-RestMethod -Uri "$BaseUrl/api/auth/login" -Method Post -WebSession $session -ContentType 'application/json; charset=utf-8' -Body $loginBody
if (-not $login.success) { throw 'Administrator login failed.' }
$headers = @{ 'X-CSRF-Token' = $login.data.csrfToken }
$models = Invoke-RestMethod -Uri "$BaseUrl/api/models" -WebSession $session -Headers $headers
$existing = $models.data | Where-Object { $_.provider -eq $Provider } | Select-Object -First 1
if (-not $existing) { throw "No existing $Provider model card was found. Create it in Model Center first." }
$payload = @{
    name = $defaults[$Provider].title
    provider = $Provider
    model = $ModelName
    baseUrl = $ApiBaseUrl
    protocol = $Protocol
    maxTokens = $MaxTokens
    apiKey = $secret
    enabled = $true
    isDefault = [bool]$SetDefault
    temperature = 0.1
    timeoutSeconds = 90
} | ConvertTo-Json
$updated = Invoke-RestMethod -Uri "$BaseUrl/api/models/$($existing.id)" -Method Put -WebSession $session -Headers $headers -ContentType 'application/json; charset=utf-8' -Body $payload
if (-not $updated.success) { throw 'Model configuration update failed.' }
Write-Host "$($updated.data.name) saved with encrypted credential (protocol=$Protocol, model=$ModelName)." -ForegroundColor Green
if ($SetDefault) {
    $activated = Invoke-RestMethod -Uri "$BaseUrl/api/models/$($existing.id)/activate" -Method Post -WebSession $session -Headers $headers -ContentType 'application/json' -Body '{}'
    if (-not $activated.success) { throw 'Model activation failed.' }
}
if (-not $SkipConnectionTest) {
    $test = Invoke-RestMethod -Uri "$BaseUrl/api/models/$($existing.id)/test" -Method Post -WebSession $session -Headers $headers -ContentType 'application/json' -Body '{}' -TimeoutSec 120
    if (-not $test.data.success) { throw "Model connection test failed: $($test.data.message)" }
    Write-Host "Live model test passed in $($test.data.latencyMs) ms: $($test.data.message)" -ForegroundColor Green
}
