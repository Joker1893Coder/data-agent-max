[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$App = Join-Path $Root 'data-agent-max-app'
$Maven = if ($env:MAVEN_HOME) { Join-Path $env:MAVEN_HOME 'bin\mvn.cmd' } else { Join-Path $Root 'mvnw.cmd' }
& $Maven -f (Join-Path $App 'pom.xml') test
if ($LASTEXITCODE -ne 0) { throw "Backend tests failed: $LASTEXITCODE" }

$UiRunner = Join-Path $App 'src\test\ui\scripts\run-tests.mjs'
$UiChecker = Join-Path $App 'src\test\ui\scripts\check.mjs'
if ((Test-Path $UiRunner) -and (Test-Path $UiChecker)) {
    $Node = Get-Command node -ErrorAction SilentlyContinue
    if (-not $Node -and $env:NODE_HOME) { $Node = Get-Item (Join-Path $env:NODE_HOME 'node.exe') }
    if (-not $Node) { throw 'UI tests exist but Node 22+ was not found. Set NODE_HOME or add node to PATH.' }
    $NodePath = if ($Node -is [System.Management.Automation.CommandInfo]) { $Node.Source } else { $Node.FullName }
    & $NodePath $UiRunner
    if ($LASTEXITCODE -ne 0) { throw "UI tests failed: $LASTEXITCODE" }
    & $NodePath $UiChecker
    if ($LASTEXITCODE -ne 0) { throw "UI syntax checks failed: $LASTEXITCODE" }
}
Write-Host 'All discovered backend and UI tests passed.' -ForegroundColor Green
