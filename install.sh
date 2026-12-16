#!/usr/bin/env bash
# Install, update or remove Mindbook for this user only (no sudo): the program in ~/.local/bin, a launcher in the
# app menu, and a login service that keeps it running (this computer and Tailscale only) so your phone can reach it.
#
#   New computer:   curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash
#   From a copy:    bash install.sh            (builds from source when Rust is installed)
#   Tailscale:      bash install.sh --tailscale
#   Remove:         bash install.sh --remove   (your notes in ~/Mindbook are never touched)
#   --update is used by "mindbook update": keeps the old program and puts it back if the new one does not start.
set -euo pipefail
REPO=Tariq-Anjum/Mindbook
BUNDLE=mindbook-linux-x86_64.tar.gz
mode=${1:-}
# Local files are used only when this script runs from a saved file (not "curl | bash", which runs it from a pipe).
here=/nonexistent
if [[ -f ${BASH_SOURCE[0]:-} ]]; then here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd); fi
bin="$HOME/.local/bin/mindbook"
apps="$HOME/.local/share/applications"
icons="$HOME/.local/share/icons/hicolor/scalable/apps"
unit="$HOME/.config/systemd/user/mindbook.service"
conf="$HOME/.config/mindbook"
fetch() { curl --proto =https --proto-redir =https --tlsv1.2 --max-redirs 5 --max-filesize 60000000 -fsSL "$@"; }
ask() { [[ -r /dev/tty ]] && read -rp "$1 [y/N] " a </dev/tty && [[ $a == [yY]* ]]; }

tailscale_addon() {
  if command -v tailscale >/dev/null && tailscale ip -4 >/dev/null 2>&1; then
    echo "Tailscale is connected. Link your phone with: mindbook pair"
    return
  fi
  echo
  echo "Add-on: Tailscale (free) lets your phone reach Mindbook from anywhere, privately and encrypted."
  echo "It is made by Tailscale Inc. (https://tailscale.com). Your notes travel encrypted between your own devices; Tailscale cannot read them."
  if ! ask "Set up Tailscale now? It asks for your password and opens a sign-in link."; then
    echo "Skipped. To add it later, run:"
    echo "  curl -fsSL https://raw.githubusercontent.com/Tariq-Anjum/Mindbook/main/install.sh | bash -s -- --tailscale"
    return
  fi
  command -v tailscale >/dev/null || curl -fsSL https://tailscale.com/install.sh | sh
  sudo systemctl enable --now tailscaled
  sudo tailscale up --operator="$USER"
  echo "Tailscale is ready. Mindbook starts using it within 15 seconds. Link your phone with: mindbook pair"
}

if [[ $mode == --remove ]]; then
  systemctl --user disable --now mindbook 2>/dev/null || true
  rm -f "$bin" "$bin.old" "$apps/mindbook.desktop" "$icons/mindbook.svg" "$unit"
  systemctl --user daemon-reload 2>/dev/null || true
  echo "Removed Mindbook. Your notes in ~/Mindbook are kept."
  exit
fi
if [[ $mode == --tailscale ]]; then tailscale_addon; exit; fi

# 1. Get the program: an unpacked release, a source copy, or download the newest release.
if [[ -x $here/mindbook && -f $here/icon.svg ]]; then
  prog=$here/mindbook icon=$here/icon.svg
elif grep -qs '^name = "mindbook"' "$here/Cargo.toml" && command -v cargo >/dev/null; then
  (cd "$here" && cargo build --release --locked)
  prog=$here/target/release/mindbook icon=$here/ui/icon.svg
else
  [[ $(uname -m) == x86_64 ]] || { echo "No ready-made Mindbook for $(uname -m) yet. Install Rust and build from the source." >&2; exit 1; }
  tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
  echo "Downloading the newest Mindbook..."
  fetch -o "$tmp/$BUNDLE" "https://github.com/$REPO/releases/latest/download/$BUNDLE"
  fetch -o "$tmp/SHA256SUMS" "https://github.com/$REPO/releases/latest/download/SHA256SUMS"
  (cd "$tmp" && grep " \*\?$BUNDLE\$" SHA256SUMS | sha256sum -c --quiet -) || { echo "The download is damaged. Nothing was changed." >&2; exit 1; }
  tar -xzf "$tmp/$BUNDLE" -C "$tmp"
  bash "$tmp/mindbook/install.sh" "$@"
  exit
fi

# 2. A port of its own: 4142, or the next free one when someone else on this computer already uses it.
mkdir -p "$conf"
if [[ ! -f $conf/port ]]; then
  port=4142
  if ! systemctl --user -q is-active mindbook 2>/dev/null; then
    while ss -Hltn "sport = :$port" 2>/dev/null | grep -q .; do port=$((port + 1)); done
  fi
  echo $port > "$conf/port"
fi
port=$(cat "$conf/port")

# 3. Install for this user.
[[ $mode == --update && -f $bin ]] && cp -f "$bin" "$bin.old"
install -Dm755 "$prog" "$bin.new" && mv -f "$bin.new" "$bin"
install -Dm644 "$icon" "$icons/mindbook.svg"
mkdir -p "$apps" "$(dirname "$unit")"
cat > "$apps/mindbook.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Mindbook
Comment=Notebook for you and your AI agents
Exec=$bin
Icon=mindbook
Terminal=false
Categories=Office;
StartupNotify=false
EOF
cat > "$unit" <<EOF
[Unit]
Description=Mindbook notebook server (this computer and Tailscale only)

[Service]
ExecStart=$bin serve
Restart=on-failure
RestartSec=5
MemoryMax=64M
Nice=10

[Install]
WantedBy=default.target
EOF
if ! command -v systemctl >/dev/null || ! systemctl --user show-environment >/dev/null 2>&1; then
  # Containers, WSL without systemd, minimal systems: installed, but nothing starts it at login.
  echo "Installed. This computer has no login service manager (systemd), so Mindbook does not start by itself."
  echo "Start it with: mindbook serve    then open http://127.0.0.1:$port"
  exit 0
fi
systemctl --user daemon-reload
systemctl --user enable mindbook >/dev/null 2>&1
systemctl --user restart mindbook

# 4. Check that it answers; after an update that does not, put the old program back.
healthy() { for _ in $(seq 20); do curl -fs -o /dev/null "http://127.0.0.1:$port/" && return 0; sleep 0.5; done; return 1; }
if ! healthy; then
  if [[ $mode == --update && -f $bin.old ]]; then
    mv -f "$bin.old" "$bin"; systemctl --user restart mindbook
    echo "The new version did not start, so the old one is back. Nothing else changed." >&2
  else
    echo "Mindbook was installed but does not answer yet. See: journalctl --user -u mindbook" >&2
  fi
  exit 1
fi
if [[ $mode == --update ]]; then
  echo "Updated. Mindbook is running the new version."
  exit
fi
echo "Installed. Mindbook starts when you log in. Open it from the app menu, or run: mindbook"
tailscale_addon
