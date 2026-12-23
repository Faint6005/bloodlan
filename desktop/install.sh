#!/usr/bin/env sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$HOME/.local/bin" \
         "$HOME/.local/share/bloodlan" \
         "$HOME/.local/share/applications" \
         "$HOME/.local/share/icons/hicolor/scalable/apps"

cp -f "$ROOT/bloodlan" "$HOME/.local/bin/bloodlan"
chmod +x "$HOME/.local/bin/bloodlan"

cp -f "$ROOT/bloodlan-gui" "$HOME/.local/bin/bloodlan-gui"
chmod +x "$HOME/.local/bin/bloodlan-gui"

cp -f "$ROOT/desktop/bloodlan.svg" "$HOME/.local/share/icons/hicolor/scalable/apps/bloodlan.svg"
cp -f "$ROOT/desktop/send.svg" "$HOME/.local/share/bloodlan/send.svg"

cat > "$HOME/.local/share/applications/bloodlan.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Bloodlan
Comment=LAN Wi-Fi messenger and voice calls (plain LAN)
Exec=$HOME/.local/bin/bloodlan-gui
Icon=$HOME/.local/share/icons/hicolor/scalable/apps/bloodlan.svg
Categories=Network;Chat;
Terminal=false
StartupWMClass=bloodlan-gui
EOF

if [ "${1:-}" = "--autostart" ]; then
  mkdir -p "$HOME/.config/autostart"
  cat > "$HOME/.config/autostart/bloodlan.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Bloodlan
Comment=Start bloodlan in the system tray
Exec=$HOME/.local/bin/bloodlan-gui --start-hidden
Icon=$HOME/.local/share/icons/hicolor/scalable/apps/bloodlan.svg
Terminal=false
X-GNOME-Autostart-enabled=true
EOF
  echo "Enabled autostart in system tray (~/.config/autostart/bloodlan.desktop)"
fi

command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$HOME/.local/share/applications" || true
echo "Installed pure Blood bloodlan daemon, bloodlan-gui desktop app, tray icon, and menu entry."
