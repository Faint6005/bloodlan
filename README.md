# lanmsg

Plain-LAN Wi-Fi peer-to-peer messenger and voice caller written in [Blood](https://github.com/anomalyco/blood).

Runs in the background on Linux with a pure Blood GTK3 tray app (`lanmsg-gui`) and on Android with a Foreground Service, native Kotlin Material 3 UI, and the same Blood core cross-compiled to `arm64-v8a`.

> **Security notice:** Messages, files, and voice calls travel unencrypted over your local Wi-Fi (no TLS / no E2EE). Blood's `std.crypto` and `pkg/tls` are unaudited pre-alpha, so this project intentionally does not claim encryption. Use only on a trusted LAN.

## Features

- **Automatic peer discovery:** UDP multicast beacons (`239.255.45.88:45888`) every 3 s with a 15 s timeout, plus manual IP entry when a router blocks multicast.
- **Direct messaging and files:** line-delimited JSON over TCP (`:45889`) with delivery ACKs, images, videos, arbitrary files, and recorded voice notes.
- **Cross-platform voice calls:** 16 kHz mono PCM16 over UDP (`LVO1`), with incoming call actions and an Android speaker/earpiece toggle.
- **Auto-save received files:** saves incoming files (excluding text messages and recorded voice notes) under `Downloads/lanmsg/<sender_device_name>/` on both Linux and Android. Audio or `.txt` files sent as files are saved too.
- **Linux desktop app (`linux_gui/`):** pure Blood GTK3 + `AyatanaAppIndicator3` + GStreamer `gtksink` frontend with system tray icon, dark Material 3 UI, clipboard copy/paste preview, local timestamps, and desktop notifications via `notify-send`.
- **Android app (`android/`):** native Kotlin Material 3 dark UI (zero WebView), Foreground Service, `WifiManager.MulticastLock`, custom vector icons, and automatic APK builds via GitHub Actions.
- **Local HTTP API & persistence:** binds to `127.0.0.1:45890`; stores identity and recent messages in `~/.local/share/lanmsg/` on Linux.

## Linux usage

```sh
# Build the daemon
blood build --release -o lanmsg

# Run the daemon in the background
./lanmsg start --name "Laptop"

# Build and install the GTK3 tray app (optional autostart)
cd linux_gui && blood build --release -o ../lanmsg-gui && cd ..
./desktop/install.sh --autostart

# CLI commands
./lanmsg status
./lanmsg peers
./lanmsg send "hello everyone on wifi"
./lanmsg send --to PEER_ID "private msg"
./lanmsg log
./lanmsg stop

# Optional: auto-start daemon on login (reversible)
./lanmsg install-service
systemctl --user enable --now lanmsg
# To undo: systemctl --user disable --now lanmsg
```

## Android build

Push to GitHub Actions (`.github/workflows/build-android.yml`) to cross-compile the Blood core for `android-arm64` and build `lanmsg.apk`. See [android/README.md](android/README.md) for architecture details.

## License

Licensed under the [Apache License 2.0](LICENSE).
