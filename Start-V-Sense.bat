@echo off
setlocal
set "VSENSE_LAUNCHER_FILE=%~f0"
set "VSENSE_PROJECT_ROOT=%~dp0"
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -Command "$source = [IO.File]::ReadAllText($env:VSENSE_LAUNCHER_FILE); $parts = ([regex]'(?m)^# V-SENSE POWERSHELL\r?$').Split($source, 2); if ($parts.Length -ne 2) { throw 'Launcher body missing.' }; & ([scriptblock]::Create($parts[1]))"
set "VSENSE_EXIT=%ERRORLEVEL%"
if not "%VSENSE_EXIT%"=="0" pause
exit /b %VSENSE_EXIT%
# V-SENSE POWERSHELL
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $env:VSENSE_PROJECT_ROOT).Path
$logs = Join-Path $root '.cache\launcher\logs'
$pilot = Join-Path $root '.cache\guardian-hosted-pilot'
$python = Join-Path $root '.venv\Scripts\python.exe'
$dashboard = 'http://127.0.0.1:8765/'
$localMailbox = 'http://127.0.0.1:18767/v1/health'
$ollamaTags = 'http://127.0.0.1:11434/api/tags'
$problems = [System.Collections.Generic.List[string]]::new()

function Get-Json([string]$url) {
    try { Invoke-RestMethod -Uri $url -Headers @{ Accept = 'application/json' } -TimeoutSec 3 }
    catch { $null }
}

function Test-Hub {
    try {
        $page = Invoke-WebRequest -Uri $dashboard -UseBasicParsing -TimeoutSec 3
        $page.StatusCode -eq 200 -and $page.Content -match '<title>V-Sense Hub</title>'
    } catch { $false }
}

function Wait-Ready([scriptblock]$probe, [int]$seconds, $worker = $null) {
    $until = [DateTime]::UtcNow.AddSeconds($seconds)
    do {
        if (& $probe) { return $true }
        if ($null -ne $worker -and $worker.HasExited) { return $false }
        Start-Sleep -Seconds 1
    } while ([DateTime]::UtcNow -lt $until)
    return $false
}

function Start-Worker([string]$name, [string]$exe, [string]$arguments, [string]$directory = $root) {
    if (!(Test-Path -LiteralPath $exe -PathType Leaf)) { throw "Missing program: $exe" }
    Start-Process -FilePath $exe -ArgumentList $arguments -WorkingDirectory $directory -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $logs "$name.log") -RedirectStandardError (Join-Path $logs "$name.error.log")
}

function Run-Step([string]$name, [scriptblock]$action) {
    try { & $action }
    catch {
        $problems.Add($name)
        Write-Warning "$name - $($_.Exception.Message)"
    }
}

function Find-Worker([string]$name, [string]$commandPattern) {
    Get-CimInstance Win32_Process -Filter "Name='$name'" -ErrorAction Stop |
        Where-Object { $_.CommandLine -match $commandPattern } | Select-Object -First 1
}

function Invoke-Docker([string[]]$arguments) {
    $ErrorActionPreference = 'SilentlyContinue'
    $result = & $docker @arguments 2>$null
    $script:dockerExit = $LASTEXITCODE
    $result
}

