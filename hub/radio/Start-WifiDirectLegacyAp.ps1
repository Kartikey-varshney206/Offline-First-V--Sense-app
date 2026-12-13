[CmdletBinding()]
param(
    [switch]$Start,
    [string]$Ssid,
    [string]$DeviceHost,
    [int]$AdminPort = 8765,
    [int]$DevicePort = 8766
)

Set-StrictMode -Version Latest
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
. (Join-Path $here 'WifiDirect.Protocol.ps1')
. (Join-Path $here 'WifiDirect.Native.ps1')

if (-not $Start) {
    Write-Host 'No radio action taken.'
    Write-Host 'This is a manual opt-in launcher. Re-run with -Start only after reviewing diagnostics.'
    Write-Host ("Read-only diagnostics: powershell.exe -NoProfile -ExecutionPolicy Bypass -File `"{0}`"" -f (Join-Path $here 'Invoke-WifiDirectDiagnostics.ps1'))
    return
}

if ([string]::IsNullOrWhiteSpace($DeviceHost)) {
    $candidate = @(Get-WifiDirectPrivateIPv4Candidates | Select-Object -First 1)
    if ($candidate.Count -ne 1) {
        throw 'Explicit -DeviceHost private IPv4 is required when no unambiguous private address is available.'
    }
    $DeviceHost = [string]$candidate[0].Address
}
$selectedInterface = @(Get-WifiDirectPrivateIPv4Candidates |
    Where-Object { $_.Address -eq $DeviceHost } |
    Select-Object -First 1)
$selectedInterfaceLabel = if ($selectedInterface.Count -eq 1) {
    [string]$selectedInterface[0].InterfaceAlias
} else {
    '<not currently enumerated; address was still validated as private IPv4>'
}

$credentials = New-WifiDirectTemporaryCredentials
$config = @{
    Ssid = if ([string]::IsNullOrWhiteSpace($Ssid)) { $credentials.Ssid } else { $Ssid }
    Passphrase = $credentials.Passphrase
    DeviceHost = $DeviceHost
    AdminPort = $AdminPort
    DevicePort = $DevicePort
}
$validation = Test-WifiDirectConfig -Config $config
if (-not $validation.Valid) {
    throw ('Configuration rejected before any radio call: ' + ($validation.Errors -join '; '))
}

$session = $null
try {
    Write-Host 'Starting the explicitly requested WinRT Wi-Fi Direct autonomous legacy AP.'
    Write-Host 'No Internet Connection Sharing, bridging, firewall rule, or Mobile Hotspot operation is performed.'
    $session = Start-WifiDirectLegacyAp -Config $config

    # These are the actual values accepted by the publisher, shown once to the
    # person running this manual launcher. They are deliberately not written to
    # a file, transcript, structured log, or diagnostic object.
    Write-Host ''
    Write-Host 'Wi-Fi Direct publisher reports Started.'
    Write-Host ('SSID: ' + $session.Ssid)
    Write-Host ('Temporary local passphrase: ' + $session.Passphrase)
    Write-Host ('Selected interface: ' + $selectedInterfaceLabel)
    Write-Host ('Selected device host/private IPv4: ' + $session.DeviceHost)
    Write-Host ('Admin contract: loopback http://127.0.0.1:' + $session.AdminPort)
    Write-Host ('Device contract: pinned TLS on ' + $session.DeviceHost + ':' + $session.DevicePort)
    Write-Host 'The passphrase is temporary in-memory output. Do not place it in logs or source control.'
    Write-Host 'Press Ctrl+C to stop. The finally block requests publisher cleanup.'

    while ($true) {
        Start-Sleep -Seconds 1
        $status = [string]$session.Publisher.Status
        if ($status -ne 'Started') {
            throw "Publisher left Started state; actual status is '$status'."
        }
    }
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
finally {
    if ($null -ne $session) {
        Stop-WifiDirectLegacyAp -Session $session
    }
}
