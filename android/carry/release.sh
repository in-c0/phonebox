#!/bin/bash
# Publishes a built Carry APK; installed copies find it and update themselves (Update.kt).
#   bash android/carry/release.sh path/to/carry.apk
# Raise versionCode first. The APK must be signed with the key of the installed app, or Android refuses the update.
set -euo pipefail
APK=$1; cd "$(dirname "$0")"
CODE=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' build.gradle.kts); NAME=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' build.gradle.kts)
git fetch -q origin main
[ -z "$(git status --porcelain)" ] && git diff --quiet HEAD origin/main || { echo "publish only what is on main: the source must be public with the app (GPL-3.0)"; exit 1; }
TMP=$(mktemp -d); cp "$APK" "$TMP/carry-$NAME.apk"
printf '{"code":%s,"name":"Carry %s","file":"carry-%s.apk","sha256":"%s"}\n' "$CODE" "$NAME" "$NAME" "$(shasum -a 256 "$APK" | cut -c1-64)" > "$TMP/carry.json"   # Update.kt reads this
# A prerelease, so it never becomes this repository's "latest" release
gh release create "carry-v$CODE" "$TMP/carry-$NAME.apk" "$TMP/carry.json" --repo in-c0/phonebox --target "$(git rev-parse origin/main)" --prerelease --title "Carry $NAME" --notes "Carry test app. Installed copies update themselves. Contains RoboEyes, GPL-3.0-or-later; source: this tag."
