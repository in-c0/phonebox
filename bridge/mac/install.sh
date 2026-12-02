#!/bin/bash
# Installs/updates the Ambient bridge on the owner's always-on Mac as a launchd agent.
#   curl -fsSL https://raw.githubusercontent.com/in-c0/phonebox/main/bridge/mac/install.sh | bash
# Needs: Node 18+, and Claude Code (`claude`) already signed in on this Mac with the owner's plan.
# Re-run with PAIR=1 to open a new 10-minute pairing window for a phone.
set -euo pipefail
DIR="$HOME/.ambient-bridge"; LABEL=kim.ava.ambient-bridge
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
NODE="$(command -v node || true)"; CLAUDE="$(command -v claude || true)"
[ -n "$NODE" ] || { echo "Node not found (brew install node)"; exit 1; }
[ -n "$CLAUDE" ] || echo "warning: 'claude' not on PATH; Claude answers will fail until Claude Code is installed and signed in"
mkdir -p "$DIR" "$HOME/Library/LaunchAgents"
curl -fsSL https://raw.githubusercontent.com/in-c0/phonebox/main/bridge/mac/ambient-bridge.mjs -o "$DIR/ambient-bridge.mjs"
ARGS="<string>$NODE</string><string>$DIR/ambient-bridge.mjs</string>"
[ "${PAIR:-0}" = 1 ] && ARGS="$ARGS<string>--pair</string>"
cat > "$PLIST" <<PL
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array>$ARGS</array>
  <key>EnvironmentVariables</key><dict>
    <key>PATH</key><string>$(dirname "$NODE"):${CLAUDE:+$(dirname "$CLAUDE"):}/usr/local/bin:/opt/homebrew/bin:/usr/bin:/bin</string>
    <key>AMBIENT_GPT_CMD</key><string>${AMBIENT_GPT_CMD:-}</string>
  </dict>
  <key>RunAtLoad</key><true/><key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>$DIR/bridge.log</string><key>StandardErrorPath</key><string>$DIR/bridge.log</string>
</dict></plist>
PL
launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$PLIST"
sleep 1; curl -fsS http://127.0.0.1:47615/v1/health && echo && echo "Ambient bridge running. Open Ambient on the phone; it finds this Mac by itself."
