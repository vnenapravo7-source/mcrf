# Xray primary APK candidate

This standalone Android project packages the pinned Xray primary candidate for arm64-v8a and x86_64. The APK uses the distinct package ID `org.mcrf.engines.xrayprimary`. Gradle verifies the complete native staging directory and its pinned receipt before admitting the AARs. Keep the staged sources and the original per-ABI inputs next to the receipt for this verification.

From the main Android project, run the wrapper with a standalone project, a private project cache and a private Gradle user home. Set `ANDROID_HOME` to an SDK with platform 34, and use JDK 17 and Python 3.10 or newer.

```powershell
.\gradlew.bat -p primary-cores/xray/apk --project-cache-dir D:/MCRF/Work/xray-apk-project-cache --gradle-user-home D:/MCRF/Work/xray-apk-gradle-home --no-daemon --max-workers=2 -PxrayPrimaryCandidate=true "-PxrayPrimaryStage=D:/MCRF/Work/xray-primary-package-a69894085aa8" "-PxrayPrimaryOutput=D:/MCRF/Work/xray-apk-output" assembleRelease
```

Use `-PxrayPrimaryPython=<absolute executable path>` when Python is missing from `PATH`. The output is an unsigned, minified APK under `<xrayPrimaryOutput>/apk/outputs/apk/release`. Its Android manifest exposes the pinned source and receipt metadata. The Android host must own the SPI classes at runtime. The APK has no activity or service entry point.

Before accepting the APK for host integration, verify its manifest, the absence of bundled SPI classes, the two native ABI entries and retention of the adapter and JNI classes after R8. Android runtime verification also requires a separately authorized signing and installation step, a host loader and worker that recognize this module, and the full configuration preflight.
