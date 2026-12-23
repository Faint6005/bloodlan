# Changelog

## v0.5.0 (2026-12-23)

- **Renamed to Bloodlan:** unique name across the codebase, Android package (`dev.bloodlan`), binaries (`bloodlan`, `bloodlan-gui`), systemd unit (`bloodlan.service`), and downloads folder (`Downloads/bloodlan/`).
- **New app icon:** matching dark-violet squircle chat bubble with Wi-Fi signal arcs on Android (adaptive + legacy mipmaps + notification icon) and Linux (`bloodlan.svg`).
- **Message reactions:** Instagram/WhatsApp-style 6-emoji bar (`❤️ 😂 😮 😢 🙏 👍`) synced across LAN peers, with grouped clickable pills below each bubble.
- **Link previews:** shared `http://` / `https://` links automatically render a dark preview card with site name, title, description, and cached website image (SSRF-safe, private IPs blocked).
- **Update alerts & plain-language changelog:** checks GitHub Releases once on open and once each morning (with ETag + free LAN `hello` gossip so one device notifies everyone on the same Wi-Fi), plus a short "What's new" popup shown once after every update.

## v0.4.2 (2026-12-23)

- **Stable APK signing:** CI now signs builds with a persistent repository secret keystore (falling back to the default debug keystore for forks without secrets) and bumps `versionCode` to `2`, so future updates install right over the previous version without uninstalling.

## v0.4.1 (2026-12-23)

- **Android reply bubble fix:** added explicit `WRAP_CONTENT` layout params inside message bubbles so reply text is no longer clipped to narrow quote card widths.
- **Android auto-save reliability:** reads received files directly from local daemon storage instead of loopback HTTP, retries `MediaStore.Downloads` with `application/octet-stream` if MIME insert fails, falls back to direct `Downloads/bloodlan/<sender>/` writes, removes failed pending entries, and only shows `"Saved ..."` after a successful write.
- **Linux clickable notifications:** `notify-send -A default=Open --wait` runs detached so clicking a notification opens `bloodlan-gui` when closed.

## v0.4.0 (2026-12-23)

- **Default-app file opening:** added zero-dependency `BloodlanFileProvider` + `REQUEST_INSTALL_PACKAGES` + `canRequestPackageInstalls()` check + `Intent.createChooser` on Android so `.apk`, `.pdf`, and other files open properly. Switched Linux `/api/open-file` to detached `xdg-open` with color-coded file badges (`APK`, `PDF`, `ZIP`), **Open**, and **Show in folder** actions.
- **In-chat media viewers:** added dark in-app Image Viewer and Video Player modals on Linux and full-screen cutout-safe viewers on Android, plus `SeekBar` / progress bar audio players with durations and Open buttons for non-voice audio files.
- **Read receipts:** added `seen` wire packets and `POST /api/seen` triggered only while actively viewing the chat, with distinct pending (`·`), delivered (grey `✓✓`), and seen (bright `✓✓`) indicators.
- **Replies:** added reply metadata on text/file packets, side reply button, reply preview bar above the composer, and quoted reply cards inside bubbles.
- **Active-chat notification suppression:** suppressed popup notifications for the chat you are actively viewing on both Linux (`POST /api/active-chat`) and Android (`BloodlanService.activeChatPeer`).
- **Device renaming:** added `aliases.json` + `POST /api/peer/alias` and dark rename dialogs on both platforms for renaming your own device or setting peer nicknames (with Reset).
- **Emoji picker (Linux only):** added a 40-emoji dark popover inside the composer pill on Linux.
- **30-day voice note cleanup:** added automatic pruning of recorded `voice-*.wav` notes older than 30 days on startup and hourly (text messages are kept; voice calls are never saved).
- **Linux close-vs-quit lifecycle:** closing the window (`X`/`Esc`) exits `bloodlan-gui` while keeping `bloodlan.service` running for notifications; `Ctrl+Q` / **Quit bloodlan completely** stops both.
- **Cleanup:** removed unused `desktop/bloodlan-app`, unused drawables (`ic_paste.xml`, `ic_video.xml`), dead constants, duplicate helper, unused FFI/CSS entries, and unused `std.sys.Clock` `needs`.

## v0.3.0 (2026-12-23)

- Initial public release under Apache-2.0 with pure Blood core, Linux GTK3 app (`bloodlan-gui`), Android Kotlin Material 3 UI, cross-platform `LVO1` voice calls with Android speaker/earpiece toggle, automatic file saving under `Downloads/bloodlan/<sender_device_name>/`, and GitHub Actions APK builds.
