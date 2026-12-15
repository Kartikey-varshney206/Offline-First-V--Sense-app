# Routerless Scene Files

The supported scene pilot starts with Android Wi-Fi Direct. A volunteer Android phone can carry the encrypted request across disconnected encounters. Each subsequent phone-to-phone encounter can use Wi-Fi Direct or paired Bluetooth. A volunteer exchanges with this Windows Hub over paired Bluetooth. The reply can travel back through a different willing relay in range.

1. Start the Hub. In the browser on the laptop, open [Received Files](http://127.0.0.1:8765/#received). Create a private **Hub setup code** and paste it under **Radio files** on the sender. The code carries the radio enrollment and, when the Hub is listening on a private address, the HTTPS address and certificate pin.
2. In the Hub dashboard, activate a tested NVIDIA vision connector and select **Auto**. On the sender, enable **Allow online AI processing** in **Settings → Preferences**. The laptop uses its own internet connection for NVIDIA. Keep a verified local vision model active for fallback and for requests that require local processing.
3. Install the Windows radio dependencies with `python -m pip install -r hub/radio/requirements-windows.txt`. Then start `python hub/radio/mesh_bluetooth.py` using the same account and state directory as the Hub. Pair the laptop with the volunteer phone in system Bluetooth settings.
4. On the Guardian phone, open **Radio files → Turn on the scene relay** and choose **Use [laptop] as Hub** after system Bluetooth pairing. On the sender, open **Radio files → Find my relay phone** and choose the Guardian phone once. Confirm Android's Wi-Fi Direct invitation if it appears, then return to the camera.
5. Say **Describe the scene** from the camera. If **Allow online AI processing** is on and the phone has internet access and its own saved NVIDIA key, the phone contacts NVIDIA first. If the phone is offline, the key is missing, or NVIDIA fails, the sender queues an encrypted request and exchanges it with the saved phone over Wi-Fi Direct. The relay sends it to the Hub and collects the reply over Bluetooth. The Hub tries NVIDIA first for opted-in vision tasks and uses an eligible local model if NVIDIA fails. The sender reads the reply when it returns. Say **Replay description** to hear it again.

Add the phone key in **Settings → Preferences → NVIDIA on this phone → Add NVIDIA key**. The app stores it in Android encrypted storage under the signed-in profile and sends it only to the [NVIDIA vision endpoint](https://build.nvidia.com/nvidia/nemotron-3.5-super-vl-120b-a12b/apireference). The laptop keeps its own key. To verify routing, first ask for a scene with phone internet available and check for **NVIDIA directly from phone**. Then disconnect the phone from internet access while leaving Wi-Fi Direct and Bluetooth enabled, ask again, and check for **NVIDIA via Hub** or **Local Hub via radio**.

The Android radio notification keeps the explicitly enabled relay running while the app is in the background. Force-stopping the app or restarting the phone requires opening V-Sense again. Android may ask for Wi-Fi Direct approval when a group is first formed or re-created. Both directions expire after two hours and allow six radio hops. Each phone holds at most 24 files and retains only sealed packets while carrying. Canceling an originating request removes its local copy and reply key. Copies already carried or accepted by the Hub can remain until their retention limit or Hub deletion. The Hub bridge connects to its website service over Windows loopback.

Between locations, the radio setup remains valid for the same Hub and paired devices. The laptop’s Wi-Fi address can change without changing the radio setup.

## Earlier Windows Wi-Fi Direct diagnostics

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

This helper does **not** enable Internet Connection Sharing, network bridging, Windows Mobile Hotspot, Hosted Network, firewall rules, routes, adapters, or existing user connections. It does not pair a phone. It does not start a service or scheduled task. The Bluetooth scene bridge above uses a separate service and protocol.

`HostedNetworkSupported/No` (or an adapter/driver field commonly described as `hostednetworkNo`) is not used as a verdict about WinRT `WiFiDirectAdvertisementPublisher`. The diagnostics independently load and construct the WinRT publisher projection and report exactly which types and construction steps were observed.

## Legacy AP versus full Wi-Fi Direct P2P

The implementation uses `WiFiDirectAdvertisementPublisher` with `IsAutonomousGroupEnabled` and `LegacySettings.IsEnabled`, including an SSID and passphrase. This is an autonomous group-owner **legacy-AP compatibility mode** exposed by the WinRT Wi-Fi Direct API. It is not a claim that the laptop is running a complete negotiated Wi-Fi Direct P2P session, nor is it an Internet-sharing access point. A phone still needs compatible discovery/connection behavior, and this helper does not perform pairing, TLS enrollment, backend startup, or client-side protocol negotiation.

A publisher status of `Started` is the only success condition reported by the launcher. A call that returns but leaves the publisher in `Created`, `Aborted`, or `Stopped` is treated as failure. Windows HRESULT `0x80070020` is reported as a resource-busy/concurrency failure; permission failures are reported as permission failures. No fabricated success is emitted.

## Read-only evidence and limitations

The current private IPv4 list is interface evidence only. A Wi-Fi Direct group interface may appear only after a successful start, and a normal LAN address is not a Wi-Fi Direct proof. Diagnostics intentionally do not enumerate or alter firewall/ICS state. The contract values are documented as `127.0.0.1:8765` for admin and selected-private-IP `:8766` for the pinned-TLS device host; integration with those listeners is outside this directory.

The helper uses the installed Windows PowerShell 5.1 Windows Runtime projection (`System.Runtime.WindowsRuntime`) through `Add-Type -AssemblyName`/assembly loading. It does not require the .NET SDK, does not invoke `dotnet`, and does not install global tooling. All radio APIs are called only on the manually invoked `-Start` path.

## Official reference

Windows Wi-Fi Direct partner-app documentation: <https://learn.microsoft.com/en-us/windows-hardware/drivers/partnerapps/wi-fi-direct>
