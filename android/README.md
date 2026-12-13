# V-Sense Android baseline

Open this directory in Android Studio. The baseline uses Gradle 8.7, Android Gradle Plugin 8.5.2, Kotlin 1.9.24, a Java 21 build runtime, JVM 17 bytecode, and Android SDK 34. Local setup and the device acceptance matrix are in the [Windows guide](../docs/SETUP_AND_TESTING.md).

Run from this directory in PowerShell after setting `JAVA_HOME` and the SDK path.

```powershell
.\gradlew.bat --no-daemon testDebugUnitTest assembleDebug assembleDebugAndroidTest
Get-FileHash .\app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256
```

The debug APK uses `com.vsense.app.pilot` so it can be installed alongside the prototype `com.vsense.app`. Use a dedicated test installation and verify the package before using ADB. The release package retains the original ID. Release signing and data migration are pending decisions.

The [asset inventory](../docs/model-assets.md) covers bundled models and fixtures. The [Hub setup](../hub/README.md) covers paired inference.
