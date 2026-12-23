# bloodlan

Plain-LAN Wi-Fi peer-to-peer messenger and voice caller written in [Blood](https://github.com/anomalyco/blood).

Runs in the background on Linux with a pure Blood GTK3 app (`bloodlan-gui`) and on Android with a Foreground Service, native Kotlin Material 3 UI, and the same Blood core cross-compiled to `arm64-v8a`.

https://github.com/Faint6005/bloodlan/raw/main/media/bloodlan-promo.mp4

[Watch or download the promo video (1080p 60fps)](https://github.com/Faint6005/bloodlan/releases/download/v0.5.0/bloodlan-promo.mp4)

> **Security notice:** Messages, files, and voice calls travel unencrypted over your local Wi-Fi (no TLS / no E2EE). Blood's `std.crypto` and `pkg/tls` are unaudited pre-alpha, so this project intentionally does not claim encryption. Use only on a trusted LAN.

## Features

- **Automatic peer discovery:** UDP multicast beacons (`239.255.45.88:45888`) every 3 s with a 15 s timeout, plus manual IP entry when a router blocks multicast.
- **Direct messaging, replies, and read receipts:** line-delimited JSON over TCP (`:45889`) with quoted reply cards, reply preview bar, and distinct pending (`·`), delivered (grey `✓✓`), and seen (bright `✓✓`) indicators sent only while the chat is actively focused.
- **Active-chat notification suppression:** hides popup notifications for the chat you are currently viewing, while still notifying for other chats, Room messages, or when the app is closed or unfocused.
- **Device renaming:** rename your own device (`POST /api/name`) or set custom local nicknames for peers (`POST /api/peer/alias`, with Reset) on both Linux and Android.
- **Media & file sharing with in-chat viewers:** send images, videos, audio files, APKs, PDFs, and arbitrary files.
  - **Linux:** dark in-app Image Viewer and Video Player modals (`×`/`Esc`), inline audio progress bars with durations, color-coded file badges (`APK`, `PDF`, `ZIP`), detached `xdg-open` (**Open** + **Show in folder**), and a 40-emoji popover picker in the composer pill.
  - **Android:** full-screen dark Image Viewer and Video Player (`VideoView` + `MediaController`) with cutout/inset handling, `SeekBar` audio players, zero-dependency `BloodlanFileProvider` (`content://dev.bloodlan.files/...` + `Intent.createChooser` + `REQUEST_INSTALL_PACKAGES`) for opening `.apk`/`.pdf`/files in default apps, and clipboard paste in the `+` attach sheet.
- **Cross-platform voice calls & voice notes:** 16 kHz mono PCM16 over UDP (`LVO1`) with an Android speaker/earpiece toggle. Voice calls are never saved to disk. Recorded voice notes (`voice-*.wav`) auto-delete after 30 days while text messages are kept.
- **Auto-save received files:** saves incoming attachments (excluding text messages and recorded voice notes) under `Downloads/bloodlan/<sender_device_name>/` on both Linux and Android.
- **Linux close-vs-quit lifecycle:** closing the window (`X`/`Esc`) exits `bloodlan-gui` so frontend RAM is freed right away, while the tiny `bloodlan.service` daemon keeps running for notifications. `Ctrl+Q` / **Quit bloodlan completely** stops both.
- **Local HTTP API & persistence:** binds to `127.0.0.1:45890`; stores identity, aliases, and recent messages in `~/.local/share/bloodlan/` on Linux.

## Linux usage

```sh
# Build the daemon
blood build --release -o bloodlan

# Run the daemon in the background
./bloodlan start --name "Laptop"

# Build and install the GTK3 app
cd linux_gui && blood build --release -o ../bloodlan-gui && cd ..
./desktop/install.sh

# CLI commands
./bloodlan status
./bloodlan peers
./bloodlan send "hello everyone on wifi"
./bloodlan send --to PEER_ID "private msg"
./bloodlan log
./bloodlan stop

# Optional: auto-start the lightweight daemon on login (reversible)
./bloodlan install-service
systemctl --user enable --now bloodlan
# To undo: systemctl --user disable --now bloodlan
```

## Android build

Download the latest APK from [Releases](https://github.com/Faint6005/bloodlan/releases), or push to GitHub Actions (`.github/workflows/build-android.yml`) to cross-compile the Blood core for `android-arm64` and build `bloodlan.apk`. See [android/README.md](android/README.md) for architecture details.

## Changelog

See [CHANGELOG.md](CHANGELOG.md).

## License

Licensed under the [Apache License 2.0](LICENSE).
