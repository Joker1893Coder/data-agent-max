[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$PidFile = Join-Path $Root 'logs\application.pid'
if (-not (Test-Path $PidFile)) {
    Write-Host 'No managed Data Agent Max PID file found.'
    exit 0
}
$ResolvedPidFile = (Resolve-Path $PidFile).Path
if (-not $ResolvedPidFile.StartsWith((Resolve-Path $Root).Path, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw 'Refusing to read a PID file outside the project.'
}
$ProcessId = [int][System.IO.File]::ReadAllText($ResolvedPidFile).Trim()
$Process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
if ($null -eq $Process) {
    Remove-Item -LiteralPath $ResolvedPidFile
    Write-Host 'Process is already stopped.'
    exit 0
}
if ($Process.ProcessName -ne 'java') {
    throw "PID $ProcessId is not a Java process; refusing to stop it."
}
Stop-Process -Id $ProcessId
$Process.WaitForExit()
Remove-Item -LiteralPath $ResolvedPidFile
Write-Host "Data Agent Max stopped (PID $ProcessId)." -ForegroundColor Green
