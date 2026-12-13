param([string]$DeviceHost = '127.0.0.1', [switch]$OpenDashboard)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
if (!(Test-Path (Join-Path $root 'dashboard\dist\index.html'))) { throw 'Dashboard build missing. In hub/dashboard run npm.cmd run build first.' }
$python = Get-Command python -ErrorAction Stop
Write-Host 'V-Sense local Hub: no internet sharing, firewall or startup settings are changed.'
Write-Host 'Offline-only is the first-run policy; Automatic mode can be enabled in the dashboard.'
Write-Host 'Chrome URL: http://127.0.0.1:8765'
Write-Host 'Admin password is generated once in hub/state/admin-password.txt. Enter it locally; do not share it.'
if ($OpenDashboard) { Start-Process 'http://127.0.0.1:8765' }
Push-Location $root
try { & $python.Source server.py --device-host $DeviceHost; if ($LASTEXITCODE -ne 0) { throw "Hub stopped with code $LASTEXITCODE" } }
finally { Pop-Location }
