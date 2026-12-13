[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
. (Join-Path $here 'WifiDirect.Protocol.ps1')

$checks = New-Object System.Collections.Generic.List[string]
function Assert-WifiDirectTest {
    param([bool]$Condition, [string]$Name)
    if (-not $Condition) { throw "FAIL: $Name" }
    [void]$checks.Add($Name)
}

$validConfig = @{
    Ssid = 'V-Sense-Test'
    Passphrase = 'VSenseTest1234'
    DeviceHost = '192.168.50.10'
    AdminPort = 8765
    DevicePort = 8766
}
$valid = Test-WifiDirectConfig -Config $validConfig
Assert-WifiDirectTest $valid.Valid 'valid legacy-AP configuration accepted'

$invalidPort = @{
    Ssid = 'V-Sense-Test'
    Passphrase = 'VSenseTest1234'
    DeviceHost = '192.168.50.10'
    AdminPort = 8766
    DevicePort = 8765
}
$invalid = Test-WifiDirectConfig -Config $invalidPort
Assert-WifiDirectTest (-not $invalid.Valid) 'admin/device port swap rejected'
Assert-WifiDirectTest (($invalid.Errors -join ' ') -like '*loopback-only port 8765*') 'loopback admin-port invariant reported'

$payload = [System.Text.Encoding]::UTF8.GetBytes('{"protocol":1,"offline_only":true}')
$frame = New-WifiDirectFrame -Kind DATA -Payload $payload
$parsed = Read-WifiDirectFrame -Frame $frame
Assert-WifiDirectTest ($parsed.Version -eq 1 -and $parsed.Kind -eq 'DATA') 'frame version and kind round-trip'
Assert-WifiDirectTest ([System.Text.Encoding]::UTF8.GetString($parsed.Payload) -eq [System.Text.Encoding]::UTF8.GetString($payload)) 'frame payload round-trip'

$shortRejected = $false
try { [void](Read-WifiDirectFrame -Frame ([byte[]](1, 2, 3))) } catch { $shortRejected = $true }
Assert-WifiDirectTest $shortRejected 'short frame rejected'

$badMagic = [byte[]]$frame.Clone()
$badMagic[0] = 0
$badMagicRejected = $false
try { [void](Read-WifiDirectFrame -Frame $badMagic) } catch { $badMagicRejected = $true }
Assert-WifiDirectTest $badMagicRejected 'bad magic rejected'

$badLength = [byte[]]$frame.Clone()
$badLength[9] = 0xFF
$badLength[10] = 0xFF
$badLength[11] = 0xFF
$badLength[12] = 0x7F
$badLengthRejected = $false
try { [void](Read-WifiDirectFrame -Frame $badLength) } catch { $badLengthRejected = $true }
Assert-WifiDirectTest $badLengthRejected 'oversized declared payload rejected'

$result = Invoke-WifiDirectPureValidation
Assert-WifiDirectTest ($result.RadioTouched -eq $false) 'pure validation confirms radio untouched'

Write-Host ('PASS: ' + $checks.Count + ' pure Wi-Fi Direct framing/config checks; radio touched: False')
