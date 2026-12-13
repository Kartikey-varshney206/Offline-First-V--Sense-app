# Windows setup and verification

## Local Android toolchain

The following paths and versions were checked on 13 December 2026.

| Item | Local evidence |
| --- | --- |
| Proposed clean project root | `D:\AndroidStudio\AndroidStudioProjects\codex v-sense` |
| Reference prototype | `D:\AndroidStudio\AndroidStudioProjects\V-sense Manus app` |
| Android SDK | `D:\AndroidStudio\Sdk` in `ANDROID_HOME` and `ANDROID_SDK_ROOT`. SDK Platform 34, Build Tools 34.0.0 and `platform-tools\adb.exe` are present. |
| Gradle user home | `D:\AndroidStudio\.gradle` in `GRADLE_USER_HOME`. Cached Gradle 8.7 includes `gradle.bat`. |
| Java | `C:\Program Files\Android\Android Studio\jbr` in `JAVA_HOME`. The local runtime reported Java 21.0.10. The project targets JVM 17 bytecode. Pin and verify the build JDK in Phase 1A.2. |
| Prototype Android configuration | Gradle 8.7, Android Gradle Plugin 8.5.2, Kotlin 1.9.24, min SDK 26, compile and target SDK 34, app ID `com.vsense.app`, version `0.4.1-demo`. These are reproduction inputs. Review SDK and dependency support separately before distribution. |

This workspace includes the restored Gradle 8.7 wrapper launchers and JAR. Its JAR and distribution checksum are from the [Gradle release checksums](https://gradle.org/release-checksums/#8.7). Open `android/` in Android Studio. Resolve the SDK through the environment or an ignored `local.properties`.

Run the following from the new project root in PowerShell.

```powershell
$env:ANDROID_HOME = 'D:\AndroidStudio\Sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = 'D:\AndroidStudio\.gradle'

Push-Location .\android
try {
    .\gradlew.bat --version
    if ($LASTEXITCODE -ne 0) { throw 'Gradle wrapper check failed.' }
    .\gradlew.bat testDebugUnitTest assembleDebug
    if ($LASTEXITCODE -ne 0) { throw 'Android build or unit tests failed.' }
    Get-FileHash .\app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256
} finally {
    Pop-Location
}
```

Vet the checked-in or fetched wake AAR, wake models, YOLO assets and license files during import. Review the import list before staging. Exclude `.gradle`, `.idea`, build output, `local.properties`, caches, `node_modules`, runtime state, databases, real screenshots, logs, tokens and private signing or TLS material. Keep the prototype read-only during the import. Record the local Git baseline and confirm the target repository and permission before pushing.

The debug build uses the side-by-side app ID `com.vsense.app.pilot` to preserve existing prototype data. If testing an in-place release upgrade, verify package ID, signer and version code, plan migration and rollback, and record the outcome. The prototype docs record an earlier connected-test uninstall incident. Use a disposable emulator or dedicated pilot installation for destructive lifecycle checks.

## Device verification matrix

Start with the previously used Motorola and Nokia 5.4 if available. Record the actual models, Android versions and build identifiers. Use synthetic accounts and alerts. Identify ADB reverse, ordinary Wi-Fi, true HTTPS delivery, WAN-isolated LAN and Nearby as distinct test routes.

| Area | Test cases | Evidence |
| --- | --- | --- |
| Android and accessibility | Clean build and install, TalkBack labels and focus order, manual controls, Rubix readiness cue, cancel and replay, noisy/quiet speech, denied microphone/camera/location | APK SHA-256, OS and speech setup, steps and observed UI/audio. Include at least one accessibility walkthrough with a user before wider release. |
| AI and Hub | Phone/Hub/provider scene flow, OCR, visual Q&A and chat, compatible and incompatible model selection, dark/no frame, timeout, delayed result after cancellation or profile switch, revoked device | Task, fixture, model, route, timings, observed UI/speech, status and error category. Use synthetic or approved frames and exclude private inputs from diagnostics. |
| Guardian and SOS | Single/multiple recipients, out-of-order messages, denied or revoked permissions, Guardian offline at send, sender or server restart, retries, cancel countdown, stale/missing location, failed snapshot, refresh and acknowledgement | Per-recipient event timeline and inbox IDs, delivery and deduplication, location/attachment policy results, and actionable UI state. |
| Guardian lifecycle | Normal background, locked screen, battery saver, process death, reconnect, force-stop and explicit relaunch | Notification/fetch result per device and measured time. Record force-stop and disconnected device behavior explicitly. |
| Offline transition | WAN loss before and during inference, Hub sleep, Wi-Fi off, recovery, both devices WAN-blocked in Offline-only, SOS during outage, Nearby then server, no path | Route, policy, provider traffic check, speech count, queue durability, expiry and deduplicated receipt. |

For SOS timing record the end of the five-second countdown, server acceptance, appearance on the Guardian device and manual acknowledgement. Report sample size, p50, p95 and failure rate with the network and lifecycle conditions. Record timeouts and failures alongside reached milestones. Use synchronized clocks or record measured clock offsets for cross-device comparisons. The proposed first lab target is p95 under five seconds from countdown end to Guardian appearance on a healthy network, with zero duplicate inbox entries. Revisit the target after collecting pilot data.

## Evidence format for each milestone

Record the date, milestone, revision and artifact hash, environment and device/OS versions, test accounts or fixture IDs, route and network conditions, expected behavior, observed outcome, timings and failure categories. Mark each case passed, failed, blocked or unverified. Record whether data survived restarts where relevant. Use sanitized logs and link each report back to the roadmap item.
