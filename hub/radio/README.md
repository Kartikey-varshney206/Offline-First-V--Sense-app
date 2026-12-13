# Windows Wi-Fi Direct helper (local, manual, opt-in)

This directory contains the Windows-only radio helper for the V-Sense laptop Hub. It is intentionally separate from Android, dashboard, and backend code. It does not register a service, install an SDK, alter system networking, or start advertising during diagnostics or tests.

## Files

- `WifiDirect.Protocol.ps1` — pure framing and configuration validators plus read-only private IPv4 enumeration. It never calls WinRT radio APIs.
- `WifiDirect.Native.ps1` — Windows PowerShell 5.1 WinRT projection loader, capability inspection, temporary credential generation, and explicit legacy-AP start/stop functions.
- `Invoke-WifiDirectDiagnostics.ps1` — read-only API/type/publisher construction and current-interface diagnostics. It never calls `Start()`.
- `Test-WifiDirectPure.ps1` — deterministic framing/config tests. It never constructs a publisher and confirms `RadioTouched: False`.
- `Start-WifiDirectLegacyAp.ps1` — manual resident launcher. It does nothing without `-Start`; with `-Start`, it starts one WinRT autonomous group-owner legacy-AP advertisement and remains resident until Ctrl+C.

## Safe commands

Run pure tests first:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\hub\radio\Test-WifiDirectPure.ps1
```

Run read-only capability diagnostics:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\hub\radio\Invoke-WifiDirectDiagnostics.ps1
```

The diagnostic result is evidence only. `READY_FOR_EXPLICIT_MANUAL_START` means the WinRT projection, publisher type, advertisement type, legacy-settings type, and publisher construction were observed successfully without starting the publisher. It does not claim a group exists, a phone is paired, that the driver will accept a start, or that the backend is listening.

Actual radio startup is a separate, explicit human action and is never scheduled:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\hub\radio\Start-WifiDirectLegacyAp.ps1 -Start -DeviceHost 192.168.50.10
```

Replace `192.168.50.10` with a private IPv4 address selected by the operator. If exactly one private address is currently visible, the launcher can select it; explicit `-DeviceHost` is preferred. The launcher keeps `8765` as the loopback admin contract and `8766` as the pinned-TLS device contract. It does not start or modify either backend listener.

The launcher prints the publisher-accepted SSID and temporary passphrase once to the person running it. It does not write them to a file, transcript, structured log, or source-controlled artifact. Do not copy them into agent output. Press Ctrl+C to leave the resident loop; `finally` requests WinRT publisher cleanup. If cleanup cannot be confirmed, the launcher emits a warning rather than claiming clean shutdown.

## What the helper does not do

This helper does **not** enable Internet Connection Sharing, network bridging, Windows Mobile Hotspot, Hosted Network, firewall rules, routes, adapters, or existing user connections. It does not pair a phone. It does not start a service or scheduled task. Bluetooth remains pending and is not implemented. No images or image transport is promised by this helper.

`HostedNetworkSupported/No` (or an adapter/driver field commonly described as `hostednetworkNo`) is not used as a verdict about WinRT `WiFiDirectAdvertisementPublisher`. The diagnostics independently load and construct the WinRT publisher projection and report exactly which types and construction steps were observed.

## Legacy AP versus full Wi-Fi Direct P2P

The implementation uses `WiFiDirectAdvertisementPublisher` with `IsAutonomousGroupEnabled` and `LegacySettings.IsEnabled`, including an SSID and passphrase. This is an autonomous group-owner **legacy-AP compatibility mode** exposed by the WinRT Wi-Fi Direct API. It is not a claim that the laptop is running a complete negotiated Wi-Fi Direct P2P session, nor is it an Internet-sharing access point. A phone still needs compatible discovery/connection behavior, and this helper does not perform pairing, TLS enrollment, backend startup, or client-side protocol negotiation.

A publisher status of `Started` is the only success condition reported by the launcher. A call that returns but leaves the publisher in `Created`, `Aborted`, or `Stopped` is treated as failure. Windows HRESULT `0x80070020` is reported as a resource-busy/concurrency failure; permission failures are reported as permission failures. No fabricated success is emitted.

## Read-only evidence and limitations

The current private IPv4 list is interface evidence only. A Wi-Fi Direct group interface may appear only after a successful start, and a normal LAN address is not a Wi-Fi Direct proof. Diagnostics intentionally do not enumerate or alter firewall/ICS state. The contract values are documented as `127.0.0.1:8765` for admin and selected-private-IP `:8766` for the pinned-TLS device host; integration with those listeners is outside this directory.

The helper uses the installed Windows PowerShell 5.1 Windows Runtime projection (`System.Runtime.WindowsRuntime`) through `Add-Type -AssemblyName`/assembly loading. It does not require the .NET SDK, does not invoke `dotnet`, and does not install global tooling. All radio APIs are called only on the manually invoked `-Start` path.

## Official reference

Windows Wi-Fi Direct partner-app documentation: <https://learn.microsoft.com/en-us/windows-hardware/drivers/partnerapps/wi-fi-direct>
