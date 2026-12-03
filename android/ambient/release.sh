#!/bin/bash
# Publishes a signed Ambient build to Ji Line (/ambient/latest, /ambient/apk); installed phones pick it up within an hour and
# install it themselves. Run from a session that has a combinatory-venture-farming clone (for the gate):
#   CVF=/path/to/combinatory-venture-farming bash android/ambient/release.sh
# Bump versionCode in android/ambient/build.gradle.kts first. Publishing stops if the journey replay has a new failure.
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
# Journey replay gate: the candidate's own pipeline must get through the user journeys in ambient-bench/journey
# (name → awake → sentence on screen) before anything is published. A replay pass is not a device pass.
# SKIP_JOURNEY=1 is for a release that cannot change the listening path (say so in the PR).
if [ "${SKIP_JOURNEY:-}" != "1" ]; then
  export $(bash ambient-bench/journey/setup.sh | xargs)
  ./gradlew -q :ambient-bench:journey -Precord="${OUT:-/tmp}/journey-record.json" | grep -E "^(PASS|FAIL|KNOWN|FIXED|REPLAY)"
  [ "${PIPESTATUS[0]}" = "0" ] || { echo "journey replay failed: not publishing"; exit 1; }
fi
./gradlew -q :ambient:testDebugUnitTest :ambient:lintRelease :ambient:assembleRelease
CODE=$(grep -o 'versionCode = [0-9]*' ambient/build.gradle.kts | grep -o '[0-9]*')
NAME=$(grep -o 'versionName = "[^"]*"' ambient/build.gradle.kts | cut -d'"' -f2)
APK="$KEYS/Ambient-$CODE.apk"; cp ambient/build/outputs/apk/release/ambient-release.apk "$APK"
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
# Publish to Ji Line KV (GitHub releases can't be created from cloud sessions).
cat > "$KEYS/put.sh" <<PUT
set -e
api="https://api.cloudflare.com/client/v4/accounts/\$CLOUDFLARE_ACCOUNT_ID/storage/kv/namespaces"
id=\$(curl -fsS -H "Authorization: Bearer \$CLOUDFLARE_API_TOKEN" "\$api?per_page=100" | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{process.stdout.write(JSON.parse(s).result.find(x=>x.title==="ji-line-JL").id)})')
curl -fsS -X PUT -H "Authorization: Bearer \$CLOUDFLARE_API_TOKEN" -H "Content-Type: application/octet-stream" --data-binary @"$APK" "\$api/\$id/values/ambient:apk" >/dev/null
printf '{"code":%s,"name":"%s","sha256":"%s","bytes":%s}' "$CODE" "$NAME" "$SHA" "\$(stat -c %s "$APK")" > "$KEYS/latest.json"
curl -fsS -X PUT -H "Authorization: Bearer \$CLOUDFLARE_API_TOKEN" -H "Content-Type: application/json" --data-binary @"$KEYS/latest.json" "\$api/\$id/values/ambient:latest" >/dev/null
echo published
PUT
(cd "$CVF" && node jiline/gate/secret.mjs run CLOUDFLARE_API_TOKEN,CLOUDFLARE_ACCOUNT_ID -- bash "$KEYS/put.sh")
curl -fsS https://ji-line.wldud5192.workers.dev/ambient/latest; echo
cp "$APK" "${OUT:-/tmp}/" 2>/dev/null || true
