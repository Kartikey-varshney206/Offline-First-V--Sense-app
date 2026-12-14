# Guardian pilot retest · 14 December 2026

The installed `com.vsense.app.pilot` base APK on the Motorola Edge 50 Pro (Android 16) and Nokia 5.4 (Android 12) matched the built `0.5.0-online-pilot` APK by SHA-256. The checksum was `9907b10faa99eafa9223f30b672e6c06e48e694b4e9fed460d626a06bc910ffa`. The test fixture used synthetic accounts and isolated PostgreSQL schemas. The application APK and enrolled mailbox data stayed in place.

- Verified the live mailbox over certificate-checked HTTPS. Its health endpoint returned 200 and its unauthenticated inbox returned 401. The laptop AI Hub dashboard returned 200.
- All 39 Hub and backend tests passed. The suite covers restart persistence, authorization and revocation, duplicate submission, and snapshot handling against SQLite and PostgreSQL.
- Both phones passed the native YOLO smoke test.
- The first two-phone attempt timed out because the Motorola routed the laptop's private address through a VPN. After the user allowed local routing, Android showed the route on Wi-Fi.
- The Motorola sent a synthetic message and SOS over Wi-Fi and HTTPS. The Nokia received both after a mailbox restart and acknowledged them. The Motorola then read both acknowledgement states back through the Android app.
- In the separate healthy-network run, the Motorola canceled an SOS countdown without queuing an alert. It then sent eight messages and eight synthetic SOS alerts. The Nokia received and acknowledged all 16, with no duplicate inbox entries. Server acceptance to device receipt was 2,698 ms p50 and 3,621 ms p95 for messages, and 2,603 ms p50 and 4,773 ms p95 for SOS. These timings exclude the countdown and sender-to-server time.
- With the Nokia's Guardian inbox in the background, the server recorded the device receipt. The test did not observe the individual alert notification, so notification presentation remains unverified.
- After the test force-stopped V-Sense on the Nokia, the server retained a synthetic SOS and recorded no device receipt during the stopped interval. After an explicit app relaunch and inbox sync, the Nokia received and acknowledged the SOS.
- Android's accessibility tree exposed the Guardian controls **Refresh mailbox**, **Sign out of mailbox**, and **One-use invitation code**. Spoken TalkBack output and navigation remain a separate device walkthrough.
