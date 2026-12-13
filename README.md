# V-Sense

V-Sense is a native Android assistant for blind and low-vision people. The Android app combines camera-based object detection, spoken assistance, and an accessible SOS flow. Guardians use the companion experience in the same Android app. A laptop Hub manages AI models and paired devices, while a separate online service delivers Guardian messages and alerts.

## Start here

- [Implementation roadmap](docs/ROADMAP.md) breaks the online pilot and offline expansion into independently testable milestones.
- [Technical design and documentation plan](docs/ENGINEERING_PLAN.md) defines the component boundaries, delivery semantics, and documents to write with each milestone.
- [Windows setup and verification](docs/SETUP_AND_TESTING.md) records the confirmed D-drive paths, baseline build steps, and device acceptance criteria.

The workspace contains a local import from `D:\AndroidStudio\AndroidStudioProjects\V-sense Manus app`. Start with the [Android build](android/README.md), [Hub setup](hub/README.md), or [Guardian relay fixture](backend/README.md). The first end-to-end demonstration is a spoken scene description from the Android camera through the paired laptop Hub. The next is a durable message between two independently signed-in phones.