$mutex = [System.Threading.Mutex]::new($false, 'Local\V-Sense-Start')
$locked = $false
try {
    try { $locked = $mutex.WaitOne(0) }
    catch [System.Threading.AbandonedMutexException] { $locked = $true }
    if (!$locked) { Write-Host 'V-Sense is already starting.'; exit 0 }
    New-Item -ItemType Directory -Path $logs -Force | Out-Null
    Write-Host 'Starting V-Sense'

    Run-Step 'Laptop Hub' {
        if (!(Test-Hub)) {
            if (!(Test-Path -LiteralPath (Join-Path $root 'hub\dashboard\dist\index.html'))) {
                throw 'The Hub dashboard build is missing.'
            }
            $hub = Start-Worker 'hub' $python '"server.py" --device-host 127.0.0.1' (Join-Path $root 'hub')
            if (!(Wait-Ready { Test-Hub } 30 $hub)) { throw 'The dashboard did not become ready. See hub.error.log.' }
        }
        Write-Host "  Hub dashboard ready - ${dashboard}#received"
    }

    Run-Step 'Bluetooth bridge' {
        if (!(Test-Hub)) { throw 'The bridge needs the laptop Hub.' }
        $project = [regex]::Escape($root)
        $running = Find-Worker 'python.exe' "(?i)$project.*mesh_bluetooth\.py"
        if (!$running) {
            $bridge = Start-Worker 'bluetooth-bridge' $python '"hub\radio\mesh_bluetooth.py"'
            $bridgeLog = Join-Path $logs 'bluetooth-bridge.log'
            if (!(Wait-Ready { (Test-Path -LiteralPath $bridgeLog) -and
                (Select-String -LiteralPath $bridgeLog -SimpleMatch 'Bluetooth bridge ready for paired devices' -Quiet)
            } 25 $bridge)) { throw 'The bridge did not start. Confirm Windows Bluetooth is on and see bluetooth-bridge.error.log.' }
        }
        Write-Host '  Bluetooth bridge running - paired relay phones can connect'
    }

    Run-Step 'Guardian mailbox' {
        $server = Join-Path $pilot 'serve_mailbox.py'
        $tunnelFile = Join-Path $pilot 'tunnel-id.txt'
        $addressFile = Join-Path $pilot 'public-address.txt'
        $tunnelCli = Join-Path $pilot 'devtunnel.exe'
        foreach ($file in @($server, $tunnelFile, $addressFile, $tunnelCli, (Join-Path $pilot 'mailbox.sqlite3'))) {
            if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw 'This checkout is missing the existing Guardian mailbox pilot setup.' }
        }
        $id = (Get-Content -LiteralPath $tunnelFile -Raw).Trim()
        $address = (Get-Content -LiteralPath $addressFile -Raw).Trim().TrimEnd('/')
        if ($id -notmatch '^[a-zA-Z0-9.-]+$' -or $address -notmatch '^https://[a-zA-Z0-9.-]+\.devtunnels\.ms$') {
            throw 'The saved Dev Tunnel address or ID is invalid.'
        }
        if ((Get-Json $localMailbox).ok -ne $true) {
            $databaseUrl = [Environment]::GetEnvironmentVariable('VSENSE_MAILBOX_DATABASE_URL', 'Process')
            try {
                [Environment]::SetEnvironmentVariable('VSENSE_MAILBOX_DATABASE_URL', $null, 'Process')
                $mailbox = Start-Worker 'guardian-mailbox' $python ('"' + $server + '"')
            } finally {
                [Environment]::SetEnvironmentVariable('VSENSE_MAILBOX_DATABASE_URL', $databaseUrl, 'Process')
            }
            if (!(Wait-Ready { (Get-Json $localMailbox).ok -eq $true } 25 $mailbox)) {
                throw 'The local mailbox did not start. See guardian-mailbox.error.log.'
            }
        }
        $health = "$address/v1/health"
        if ((Get-Json $health).ok -ne $true) {
            $existing = Find-Worker 'devtunnel.exe' ('\bhost\b.*' + [regex]::Escape($id))
            $tunnel = $null
            if (!$existing) { $tunnel = Start-Worker 'guardian-tunnel' $tunnelCli "host $id" $pilot }
            if (!(Wait-Ready { (Get-Json $health).ok -eq $true } 35 $tunnel)) {
                throw 'The mailbox is running locally but its public address is unavailable. Check internet, Dev Tunnels sign-in and the access expiry. See guardian-tunnel.error.log if the tunnel was restarted.'
            }
        }
        Write-Host "  Guardian mailbox ready - $address"
    }

    Run-Step 'Local vision fallback' {
        $models = Get-Json $ollamaTags
        if ($null -eq $models) {
            $command = Get-Command docker.exe -ErrorAction SilentlyContinue
            $docker = if ($command) { $command.Source } else { Join-Path $env:LOCALAPPDATA 'Programs\DockerDesktop\resources\bin\docker.exe' }
            if (!(Test-Path -LiteralPath $docker -PathType Leaf)) { throw 'Docker Desktop is missing.' }
            Invoke-Docker -arguments @('info', '--format', '{{.ServerVersion}}') | Out-Null
            if ($script:dockerExit -ne 0) {
                $desktop = Start-Worker 'docker-desktop' $docker 'desktop start --detach'
                if (!(Wait-Ready {
                    Invoke-Docker -arguments @('info', '--format', '{{.ServerVersion}}') | Out-Null
                    $script:dockerExit -eq 0
                } 55)) { throw 'Docker Desktop did not become ready. See docker-desktop.error.log.' }
            }
            Invoke-Docker -arguments @('start', 'vsense-local-vision') | Out-Null
            if ($script:dockerExit -ne 0) { throw 'Could not start the existing vsense-local-vision container.' }
            if (!(Wait-Ready { $null -ne (Get-Json $ollamaTags) } 30)) { throw 'Ollama did not respond on port 11434.' }
            $models = Get-Json $ollamaTags
        }
        if ('moondream:latest' -notin @($models.models.name)) { throw 'Ollama responded, but moondream:latest is missing.' }
        Write-Host '  Local vision ready - moondream:latest'
    }

    if ($env:VSENSE_NO_BROWSER -ne '1' -and (Test-Hub)) {
        Run-Step 'Open dashboard' { Start-Process "${dashboard}#received" }
    }
    if ($problems.Count -gt 0) {
        Write-Host "Check the warnings above. Startup logs are in $logs"
        exit 1
    }
    Write-Host 'V-Sense is ready. The services continue running when this window closes.'
    exit 0
} finally {
    if ($locked) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
}
