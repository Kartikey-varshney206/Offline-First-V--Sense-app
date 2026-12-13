Set-StrictMode -Version Latest

# Pure, transport-independent framing and configuration checks. This file never touches
# adapters, WinRT radio APIs, firewall rules, ICS, or Mobile Hotspot settings.
$script:WifiDirectFrameMagic = [byte[]](0x56, 0x53, 0x46, 0x31) # "VSF1"
$script:WifiDirectMaxPayloadBytes = 1MB

function Test-WifiDirectPrivateIPv4 {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$Address
    )

    $ip = $null
    if (-not [System.Net.IPAddress]::TryParse($Address, [ref]$ip)) { return $false }
    $bytes = $ip.GetAddressBytes()
    if ($bytes.Length -ne 4) { return $false }

    return (($bytes[0] -eq 10) -or
            ($bytes[0] -eq 172 -and $bytes[1] -ge 16 -and $bytes[1] -le 31) -or
            ($bytes[0] -eq 192 -and $bytes[1] -eq 168))
}

function Get-WifiDirectPrivateIPv4Candidates {
    [CmdletBinding()]
    param()

    $rows = @()
    try {
        $rows = @(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop |
            Where-Object {
                $_.IPAddress -and
                $_.IPAddress -notlike '127.*' -and
                $_.IPAddress -notlike '169.254.*' -and
                (Test-WifiDirectPrivateIPv4 -Address $_.IPAddress)
            } |
            ForEach-Object {
                [pscustomobject]@{
                    InterfaceAlias = $_.InterfaceAlias
                    InterfaceIndex = $_.InterfaceIndex
                    Address = $_.IPAddress
                    PrefixLength = $_.PrefixLength
                    AddressState = [string]$_.AddressState
                    Source = 'Get-NetIPAddress'
                }
            })
    }
    catch {
        # Windows PowerShell 5.1 normally has Get-NetIPAddress. The fallback is
        # read-only and keeps diagnostics useful on a minimal installation.
        try {
            $rows = @(Get-CimInstance Win32_NetworkAdapterConfiguration -Filter "IPEnabled = TRUE" -ErrorAction Stop |
                ForEach-Object {
                    $adapter = $_
                    @($adapter.IPAddress) |
                        Where-Object { $_ -and (Test-WifiDirectPrivateIPv4 -Address $_) } |
                        ForEach-Object {
                            [pscustomobject]@{
                                InterfaceAlias = $adapter.Description
                                InterfaceIndex = $adapter.Index
                                Address = $_
                                PrefixLength = $null
                                AddressState = 'Unknown'
                                Source = 'Win32_NetworkAdapterConfiguration'
                            }
                        }
                })
        }
        catch {
            $rows = @()
        }
    }

    return @($rows | Sort-Object InterfaceAlias, Address -Unique)
}

function Test-WifiDirectConfig {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [hashtable]$Config
    )

    $errors = New-Object System.Collections.Generic.List[string]
    $ssid = [string]$Config.Ssid
    $passphrase = [string]$Config.Passphrase
    $deviceHost = [string]$Config.DeviceHost
    $adminPort = [int]$Config.AdminPort
    $devicePort = [int]$Config.DevicePort

    if ([string]::IsNullOrWhiteSpace($ssid)) {
        [void]$errors.Add('SSID is required.')
    }
    else {
        $ssidBytes = [System.Text.Encoding]::UTF8.GetByteCount($ssid)
        if ($ssidBytes -lt 1 -or $ssidBytes -gt 32) {
            [void]$errors.Add('SSID must be 1-32 UTF-8 bytes for the WinRT legacy settings.')
        }
    }

    if ([string]::IsNullOrWhiteSpace($passphrase) -or $passphrase.Length -lt 8 -or $passphrase.Length -gt 63) {
        [void]$errors.Add('Temporary passphrase must be 8-63 characters.')
    }

    if ($adminPort -ne 8765) {
        [void]$errors.Add('Admin port must remain loopback-only port 8765.')
    }
    if ($devicePort -ne 8766) {
        [void]$errors.Add('Device port must remain pinned-TLS port 8766.')
    }

    if ([string]::IsNullOrWhiteSpace($deviceHost) -or -not (Test-WifiDirectPrivateIPv4 -Address $deviceHost)) {
        [void]$errors.Add('DeviceHost must be an explicitly selected private IPv4 address.')
    }

    return [pscustomobject]@{
        Valid = ($errors.Count -eq 0)
        Errors = @($errors)
        AdminPort = $adminPort
        DevicePort = $devicePort
        DeviceHost = $deviceHost
        HasSecret = (-not [string]::IsNullOrEmpty($passphrase))
    }
}

