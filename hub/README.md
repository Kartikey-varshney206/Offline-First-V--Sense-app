# V-Sense laptop Hub

The Hub runs paired Android inference separately from the Guardian relay. The React dashboard is served on laptop loopback. Setup uses Python 3.12.6, Node 24.14.0 and npm 11.9.0. Dependency downloads happen during setup.

From the repository root in PowerShell:

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r hub/requirements.txt -c hub/requirements-windows.lock
python -m pip check
python -m pytest hub/tests backend/tests -q
npm.cmd --prefix hub/dashboard ci --no-audit --no-fund
npm.cmd --prefix hub/dashboard run build
.\hub\start-hub.ps1
```

Open [the local dashboard](http://127.0.0.1:8765). On first launch, enter the generated password from `hub/state/admin-password.txt` on the laptop. The ignored `hub/state/` directory also holds the database and TLS private key. Keep this directory private. First-run policy is Offline-only.

For an authorized ordinary-Wi-Fi test, restart with `.\hub\start-hub.ps1 -DeviceHost <laptop-private-ip>` using the laptop address on the test Wi-Fi. The phone endpoint uses pinned HTTPS on port 8766. The admin service stays on loopback. Create an invitation in **Pairing**, then enter its endpoint, certificate fingerprint and one-use code on the Android Hub settings screen. Turn on online processing explicitly and use synthetic or approved images for model validation. Enter provider credentials on the Hub dashboard. See the [device API contract](API_CONTRACT.md) for policy, capability and pairing details.
