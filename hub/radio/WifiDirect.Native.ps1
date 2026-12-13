Set-StrictMode -Version Latest

function Import-WifiDirectWinRtProjection {
    [CmdletBinding()]
    param()

    try {
        Add-Type -AssemblyName System.Runtime.WindowsRuntime -ErrorAction Stop
    }
    catch {
        try {
            [void][System.Reflection.Assembly]::Load('System.Runtime.WindowsRuntime')
        }
        catch {
            return [pscustomobject]@{
                Loaded = $false
                Detail = 'System.Runtime.WindowsRuntime could not be loaded; no WinRT calls were made.'
            }
        }
    }

    return [pscustomobject]@{
        Loaded = $true
        Detail = 'PowerShell Windows Runtime projection loaded through the installed runtime; no SDK install is required.'
    }
}

function Resolve-WifiDirectWinRtType {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$Name
    )

    $typeNames = @(
        "$Name, Windows, ContentType=WindowsRuntime",
        "$Name, Windows"
    )
    foreach ($typeName in $typeNames) {
        try {
            $resolved = [System.Type]::GetType($typeName, $false)
            if ($null -ne $resolved) { return $resolved }
        }
        catch { }
    }

    foreach ($assembly in [System.AppDomain]::CurrentDomain.GetAssemblies()) {
        try {
            $resolved = $assembly.GetType($Name, $false)
            if ($null -ne $resolved) { return $resolved }
        }
        catch { }
    }
    return $null
}

function Get-WifiDirectApiStatus {
    [CmdletBinding()]
    param()

    $projection = Import-WifiDirectWinRtProjection
    if (-not $projection.Loaded) {
        return [pscustomobject]@{
            Available = $false
            ProjectionLoaded = $false
            PublisherType = $false
            AdvertisementType = $false
            LegacySettingsType = $false
            PublisherConstructed = $false
            CurrentPublisherStatus = 'UNAVAILABLE'
            AdvertisingStarted = $false
            Detail = $projection.Detail
        }
    }

    $publisherType = Resolve-WifiDirectWinRtType -Name 'Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher'
    $advertisementType = Resolve-WifiDirectWinRtType -Name 'Windows.Devices.WiFiDirect.WiFiDirectAdvertisement'
    $legacySettingsType = Resolve-WifiDirectWinRtType -Name 'Windows.Devices.WiFiDirect.WiFiDirectLegacySettings'
    $publisher = $null
    $constructed = $false
    $status = 'NOT_CONSTRUCTED'
    $detail = 'WinRT types were not all resolved.'

    if ($null -ne $publisherType) {
        try {
            # Construction is intentionally read-only: Start() is never called here.
            $publisher = [System.Activator]::CreateInstance($publisherType)
            $constructed = $true
            $status = [string]$publisher.Status
            $detail = 'Publisher constructed for capability inspection; advertisement was not started.'
        }
        catch {
            $detail = 'Publisher type resolved but construction failed: ' + $_.Exception.Message
        }
    }

    return [pscustomobject]@{
        Available = ($projection.Loaded -and $null -ne $publisherType -and $null -ne $advertisementType -and $null -ne $legacySettingsType -and $constructed)
        ProjectionLoaded = [bool]$projection.Loaded
        PublisherType = ($null -ne $publisherType)
        AdvertisementType = ($null -ne $advertisementType)
        LegacySettingsType = ($null -ne $legacySettingsType)
        PublisherConstructed = $constructed
        CurrentPublisherStatus = $status
        AdvertisingStarted = $false
        Detail = $detail
    }
}

function New-WifiDirectTemporaryCredentials {
    [CmdletBinding()]
    param(
        [string]$SsidPrefix = 'V-Sense'
    )

    $random = New-Object byte[] 6
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($random) } finally { $rng.Dispose() }
    $suffix = ([System.BitConverter]::ToString($random) -replace '-', '').ToLowerInvariant()
    $passphraseAlphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $passphraseBytes = New-Object byte[] 18
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($passphraseBytes) } finally { $rng.Dispose() }
    $passphraseChars = New-Object System.Collections.Generic.List[char]
    foreach ($byte in $passphraseBytes) {
        [void]$passphraseChars.Add($passphraseAlphabet[[int]$byte % $passphraseAlphabet.Length])
    }

    return [pscustomobject]@{
        Ssid = (($SsidPrefix + '-' + $suffix).Substring(0, [Math]::Min(32, ($SsidPrefix + '-' + $suffix).Length)))
        Passphrase = (-join $passphraseChars)
    }
}

