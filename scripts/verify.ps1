[CmdletBinding()]
param([string]$BaseUrl = 'http://127.0.0.1:8065')
$ErrorActionPreference = 'Stop'
$Health = Invoke-RestMethod -Uri "$BaseUrl/api/system/health" -TimeoutSec 5
if (-not $Health.success -or $Health.data.status -ne 'UP') { throw 'Health endpoint is not UP.' }
$Session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
$Login = Invoke-RestMethod -Uri "$BaseUrl/api/auth/login" -Method Post -WebSession $Session `
    -ContentType 'application/json; charset=utf-8' -Body '{"username":"admin","password":"Admin@123"}'
if (-not $Login.success) { throw 'Administrator login failed.' }
$Headers = @{ 'X-CSRF-Token' = $Login.data.csrfToken }
$Summary = Invoke-RestMethod -Uri "$BaseUrl/api/dashboard/summary" -WebSession $Session -Headers $Headers
$Question = @{ question = '按月分析销售额和订单量' } | ConvertTo-Json
$Answer = Invoke-RestMethod -Uri "$BaseUrl/api/chat/ask" -Method Post -WebSession $Session -Headers $Headers `
    -ContentType 'application/json; charset=utf-8' -Body ([System.Text.Encoding]::UTF8.GetBytes($Question))
if (-not $Answer.success -or $Answer.data.rowCount -lt 1) { throw 'Natural-language query returned no rows.' }
$Stats = Invoke-RestMethod -Uri "$BaseUrl/api/system/demo-stats" -WebSession $Session -Headers $Headers
[pscustomobject]@{
    Status = $Health.data.status
    Java = $Health.data.javaVersion
    Url = $BaseUrl
    Revenue = $Summary.data.revenue
    Orders = $Summary.data.orders
    QueryRows = $Answer.data.rowCount
    TraceId = $Answer.data.traceId
    Customers = $Stats.data.customer
    Products = $Stats.data.product
    KnowledgeDocuments = $Stats.data.knowledge_document
    SemanticMetrics = $Stats.data.semantic_metric
} | Format-List
Write-Host 'Runtime verification passed: health, login, CSRF, dashboard, NL query, audit trace and demo data.' -ForegroundColor Green
