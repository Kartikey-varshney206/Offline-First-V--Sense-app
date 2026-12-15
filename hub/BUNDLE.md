# V-Sense Windows Hub bundle

Start with the [deployment guide](docs/DEPLOYMENT.md). This bundle contains the Windows Hub server, built dashboard, Bluetooth bridge, and Guardian mailbox service. The Android APK is a separate release download.

From this directory, create a Python 3.12 virtual environment, install the pinned dependencies, and start the Hub. The deployment guide includes the commands. Open the [local dashboard](http://127.0.0.1:8765) on the laptop and use the generated administrator password from `hub/state/admin-password.txt`.

For routerless capture and reply tests, follow the [radio pilot guide](hub/radio/README.md). For online Guardian messaging, follow the [mailbox guide](backend/README.md). Each installation creates its own runtime state. Keep those files when upgrading the same Hub.
