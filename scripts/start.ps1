[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [int]$Port = 8065,
    [int]$SeedOrders = 120000
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Jar = Join-Path $Root 'data-agent-max-app\target\data-agent-max.jar'
$LogDir = Join-Path $Root 'logs'
$TempDir = Join-Path $Root 'tmp'
$null = New-Item -ItemType Directory -Force $LogDir,$TempDir

# Load simple KEY=VALUE pairs without evaluating shell content.
$EnvFile = Join-Path $Root '.env'
if (Test-Path $EnvFile) {
    foreach ($line in [System.IO.File]::ReadLines($EnvFile)) {
        if ($line -match '^\s*([A-Z][A-Z0-9_]*)\s*=\s*(.*)\s*$' -and -not $line.Trim().StartsWith('#')) {
            $name = $Matches[1]
            $value = $Matches[2].Trim().Trim('"').Trim("'")
            if (-not [Environment]::GetEnvironmentVariable($name)) {
                [Environment]::SetEnvironmentVariable($name, $value, 'Process')
            }
        }
    }
}
$env:MAX_PORT = "$Port"
$env:MAX_SEED_ORDERS = "$SeedOrders"

$Java = (Get-Command java -ErrorAction Stop).Source
$VersionOutput = (& cmd.exe /d /s /c "`"$Java`" -version 2>&1" | Out-String)
if ($VersionOutput -notmatch 'version "21[\.\"]') {
    throw "Data Agent Max requires JDK 21. Current: $VersionOutput"
}
# Resolve javapath wrappers to the real JVM so PID tracking and graceful stop are reliable.
$JavaSettings = (& cmd.exe /d /s /c "`"$Java`" -XshowSettings:properties -version 2>&1" | Out-String)
if ($JavaSettings -match '(?m)^\s*java\.home\s*=\s*(.+?)\s*$') {
    $DirectJava = Join-Path $Matches[1] 'bin\java.exe'
    if (Test-Path $DirectJava) { $Java = $DirectJava }
}

$Existing = $null
try { $Existing = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/api/system/health" -TimeoutSec 2 }
catch {
    if ($_.Exception.Response) { throw "Port $Port is occupied by another HTTP service. Use -Port 8066 or another free port." }
}
if ($Existing.success) {
    Write-Host "Data Agent Max is already running at http://127.0.0.1:$Port" -ForegroundColor Green
    exit 0
}

if (-not $SkipBuild -or -not (Test-Path $Jar)) {
    $Maven = if ($env:MAVEN_HOME) { Join-Path $env:MAVEN_HOME 'bin\mvn.cmd' } else { Join-Path $Root 'mvnw.cmd' }
    & $Maven -f (Join-Path $Root 'data-agent-max-app\pom.xml') '-DskipTests' package
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed: $LASTEXITCODE" }
}

$Stdout = Join-Path $LogDir 'application.log'
$Stderr = Join-Path $LogDir 'application-error.log'
$Process = Start-Process -FilePath $Java -ArgumentList "-Djava.io.tmpdir=$TempDir",'-jar', $Jar -WorkingDirectory $Root `
    -RedirectStandardOutput $Stdout -RedirectStandardError $Stderr -PassThru
[System.IO.File]::WriteAllText((Join-Path $LogDir 'application.pid'), "$($Process.Id)")
Write-Host "Starting Data Agent Max (PID $($Process.Id)); seeding $SeedOrders orders on first run…" -ForegroundColor Cyan

for ($attempt = 0; $attempt -lt 120; $attempt++) {
    Start-Sleep -Seconds 2
    if ($Process.HasExited) {
        throw "Application exited with $($Process.ExitCode). See $Stderr and $Stdout"
    }
    try {
        $Health = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/api/system/health" -TimeoutSec 2
        if ($Health.success -and $Health.data.status -eq 'UP') {
            Write-Host "`nData Agent Max is ready: http://127.0.0.1:$Port" -ForegroundColor Green
            Write-Host 'Accounts: admin/Admin@123 · analyst/Analyst@123 · viewer/Viewer@123'
            Write-Host "Orders: $($Health.data.orderCount) · Java: $($Health.data.javaVersion)"
            exit 0
        }
    } catch {}
}
throw 'Startup health check timed out. Inspect logs/application.log and logs/application-error.log.'
