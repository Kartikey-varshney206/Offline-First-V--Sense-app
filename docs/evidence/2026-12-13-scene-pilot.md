# Phase 1B scene pilot evidence · 13 December 2026

The pilot connects Android to the laptop Hub over ordinary Wi-Fi. A paired device sends one synthetic JPEG per visual request. The Hub uses its local YOLO model in Offline-only mode and the existing NVIDIA Nemotron vision model for the online route. Android TTS can replay a completed description without making a new request.

| Check | Evidence |
| --- | --- |
| Hub and relay automated suite | Windows Python 3.12.6, isolated environment. 33 tests passed, including a mocked NVIDIA vision exchange covering validation, capability discovery, one image in the request and the Offline-only gate. |
| Android pinned Wi-Fi client, local route | Motorola Edge 50 Pro on Android 16 and Nokia 5.4 on Android 12. With the real TLS listener and synthetic frame, both phones paired, discovered the local capability and received a labelled detection-only response. USB was used for installation and instrumentation control. The inference route used Wi-Fi. |
| Live NVIDIA through the Hub console API | The existing model passed the real image validation. With a synthetic shapes-and-text fixture, scene description passed in 6,265 ms, visual Q&A in 1,094 ms, and OCR in 1,156 ms. Text-only chat passed in 578 ms. These are single Hub calls and exclude device and speech time. |
| Pairing durability | The first pair of independent Android invocations exposed a stale test pairing after process exit. The pilot now persists pairing and credential removal before reporting success. A later Hub rejection clears only the credential used on that request. The retest successfully re-paired both phones between local and online cases. |
| Live Android online scene and speech | Both phones used the pilot app's `Assistant.describe` action with a synthetic frame. The Hub chose `CLOUD_VIA_HUB` via NVIDIA, and Android reported completion of the scene utterance and a second utterance for replay. |
| Final pilot APK | Android build and all 60 JVM tests passed with the speech-engine service discovery declaration. The APK was installed on both pilot devices. The Motorola passed a repeat test of live NVIDIA speech and replay on this exact APK. SHA-256 `068b0fde9757a61107b7be9d362b9b9c7ea8f82149b23341b3eebca0e26e0005`. |

Live camera capture, the physical Rubix microphone command, a TalkBack walkthrough, cancellation during network activity, and OCR/VQA/chat from Android remain unverified. The provider checks for OCR/VQA/chat used the Hub API.

The synthetic test transfers the old Hub's Windows-encrypted NVIDIA credential to the new Hub's ignored runtime database. The reference database was queried read-only. Provider credentials, images and responses are excluded from the evidence record. The Hub is returned to Offline-only and synthetic device registrations are revoked at the end of a run.

During the manual pilot, a spoken scene command reached the Hub in Offline-only mode. The laptop detector returned an empty result while the Android overlay showed objects. The fallback now uses the phone detections associated with the exact submitted frame when available. The Android build and 62 JVM tests passed, including the empty-Hub fallback and preservation of successful Hub answers. Corrected APK SHA-256 `667a2edce819b42bfba54a6055e6f1ab981edf290e331c7367593b8d9a39a34b`.
