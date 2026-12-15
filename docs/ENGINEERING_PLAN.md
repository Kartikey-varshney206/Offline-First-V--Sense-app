# V-Sense technical design and documentation plan

## Component boundaries

| Component | Responsibility | Reuse and technical work |
| --- | --- | --- |
| `android/` | Kotlin/Compose app for Blind and Guardian roles. Owns accessible UI, CameraX, Rubix, command recognition, TTS, phone YOLO and durable local state. | Reuse working camera, wake and parser code and approved model assets. Isolate camera and speech lifecycle, AI task routing and mailbox sync behind interfaces. Use Room for outbox, inbox, receipts and cursors, Android Keystore-backed credential protection, and WorkManager for deferred retries. |
| `hub/` | FastAPI model registry, policy and paired device API. Existing React dashboard provides local administration. | Reuse the versioned device API and revocable device pairing. Bind administration to loopback. Keep provider keys on the Hub and enforce image limits, capability checks, deadlines and bounded inference. Plan certificate renewal and recovery from laptop sleep and address changes. |
| `backend/` | Internet-reachable authenticated HTTPS mailbox for online Guardian communication. | Use PostgreSQL migrations, transactional storage of recipient envelopes and notification jobs, and server-side authorization. Evaluate FCM as a wake-up hint. An authorized mailbox fetch supplies content. Push payloads carry no message text, coordinates, images or credentials. |

Online AI uses **Android → paired laptop Hub over Wi-Fi → NVIDIA**. Guardian delivery uses **sender → HTTPS mailbox → recipient fetch** and continues independently of the Hub. The prototype relay stays a loopback-only fixture for synthetic data. Any secure remote Hub route gets its own design decision if the pilot needs one.

### AI requests

Use the existing Hub task IDs `scene_description`, `vqa`, `ocr`, `general_chat` and `object_detection`. Require explicit setup for online image processing. Use one recent frame for each user-requested vision task, validate its type and size, and keep frame processing in memory where possible. Give requests an ID and an overall deadline. Bind speech to the active request and profile. A scene answer should put clear obstacles early, use camera-relative positions and express uncertainty about ambiguous details. Present detected objects and recently seen objects distinctly and avoid precise location, distance or navigation assurances. OCR and chat have their own output rules.

### Guardian records and delivery

- Model accounts, devices, invitations and consent-bearing Guardian links independently. Check active links and field permissions when accepting, fetching and displaying location or snapshots. Define how expiry and revocation affect queued items, already received data, and device replacement before pilot release.
- Assign one stable message ID and one idempotent envelope per recipient. Store the message locally before sending. In the mailbox, persist the recipient envelope and its notification job in one transaction. Use cursor-based sync and stable inbox IDs so retries, clock skew and late arrivals preserve messages without duplicate entries.
- Track **queued**, **server accepted**, **received by device**, **acknowledged by guardian**, and **expired or failed** per recipient. Advance on the corresponding recorded event. Presence remains an optional hint. Keep SOS submission available during presence failure or AI outage.
- Start with text as the SOS payload. Add permitted location with capture time and accuracy, and a recent optional snapshot. Show stale location clearly. Missing data and media failures must leave the text alert usable. Provide manual composition, accessible refresh and a user-initiated call option where available. If retained, WhatsApp opens a prefilled chat for the user to send.

### Phase 2 routing contract

| Scene request condition | Scene route and result |
| --- | --- |
| Offline-only is enabled, the phone has no validated internet, or radio delivery is selected | Hold an encrypted image for an Android Wi-Fi Direct handoff. Volunteer relays can move it over Wi-Fi Direct or paired Bluetooth. The Windows Hub accepts it over Bluetooth. |
| The Hub receives the image | Store it in Received Files and queue local GPU vision. The Hub may use the NVIDIA hosted model when the originating phone and the Hub both allow online processing. |
| No relay is available or the Hub is offline | Keep the encrypted file for the next encounter until its two-hour radio expiry. Repeat the radio exchange to collect the authenticated description after processing. |
| Online scene mode is selected and the phone has validated internet | Use the paired online inference path. |

The [radio pilot runbook](../hub/radio/README.md) describes enrollment, carry consent, radio boundaries and the physical acceptance test. YOLO remains available for live detection in the camera. Guardian mailbox delivery uses its own queue and credentials. Routerless Guardian SOS and its recipient receipt tests remain a separate milestone.

## Documentation to create with the code

| Proposed document | First required | Contents and update trigger |
| --- | --- | --- |
| `android/README.md`, `hub/README.md`, `backend/README.md`, sample configuration beside each service | 1A.2 for imported services, 1C.1 for mailbox | Prerequisites, pinned versions, exact build/start commands, synthetic seed data, config keys without values, reset and troubleshooting. Update when a command or environment variable changes. |
| `docs/decisions/` | 1A.1 onward | Record the chosen workspace, app ID/signing/data migration, supported Android build matrix, mailbox/authentication and deployment, retention, Hub certificate lifecycle, and Phase 2 transport and encryption. Record the decision, rationale, status and evidence. |
| `docs/model-assets.md` and `hub/API_CONTRACT.md` | 1A.2 and 1B.1 | Model and runtime versions, origins, checksums, licensing, acquisition, supported tasks, pairing, capabilities, inference limits, error schemas and examples. Update alongside assets or API changes. |
| `backend/openapi.yaml` or generated OpenAPI plus `docs/guardian-delivery.md` | 1C.1 | Account/invitation endpoints, allowed link transitions, payload schemas, cursor and idempotency rules, receipt semantics, attachment handling, retry/expiry and authorization examples. Update with schema migrations and client behavior changes. |
| `docs/privacy-and-data.md` | 1B.1, extend in 1C and 2C | Data flows, permissions and consent, provider processing, credentials, retention, revocation and safe debugging. Keep personal content and secrets out of logs and fixtures. |
| `docs/pilot-runbook.md` and `docs/evidence/` | 1B.1 for evidence, 1D for pilot runbook | Install and rollback procedure, Hub and mailbox operations, accessible onboarding, milestone-level verification, known limits and recovery. Add a dated report at each milestone. |
| `docs/offline-routing.md` and `docs/nearby-delivery.md` | 2A and 2C | Routing truth table, Offline-only policy, device/link tests, reviewed keys and peer authentication, deduplication, retry/expiry, receipt return, forwarding consent and battery limits. Update with policy and transport changes. |

In each implementation change, update the affected setup or contract alongside the code and link the evidence in the work item. Record prototype evidence, reproduced evidence and pending physical tests with their dates and routes. The earlier Android README contains behavior from older revisions. Verify current source and the handoff before adopting any earlier setup or behavior in the new docs.
