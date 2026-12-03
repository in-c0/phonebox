#!/bin/bash
# Downloads the test recordings Ji's phone uploaded (only when she switched "테스트 녹음 보내기" on) into
# ambient-bench/journey/tapes/ as 16 kHz mono s16le .raw, with index.json. Private audio: the folder is gitignored,
# never commit a tape or quote what is said on it.   usage: CVF=/path/to/combinatory-venture-farming bash fetch-tapes.sh
set -euo pipefail
OUT="$(cd "$(dirname "$0")" && pwd)/tapes"; mkdir -p "$OUT"
cat > "$OUT/.get.sh" <<GET
set -e
api="https://api.cloudflare.com/client/v4/accounts/\$CLOUDFLARE_ACCOUNT_ID/storage/kv/namespaces"
id=\$(curl -fsS -H "Authorization: Bearer \$CLOUDFLARE_API_TOKEN" "\$api?per_page=100" | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{process.stdout.write(JSON.parse(s).result.find(x=>x.title==="ji-line-JL").id)})')
curl -fsS -H "Authorization: Bearer \$CLOUDFLARE_API_TOKEN" "\$api/\$id/values/ambient:audio:index" -o "$OUT/index.json"
node -e 'for (const t of JSON.parse(require("fs").readFileSync(process.argv[1]))) console.log(t.key)' "$OUT/index.json" | while read -r key; do
  f="$OUT/\$(echo "\$key" | sed "s/ambient:audio://; s/[:.]/-/g").raw"
  [ -f "\$f" ] || curl -fsS -H "Authorization: Bearer \$CLOUDFLARE_API_TOKEN" "\$api/\$id/values/\$(node -e 'process.stdout.write(encodeURIComponent(process.argv[1]))' "\$key")" -o "\$f" || rm -f "\$f"
done
GET
(cd "$CVF" && node jiline/gate/secret.mjs run CLOUDFLARE_API_TOKEN,CLOUDFLARE_ACCOUNT_ID -- bash "$OUT/.get.sh"); rm -f "$OUT/.get.sh"
node -e 'for (const t of JSON.parse(require("fs").readFileSync(process.argv[1]))) console.log(t.at, t.kind, t.version, t.sec + "s")' "$OUT/index.json"
