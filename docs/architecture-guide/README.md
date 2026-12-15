# V-Sense Architecture and Operations

V-Sense gives a blind or low-vision user spoken assistance from the Android camera and a way to contact linked Guardians. This guide follows a request from the phone to the component that handles it, through the reply or delivery receipt. It covers the published project architecture and identifies newer behavior from the tested Android 0.9.2 pilot.

[Download the illustrated Word guide](V-Sense-Architecture-and-Operations.docx)

## 1. System architecture

![Android handles the camera and speech. It can contact vision providers, exchange packets with a nearby relay, or send to the Guardian mailbox. The relay connects to the Windows Hub or uploads Guardian alerts. The Guardian phone syncs with the mailbox.](diagrams/01-system-overview.png)

**Android app.** The Blind profile provides the camera, spoken commands, accessible controls, on-device detection, and SOS. The Guardian profile can read and acknowledge messages and can opt to carry alerts for nearby users. A relay can also run under a Blind profile.

**Windows AI Hub.** The laptop serves the browser dashboard, manages paired devices and model settings, and processes scene requests. Its Received Files view shows eligible queued scene files and results. The paired relay connects to the laptop over Bluetooth. An explicitly configured private-network HTTPS endpoint is available for paired-device testing.

**Hosted Guardian mailbox.** A separate HTTPS service manages accounts, Guardian links, alerts, inboxes, and delivery receipts. The hosted service can operate independently of the laptop AI Hub.

## 2. Camera and online scene descriptions

![A camera or voice request checks for a usable frame. Online requests can try NVIDIA then Groq on the phone. Failed or unavailable direct processing falls through to the radio Hub route. Successful answers go to speech and replay.](diagrams/02-scene-routing.png)

1. Say **“Hey Rubix”** and then **“Describe this thing,”** or use the camera screen’s scene-description control. V-Sense checks for a recent, usable frame and prepares the prompt.
2. In the tested **0.9.2 pilot**, a phone with validated internet and **Allow online AI processing** enabled can try its configured NVIDIA provider. It can then use Groq’s `qwen/qwen3.8-27b` for a scene description. A saved key enables each direct provider. The NVIDIA attempt uses an eight-second read timeout.
3. If direct processing is unavailable or fails, the enrolled phone can queue the request for its radio relay. A returned description is displayed with its source and sent to Android text-to-speech. Replay reads the same result.

The NVIDIA pilot model is `nvidia/nemotron-3.5-super-vl-120b-a12b`. It is a configurable route. The tested deployment used Groq successfully on both phones with a synthetic image. Local YOLOv8n provides object detection and view-relative cues. A vision-language model produces a fuller scene description.

## 3. Offline scene round trip

![Encrypted scene and prompt travel from the sender to a nearby relay over Wi-Fi Direct and then to the laptop bridge over Bluetooth. The Hub decrypts and runs vision. The encrypted description returns through the same types of links.](diagrams/03-offline-scene.png)

**Enroll once.** Create a Hub setup code in the browser dashboard and enroll the sender. Allow nearby permissions, choose a relay, pair the relay phone with Windows Bluetooth, and run the Hub and Bluetooth bridge.

**Send and process.** The sender encrypts the frame and prompt for the selected Hub. The relay transports the packet over Wi-Fi Direct and Bluetooth without a shared router. The Hub opens the packet and queues it for processing. Under Offline-only policy it uses a local model such as Moondream via Ollama. Eligible requests may use hosted inference when both the phone and Hub permit it. The newer Hub pilot tries NVIDIA, then Groq, then local vision as configured and available.

**Return and speak.** The Hub encrypts the reply using a per-request key. The relay returns it to the originating phone, which matches it to the pending request and speaks it. Packets can wait for an encounter. Scene packets expire after two hours and support up to six handoffs.

## 4. Guardian alerts and receipts

![An SOS or confirmed message enters the sender outbox. Online, the sender uses HTTPS. Offline, a nearby carrier receives ciphertext over Wi-Fi Direct or Bluetooth and uploads over HTTPS once connected. The Guardian inbox receives the alert and returns receipt states through the mailbox.](diagrams/04-guardian-delivery.png)

**Prepare.** Sign in online and link the intended Guardian through an invitation. A refresh stores the linked recipients and a send-only radio grant for later offline use. Nearby phones opt in to carry alerts. Pair and save a Bluetooth fallback relay if needed.

**Send.** An SOS button or spoken trigger starts a cancellable countdown. A dictated Guardian message is sent after confirmation. The sender saves a queued item. It can submit directly over HTTPS or send encrypted text and permitted location by radio. Carrier phones can wait, forward the packet within its hop limit, or upload when internet returns. The radio payload excludes camera snapshots.

**Track.** The mailbox validates the grant, link, and packet, and deduplicates deliveries. The Guardian inbox syncs over HTTPS. Server acceptance, receipt on the Guardian device, and explicit acknowledgement are distinct. The sender refreshes remote receipts when it has internet. Radio SOS expires after 24 hours. Ordinary radio messages expire after seven days.

## 5. On-device known faces

![For enrollment, two consented samples go through ML Kit and MobileFaceNet into encrypted profile storage. For recognition, a fresh camera frame produces an embedding that is compared with enrolled templates. A stable match is announced.](diagrams/05-known-faces.png)

