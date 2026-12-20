#!/usr/bin/env bash
# Install the nightly emulator-gate systemd user timer on this host.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"
export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"
mkdir -p "$DEST"
cp "$HERE/systemd/hanami-emu-gate.service" "$HERE/systemd/hanami-emu-gate.timer" "$DEST/"
systemctl --user daemon-reload
systemctl --user enable --now hanami-emu-gate.timer
systemctl --user list-timers hanami-emu-gate.timer --no-pager
echo "Installed. Checkout expected at ~/hanami-emu-gate on merged main."
echo "Linger (timer without login): $(loginctl show-user "$USER" -p Linger --value 2>/dev/null || echo unknown)"
