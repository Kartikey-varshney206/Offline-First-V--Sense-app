# V-Sense

V-Sense is an offline-first Android assistant for blind and low-vision people. It speaks descriptions of what the camera sees, recognizes consenting people enrolled on the phone, and lets a user send messages or an SOS to linked Guardians. Guardians use the companion experience in the same Android app.

## Architecture and flowcharts

- [Illustrated architecture guide](docs/architecture-guide/README.md) explains the Android app, Windows Hub, hosted Guardian backend, routing decisions, data handling, and deployment.
- [Download the Word guide](docs/architecture-guide/V-Sense-Architecture-and-Operations.docx) for an offline copy with all diagrams embedded.
- [Browse the individual flowcharts](docs/architecture-guide/diagrams/) for the system, scene routing, scene relay, Guardian alerts, known faces, and backend services.

![V-Sense system overview showing the Android app, AI Hub, hosted Guardian mailbox, and Guardian phone](docs/architecture-guide/diagrams/01-system-overview.png)

## How it works

| Feature | Main path |
| --- | --- |
| Scene description | A voice command or camera button captures a recent frame. Online processing can use a configured provider directly on the phone. A nearby relay can carry an encrypted scene to the Windows Hub and bring the result back for text-to-speech. |
| Offline vision | TensorFlow Lite runs YOLOv8n object detection on the phone. The laptop Hub can generate richer descriptions locally with Ollama and Moondream. |
| Spatial memory | Ask “Where is my laptop?” for a direction in the current rear-camera view or a timestamp and direction from its last sighting within ten minutes. |
| Guardian messages and SOS | The sender can submit over HTTPS or hand an encrypted packet to a nearby relay over Wi-Fi Direct or paired Bluetooth. The relay uploads once it has internet. The hosted mailbox delivers it to the linked Guardian and tracks receipts. |
| Known faces | ML Kit and MobileFaceNet run on the phone against locally enrolled templates. |

The Android app uses **Kotlin, Jetpack Compose, CameraX, Room, and TensorFlow Lite**. The Windows Hub runs **Python, FastAPI, SQLite, and a React/TypeScript dashboard**. The **Guardian mailbox** is a separate FastAPI service with SQLite for local pilots or PostgreSQL for hosted installations.

## Run and verify the pilot

1. Download the matching pilot APK and Hub bundle from [GitHub Releases](https://github.com/Kartikey-varshney206/Offline-First-V--Sense-app/releases), or build from source using the [deployment guide](docs/DEPLOYMENT.md).
2. Follow the [Hub setup](hub/README.md) and [radio relay walkthrough](hub/radio/README.md) to test scene descriptions without a shared router.
3. Set up the [Guardian mailbox](backend/README.md), link test accounts, and check online delivery and radio handoffs using the [Guardian acceptance tests](docs/guardian-radio.md).
4. See the [Android build and device verification notes](docs/SETUP_AND_TESTING.md) and the [known-faces guide](docs/known-faces.md) for feature-specific setup.

The architecture guide identifies which behaviors were added in the Android 0.9.2 pilot. The GitHub Releases page lists published builds and their versions.

## License

V-Sense source is released under the [GNU Affero General Public License v3.0](LICENSE). Bundled assets and dependencies retain their upstream terms. See [third-party notices](THIRD_PARTY_NOTICES.md).