function ConvertTo-WifiDirectStartFailure {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [System.Management.Automation.ErrorRecord]$ErrorRecord
    )

    $exception = $ErrorRecord.Exception
    $hresult = 0
    try { $hresult = [uint32]$exception.HResult } catch { }
    $hex = ('0x{0:X8}' -f $hresult)
    $message = $exception.Message
    if ($hresult -eq [uint32]0x80070020) {
        $message = "Windows reported $hex (sharing violation / resource busy). Another radio publisher, group, or process may own the interface; no success is assumed. Stop that owner or retry after it exits. Original: $message"
    }
    elseif ($exception -is [System.UnauthorizedAccessException] -or $hresult -eq [uint32]0x80070005) {
        $message = "Permission denied ($hex). The current user cannot start this publisher; no elevation or system policy change was attempted. Original: $message"
    }
    else {
        $message = "WinRT Wi-Fi Direct start failed with $hex. No success is assumed. Original: $message"
    }
    return [System.InvalidOperationException]::new($message, $exception)
}

function Start-WifiDirectLegacyAp {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [hashtable]$Config
    )

    $validation = Test-WifiDirectConfig -Config $Config
    if (-not $validation.Valid) {
        throw ('Refusing to start: ' + ($validation.Errors -join '; '))
    }

    $api = Get-WifiDirectApiStatus
    if (-not $api.Available) {
        throw ('Refusing to start because WinRT Wi-Fi Direct capability was not validated: ' + $api.Detail)
    }

    $publisherType = Resolve-WifiDirectWinRtType -Name 'Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher'
    $publisher = $null
    try {
        $publisher = [System.Activator]::CreateInstance($publisherType)
        $advertisement = $publisher.Advertisement
        $advertisement.IsAutonomousGroupEnabled = $true
        $advertisement.LegacySettings.IsEnabled = $true
        $advertisement.LegacySettings.Ssid = [string]$Config.Ssid
        $advertisement.LegacySettings.Passphrase = [string]$Config.Passphrase

        # This is the only operation in the helper that can create a local group.
        # It is reachable only from the explicit -Start launcher path.
        $publisher.Start()
        $started = $false
        for ($i = 0; $i -lt 50; $i++) {
            Start-Sleep -Milliseconds 200
            $status = [string]$publisher.Status
            if ($status -eq 'Started') { $started = $true; break }
            if ($status -in @('Aborted', 'Stopped')) { break }
        }
        $finalStatus = [string]$publisher.Status
        if (-not $started) {
            throw "Publisher did not report Started (actual status: $finalStatus)."
        }

        return [pscustomobject]@{
            Publisher = $publisher
            Ssid = [string]$Config.Ssid
            Passphrase = [string]$Config.Passphrase
            DeviceHost = [string]$Config.DeviceHost
            AdminPort = [int]$Config.AdminPort
            DevicePort = [int]$Config.DevicePort
            Status = $finalStatus
            StartedAt = [DateTimeOffset]::Now
        }
    }
    catch {
        if ($null -ne $publisher) {
            try { $publisher.Stop() } catch { }
        }
        throw (ConvertTo-WifiDirectStartFailure -ErrorRecord $_)
    }
}

function Stop-WifiDirectLegacyAp {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [pscustomobject]$Session
    )

    if ($null -eq $Session.Publisher) { return }
    try {
        $Session.Publisher.Stop()
        Write-Host ('Wi-Fi Direct legacy AP stop requested; final publisher status: ' + [string]$Session.Publisher.Status)
    }
    catch {
        Write-Warning ('Wi-Fi Direct cleanup could not confirm Stop(): ' + $_.Exception.Message)
    }
}
