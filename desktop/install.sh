#!/usr/bin/env sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$HOME/.local/bin" \
         "$HOME/.local/share/lanmsg" \
         "$HOME/.local/share/applications" \
         "$HOME/.local/share/icons/hicolor/scalable/apps"

cp -f "$ROOT/lanmsg" "$HOME/.local/bin/lanmsg"
chmod +x "$HOME/.local/bin/lanmsg"

cp -f "$ROOT/lanmsg-gui" "$HOME/.local/bin/lanmsg-gui"
chmod +x "$HOME/.local/bin/lanmsg-gui"

cp -f "$ROOT/desktop/lanmsg.svg" "$HOME/.local/share/icons/hicolor/scalable/apps/lanmsg.svg"
cp -f "$ROOT/desktop/send.svg" "$HOME/.local/share/lanmsg/send.svg"

cat > "$HOME/.local/share/applications/lanmsg.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=lanmsg
Comment=LAN Wi-Fi messenger and voice calls (plain LAN)
Exec=$HOME/.local/bin/lanmsg-gui
Icon=$HOME/.local/share/icons/hicolor/scalable/apps/lanmsg.svg
Categories=Network;Chat;
Terminal=false
StartupWMClass=lanmsg-gui
EOF

if [ "${1:-}" = "--autostart" ]; then
  mkdir -p "$HOME/.config/autostart"
  cat > "$HOME/.config/autostart/lanmsg.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=lanmsg
Comment=Start lanmsg in the system tray
Exec=$HOME/.local/bin/lanmsg-gui --start-hidden
Icon=$HOME/.local/share/icons/hicolor/scalable/apps/lanmsg.svg
Terminal=false
X-GNOME-Autostart-enabled=true
EOF
  echo "Enabled autostart in system tray (~/.config/autostart/lanmsg.desktop)"
fi

command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$HOME/.local/share/applications" || true
echo "Installed pure Blood lanmsg daemon, lanmsg-gui desktop app, tray icon, and menu entry."
