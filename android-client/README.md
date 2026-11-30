# android-client module

Android app (package `kbackup.android`, minSdk 30 / Android 11, sideloaded) using the `common` run logic: folder browser,
job list, scheduling with WorkManager (Wi-Fi / charging conditions), runs in a foreground service with a progress notification,
missed-run checks (app open, charging, Wi-Fi), notifications for failed or missed backups, battery-optimization and
vendor guidance. Pure logic (schedule planning, missed-run policy, vendor tips, log rotation) lives in `kbackup.android.logic`
so it can be unit-tested without Android.

Usage: [docs/user-guide.md](../docs/user-guide.md#android).

## Build
The module is only part of the build when `ANDROID_HOME` / `ANDROID_SDK_ROOT` is set or `-PincludeAndroid=true` is passed:

```
./gradlew -PincludeAndroid=true :android-client:assembleDebug
./gradlew -PincludeAndroid=true :android-client:test
```

Requires the Android SDK (compileSdk 35) and the Android Gradle Plugin from `google()` (pinned to 9.0.0 in `build.gradle`).

## Status
Not compiled in the original development environment (no Android SDK) and not tested on a device; expect to adjust the AGP version
or fix compile errors. The app requests all files access (`MANAGE_EXTERNAL_STORAGE`), allows cleartext traffic (the protocol is
plain TCP) and stores the server password unencrypted in app-private preferences.