**Enrollment.** With the person’s consent, enter the name to announce and capture two clear samples. ML Kit finds and aligns the face. MobileFaceNet, running through TensorFlow Lite, converts the face to a normalized 128-value embedding. The phone saves the name and embeddings in encrypted profile storage.

**Recognition.** When the camera is visible, the pilot compares embeddings across consecutive frames and announces a confident match. Unknown or uncertain matches stay quiet automatically. The recognition button and the voice command **“Who is in front of me?”** support an on-demand check. Known faces can be removed in Settings.

Recognition is local. The Hub and cloud models handle separate scene-description requests. Face enrollment images stay in memory during enrollment. Face matching is an assistive feature for consenting people, with no authentication role.

## 6. Technology stack

| Layer | Technologies and responsibility |
| --- | --- |
| Android | Kotlin, Jetpack Compose, CameraX, coroutines, and Room. Android text-to-speech and speech recognition handle input and output. Sherpa-ONNX supports local wake-word processing. |
| On-device vision | TensorFlow Lite runs YOLOv8n and MobileFaceNet. ML Kit provides face landmarks. EncryptedSharedPreferences and Android Keystore protect provider keys and face templates. |
| Nearby transport | Android Wi-Fi Direct and Bluetooth. The Windows Bluetooth bridge hands encrypted scene packets to the local Hub API. |
| AI Hub | Python, FastAPI, Uvicorn, and SQLite. React, TypeScript, and Vite build the dashboard. Ollama hosts Moondream locally. Configured HTTPS connectors support hosted providers. |
| Guardian backend | Python, FastAPI, and Uvicorn. SQLite supports local pilots. PostgreSQL with psycopg supports hosted deployments. The mailbox stores accounts, links, alerts, and receipt timestamps. |
| Build and verification | Android Gradle, pytest, npm/Vite, GitHub Actions, and physical phone tests for radio and speech. |

**Source layout.** `android/` contains the app and its device tests. `hub/` contains the laptop API, dashboard, local inference, and Bluetooth bridge. `backend/` contains the Guardian mailbox and its storage adapters. `docs/` and `.github/workflows/` hold deployment materials and build automation.

## 7. Backend interfaces and data flows

![The laptop Hub receives paired phone or bridge requests, queues and processes scenes, and protects local runtime state. The hosted Guardian service handles sign-in, links, direct messages and radio ingestion, then serves inbox items and receipts from its own database.](diagrams/06-backend-services.png)

**Hub interfaces.** The dashboard and admin routes run at laptop loopback port **8765**. The separate device listener uses pinned TLS on port **8766** when configured. Models, pairing, capabilities, inference, Received Files, and radio exchange have separate routes. The Bluetooth bridge authenticates to the local exchange endpoint.

**Mailbox interfaces.** The HTTPS API exposes account and session routes, Guardian invitation and link routes, direct and radio message ingestion, inbox sync, and sent-message receipts. The local pilot uses port **8767**. Hosted installs use a trusted HTTPS certificate and a private database.

**Data handling.** Radio scene envelopes use RSA-OAEP-256 with AES-GCM and a per-request reply key. Guardian radio messages are encrypted to the mailbox. Carriers retain transport metadata and ciphertext. The Hub protects stored scene data and credentials in its local runtime state. The mailbox API checks authenticated users and current Guardian links before exposing inbox items.

## 8. Deployment and verification

1. **Install Android.** Use the signed pilot APK from the relevant release or your source build. The pilot package is `com.vsense.app.pilot`. An in-place update needs the same package and signing identity.
2. **Start the laptop Hub.** Build the dashboard, start the Hub, and start the Bluetooth bridge. Set up Ollama and test the local vision model before trying an offline scene. Keep the laptop awake during the relay test.
3. **Configure Guardian delivery.** Start the mailbox or point the phones at the hosted HTTPS endpoint. Sign in with test accounts, link the Guardian and enable nearby carrying on the relay.
4. **Verify each path.** Use a synthetic scene for direct Groq and for the Wi-Fi Direct/Bluetooth round trip. Watch the Hub’s Received Files view, then check that the sender speaks the reply. Use a test alert to verify queueing, delayed upload, inbox receipt and acknowledgement.

| Symptom | Check first |
| --- | --- |
| A scene remains queued | Check sender enrollment, relay selection, permissions, Windows Bluetooth pairing, and the running Hub bridge. |
| The Hub receives a scene but produces no reply | Check model readiness, policy, Ollama availability, and packet expiry. |
| A Guardian alert remains queued | Check that a linked, opted-in relay has handled it and has internet for HTTPS upload. |
| Acknowledgement has not appeared on the sender | Check the Guardian action and the sender’s online receipt refresh. |

**Pilot scope.** Field tests should verify radio discovery, transfer, and background operation on the target phones. The supported fall command is spoken. Automatic fall detection and a LoRa hardware adapter require further implementation and validation.

### Repository references

- [Deployment and builds](../DEPLOYMENT.md)
- [Hub API and local setup](../../hub/README.md)
- [Wi-Fi Direct and Bluetooth scene walkthrough](../../hub/radio/README.md)
- [Guardian backend setup](../../backend/README.md)
- [Guardian radio acceptance tests](../guardian-radio.md)
- [Known faces and enrollment](../known-faces.md)
