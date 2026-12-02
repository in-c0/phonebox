#!/bin/bash
# Publishes a signed Ambient build as a GitHub release; installed phones pick it up within an hour and
# install it themselves. Run from a session that has a combinatory-venture-farming clone (for the gate):
#   CVF=/path/to/combinatory-venture-farming bash android/ambient/release.sh
# Bump versionCode in android/ambient/build.gradle.kts first.
set -euo pipefail
cd "$(dirname "$0")/.."
KEYS=$(mktemp -d); trap 'shred -u "$KEYS"/* 2>/dev/null; rmdir "$KEYS"' EXIT
cat > "$KEYS/get.sh" <<GET
set -e
for f in ambient-release.jks keystore.properties; do
  curl -sf -o "$KEYS/\$f" "https://api.cloudflare.com/client/v4/accounts/\$CLOUDFLARE_ACCOUNT_ID/r2/buckets/in-c0-signing-keys/objects/ambient/android/\$f" -H "Authorization: Bearer \$CLOUDFLARE_API_TOKEN"
done
GET
(cd "$CVF" && node jiline/gate/secret.mjs run CLOUDFLARE_API_TOKEN,CLOUDFLARE_ACCOUNT_ID -- bash "$KEYS/get.sh")
set -a; . "$KEYS/keystore.properties"; set +a; export AMBIENT_STORE_FILE="$KEYS/ambient-release.jks"
./gradlew -q :ambient:testDebugUnitTest :ambient:lintRelease :ambient:assembleRelease
CODE=$(grep -o 'versionCode = [0-9]*' ambient/build.gradle.kts | grep -o '[0-9]*')
NAME=$(grep -o 'versionName = "[^"]*"' ambient/build.gradle.kts | cut -d'"' -f2)
APK="$KEYS/Ambient-$CODE.apk"; cp ambient/build/outputs/apk/release/ambient-release.apk "$APK"
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
REL=$(gh api repos/in-c0/phonebox/releases -f tag_name="ambient-v$NAME" -f target_commitish=main -f name="Ambient $NAME" \
  -f body="Ambient $NAME ($CODE). Phones update themselves. sha256: $SHA" --jq .upload_url | sed 's/{.*//')
gh api "$REL?name=Ambient-$CODE.apk" -X POST -H "Content-Type: application/vnd.android.package-archive" --input "$APK" --jq .browser_download_url
cp "$APK" "${OUT:-/tmp}/" 2>/dev/null || true
