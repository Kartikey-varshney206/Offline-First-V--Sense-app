# V-Sense

V-Sense is a native Android assistant for blind and low-vision people. The Android app combines camera-based object detection, spoken assistance, and an accessible SOS flow. Guardians use the companion experience in the same Android app. A laptop Hub manages AI models and paired devices, while a separate online service delivers Guardian messages and alerts.

## Run the pilot

- [GitHub releases](https://github.com/Kartikey-varshney206/Offline-First-V--Sense-app/releases) is the distribution point for versioned pilot downloads.
- [Deployment guide](docs/DEPLOYMENT.md) covers the Android APK, Windows Hub, Bluetooth relay, and Guardian mailbox.
- On the Blind profile, ask for a description from the camera. With a saved relay, the phone can send through Wi-Fi Direct and the relay can reach the Windows Hub over Bluetooth.
- [Router-free Guardian delivery](docs/guardian-radio.md) covers voice SOS, nearby relays, automatic cloud upload and physical acceptance tests. The **Guardian inbox** receives alerts from the hosted mailbox. The **Demo circle** shows local demonstration profiles.
- [Known faces](docs/known-faces.md) explains offline face recognition and how to enroll people with their consent.

## Start here

- [Implementation roadmap](docs/ROADMAP.md) breaks the online pilot and offline expansion into independently testable milestones.
- [Technical design and documentation plan](docs/ENGINEERING_PLAN.md) defines the component boundaries, delivery semantics, and documents to write with each milestone.
- [Windows setup and verification](docs/SETUP_AND_TESTING.md) records the confirmed D-drive paths, baseline build steps, and device acceptance criteria.
- [Baseline evidence](docs/evidence/2026-12-13-baseline.md) records the clean-checkout build and physical device installs. The [scene pilot evidence](docs/evidence/2026-12-13-scene-pilot.md) and [scene pilot guide](docs/scene-pilot.md) cover paired inference and the camera, Rubix and TalkBack walkthrough.
- [Routerless scene pilot](hub/radio/README.md) covers Wi-Fi Direct enrollment and handoffs, Bluetooth relay to the Hub, and the return test.
- [Online Guardian pilot](docs/guardian-pilot.md) covers account registration, consent and SOS. The [Guardian pilot evidence](docs/evidence/2026-12-13-guardian-pilot.md) records the device tests and timing.

For source builds, see the [Android build](android/README.md), [Hub setup](hub/README.md), and [Guardian mailbox setup](backend/README.md). The APK is a side-by-side pilot build. Use the device acceptance checklist before relying on a new phone or network.

## License

V-Sense source is released under the [GNU Affero General Public License v3.0](LICENSE). Bundled assets and dependencies retain their upstream terms. See [third-party notices](THIRD_PARTY_NOTICES.md) for the detector, speech assets, and links to their sources.