function New-WifiDirectFrame {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [ValidateSet('HELO', 'DATA', 'CLOS')]
        [string]$Kind,

        [Parameter(Mandatory = $true)]
        [byte[]]$Payload
    )

    if ($Payload.Length -gt $script:WifiDirectMaxPayloadBytes) {
        throw "Payload exceeds $($script:WifiDirectMaxPayloadBytes) bytes."
    }

    $kindBytes = [System.Text.Encoding]::ASCII.GetBytes($Kind)
    $lengthBytes = [System.BitConverter]::GetBytes([uint32]$Payload.Length)
    # The header is 13 bytes: magic(4), version(1), kind(4), length(4).
    $correctFrame = New-Object byte[] (13 + $Payload.Length)
    [System.Buffer]::BlockCopy($script:WifiDirectFrameMagic, 0, $correctFrame, 0, 4)
    $correctFrame[4] = 1
    [System.Buffer]::BlockCopy($kindBytes, 0, $correctFrame, 5, 4)
    [System.Buffer]::BlockCopy($lengthBytes, 0, $correctFrame, 9, 4)
    if ($Payload.Length -gt 0) {
        [System.Buffer]::BlockCopy($Payload, 0, $correctFrame, 13, $Payload.Length)
    }
    return ,$correctFrame
}

function Read-WifiDirectFrame {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [byte[]]$Frame
    )

    if ($Frame.Length -lt 13) { throw 'Frame is shorter than the 13-byte header.' }
    for ($i = 0; $i -lt 4; $i++) {
        if ($Frame[$i] -ne $script:WifiDirectFrameMagic[$i]) { throw 'Frame magic is invalid.' }
    }
    if ($Frame[4] -ne 1) { throw "Unsupported frame version $($Frame[4])." }

    $kind = [System.Text.Encoding]::ASCII.GetString($Frame, 5, 4)
    if ($kind -notin @('HELO', 'DATA', 'CLOS')) { throw "Unsupported frame kind '$kind'." }
    $payloadLength = [System.BitConverter]::ToUInt32($Frame, 9)
    if ($payloadLength -gt $script:WifiDirectMaxPayloadBytes) { throw 'Frame payload exceeds the configured maximum.' }
    if ($Frame.Length -ne (13 + [int64]$payloadLength)) { throw 'Frame length does not match its payload length.' }

    $payload = New-Object byte[] ([int]$payloadLength)
    if ($payloadLength -gt 0) {
        [System.Buffer]::BlockCopy($Frame, 13, $payload, 0, [int]$payloadLength)
    }
    return [pscustomobject]@{
        Version = [int]$Frame[4]
        Kind = $kind
        PayloadLength = [int]$payloadLength
        Payload = $payload
    }
}

function Invoke-WifiDirectPureValidation {
    [CmdletBinding()]
    param()

    $candidate = @(Get-WifiDirectPrivateIPv4Candidates | Select-Object -First 1)
    $hostAddress = if ($candidate.Count -eq 1) { [string]$candidate[0].Address } else { '192.168.50.10' }
    $config = @{
        Ssid = 'V-Sense-Test'
        Passphrase = 'VSenseTest1234'
        DeviceHost = $hostAddress
        AdminPort = 8765
        DevicePort = 8766
    }
    $configResult = Test-WifiDirectConfig -Config $config
    if (-not $configResult.Valid) { throw ('Valid config rejected: ' + ($configResult.Errors -join '; ')) }

    $payload = [System.Text.Encoding]::UTF8.GetBytes('{"protocol":1,"offline_only":true}')
    $frame = New-WifiDirectFrame -Kind DATA -Payload $payload
    $parsed = Read-WifiDirectFrame -Frame $frame
    if ($parsed.Kind -ne 'DATA' -or $parsed.PayloadLength -ne $payload.Length -or
        [System.Text.Encoding]::UTF8.GetString($parsed.Payload) -ne [System.Text.Encoding]::UTF8.GetString($payload)) {
        throw 'Frame round-trip failed.'
    }

    $badMagic = [byte[]]$frame.Clone()
    $badMagic[0] = 0
    $badMagicRejected = $false
    try { [void](Read-WifiDirectFrame -Frame $badMagic) } catch { $badMagicRejected = $true }
    if (-not $badMagicRejected) { throw 'Invalid frame magic was accepted.' }

    return [pscustomobject]@{
        ConfigValid = $true
        FrameRoundTrip = $true
        InvalidMagicRejected = $true
        RadioTouched = $false
    }
}
