# Android Foreground Service scaffold for bloodlan

This folder wraps the Blood `bloodlan` core inside an Android **Foreground Service** so Android does not kill the Wi-Fi listener in the background.

## What's included

- `app/src/main/AndroidManifest.xml` — declares `INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, and `FOREGROUND_SERVICE_MICROPHONE` (required on Android 14+ / API 34+).
- `app/src/main/java/dev/bloodlan/BloodlanService.kt` — starts a persistent foreground notification, acquires a `WifiManager.MulticastLock`, runs `libbloodlan.so` on a background thread, posts **high-importance popup notifications** for incoming messages and incoming voice calls (by polling `/api/messages?since=...` and `/api/call/status`), and starts/stops `VoiceCallEngine`.
- `app/src/main/java/dev/bloodlan/VoiceCallEngine.kt` — real-time 16 kHz mono PCM16 `AudioRecord` + `AudioTrack` voice streaming over UDP using the same `"LVO1"` + 4-byte LE seq + 640-byte PCM packet format as Linux Blood.
- `app/src/main/java/dev/bloodlan/MainActivity.kt` — **pure native Android UI (zero WebView)**: peer list with online dots, per-device private chat threads, inline images (`ImageView`), inline video playback (`VideoView`), voice note recording (`AudioRecord` -> WAV) & playback (`MediaPlayer`), native file picker (`ACTION_OPEN_DOCUMENT`), and voice call controls (`Call`/`Answer`/`Decline`/`Hang up`).
- `jni/bloodlan_jni.blood.in` — C-ABI `@export` template for Blood (`bloodlan_native_start`, `bloodlan_native_stop`). Copy to `.blood` and add `ffi: Ffi {}` to `package.blood` when cross-compiling with the NDK.
- `build-blood-android.sh` — cross-compiles the Blood `cdylib` for `android-arm64` once the Android NDK (API 28+) is installed.

## Building on Linux

1. Install Android SDK + NDK (r26+ / API 28+).
2. Set `export ANDROID_NDK_HOME=/path/to/android-ndk`.
3. Run `./build-blood-android.sh` to emit `app/src/main/jniLibs/arm64-v8a/libbloodlan.so`.
4. Open `android/` in Android Studio (or run Gradle once you add the Gradle wrapper) to build and install the APK.

## Note

Plain LAN messaging (no encryption). Blood's `android-arm64` target is marked cross-compile only in Blood `v0.0.19`.
