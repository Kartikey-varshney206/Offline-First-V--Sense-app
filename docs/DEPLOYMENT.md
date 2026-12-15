# Deploy the V-Sense pilot

The pilot has three components. Android runs on the phone. The Windows Hub runs the dashboard, the local vision model, and the Bluetooth relay endpoint. The Guardian mailbox is an independent HTTPS service. Keep the laptop awake and the Hub and bridge running during radio tests.

## Get the pilot

Use the matching **V-Sense Pilot APK** and **Windows Hub bundle** from the [GitHub releases](https://github.com/Kartikey-varshney206/Offline-First-V--Sense-app/releases). Verify the downloads against the release SHA-256 manifest. The APK uses the side-by-side package `com.vsense.app.pilot`. An existing pilot can be updated with an APK signed by the same key. Android reports a signing mismatch if the installed build came from a different key. Preserve existing app data before considering a clean installation.

For source builds, use the [Android setup](../android/README.md) and [Hub setup](../hub/README.md). Extract a release Hub bundle into its own directory. The bundle includes the built dashboard.

## Start the Windows Hub

From the source checkout or the extracted Hub bundle, run in PowerShell:

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r hub/requirements.txt -c hub/requirements-windows.lock
.\.venv\Scripts\python.exe -m pip install -r hub/radio/requirements-windows.txt
& .\.venv\Scripts\Activate.ps1
.\hub\start-hub.ps1
```

Open the [laptop dashboard](http://127.0.0.1:8765). The generated admin password is in `hub/state/admin-password.txt` on the laptop. Keep both `hub/state` and `backend/state` private. Those folders contain runtime data, device credentials, or TLS material.

For paired Android HTTPS on a trusted network, start the Hub with `-DeviceHost` set to the laptop's private address. The phone endpoint is `https://<laptop-private-ip>:8766`. The dashboard stays on laptop loopback. Run `python hub/radio/mesh_bluetooth.py` in a second PowerShell terminal with the same virtual environment and Windows account. Pair the relay phone to the laptop in system Bluetooth settings. [Radio setup and tests](../hub/radio/README.md) cover sender enrollment and relay selection.

### Local vision

Install Ollama on the Hub and use a local-only runtime listening on `127.0.0.1:11434`. Install the pilot's `moondream:latest` model during setup. In **Models → Add model**, choose **Local Ollama vision**, enter the installed model name, select Scene description, and run **Test** before activation. For the RTX 3050 laptop pilot, the tested runtime used the NVIDIA GPU. Setup downloads are separate from inference. Configure and verify the local model before disconnecting internet access.

Hosted NVIDIA processing is optional. Enter its provider credentials on the laptop Hub and enable online processing only for requests where it is permitted.

## Start the Guardian mailbox

For phones on the same router, start the mailbox on the laptop's private address. The two phones can use different Wi-Fi bands as long as both can reach the laptop.

```powershell
$laptopAddress = (Get-NetIPConfiguration -InterfaceAlias 'Wi-Fi').IPv4Address.IPAddress
python -m backend.start_pilot --host $laptopAddress
```

This uses local SQLite by default. For PostgreSQL and a hosted HTTPS deployment, follow the [mailbox deployment guide](../backend/README.md). The mailbox's pilot port is 8767. Use **Received Files → Show mailbox setup code** on the Hub when the pilot mailbox is configured on the same laptop. This fills the address and pin on the Guardian phone. [Guardian inbox and SOS tests](guardian-pilot.md) use separate test accounts and synthetic messages.

## Build the release artifacts

```powershell
.\android\gradlew.bat -p android testDebugUnitTest assembleDebug
npm.cmd --prefix hub/dashboard ci --no-audit --no-fund
npm.cmd --prefix hub/dashboard run build
python scripts/package-windows-hub.py artifacts/vsense-windows-hub.zip
```

Publish the APK, Windows ZIP, and SHA-256 manifest as assets on the matching pilot tag. Include the verification results and compatibility notes. The GitHub Actions workflow builds and tests the source and produces test artifacts. Windows Bluetooth, local model availability, and the physical phone round trip are verified on the laptop.
