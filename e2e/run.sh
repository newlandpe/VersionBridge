#!/usr/bin/env bash
# Usage: PHP=... SERVER_PHAR=... WATERDOG_JAR=... PLUGIN_JAR=... BOT=... PROTOCOL=2168 e2e/run.sh
set -euo pipefail
: "${PHP:?}" "${SERVER_PHAR:?}" "${WATERDOG_JAR:?}" "${PLUGIN_JAR:?}" "${BOT:?}" "${PROTOCOL:?}"

ROOT=$(cd "$(dirname "$0")/.." && pwd)
for v in PHP SERVER_PHAR WATERDOG_JAR PLUGIN_JAR BOT; do
  printf -v "$v" '%s' "$(realpath "${!v}")"
done
WORK="$ROOT/e2e-work/$PROTOCOL"
rm -rf "$WORK"
mkdir -p "$WORK/server/plugins" "$WORK/proxy/plugins"

mkdir -p "$WORK/server/plugins/E2EScenario"
cp "$ROOT/e2e/scenario/E2EScenario/Scenario.php" "$WORK/server/plugins/E2EScenario/"
cp "$ROOT/e2e/scenario/E2EScenario/plugin.yml" "$WORK/server/plugins/E2EScenario/"
cp "$PLUGIN_JAR" "$WORK/proxy/plugins/VersionBridge.jar"

cat > "$WORK/server/server.properties" <<CFG
server-port=19133
enable-ipv6=off
xbox-auth=off
gamemode=creative
difficulty=easy
level-type=flat
CFG
cat > "$WORK/server/pocketmine.yml" <<CFG
network:
  block-network-ids-are-hashes: true
CFG
cat > "$WORK/proxy/config.yml" <<CFG
listener:
  host: 0.0.0.0:19132
  priorities:
    - lobby
servers:
  lobby:
    address: 127.0.0.1:19133
    server_type: bedrock
online_mode: false
use_login_extras: false
CFG

trap 'kill $(jobs -p) 2>/dev/null || true' EXIT

(cd "$WORK/server" && tail -f /dev/null | "$PHP" "$SERVER_PHAR" --no-wizard --disable-ansi \
  --data="$WORK/server" --plugins="$WORK/server/plugins") > "$WORK/server.log" 2>&1 &

for _ in $(seq 60); do
  grep -q 'Done (' "$WORK/server.log" && break
  sleep 2
done
grep -q 'Done (' "$WORK/server.log" || { cat "$WORK/server.log"; echo "server did not start"; exit 1; }

(cd "$WORK/proxy" && tail -f /dev/null | java -jar "$WATERDOG_JAR") > "$WORK/proxy.log" 2>&1 &
sleep 10

status=0
"$BOT" -protocol "$PROTOCOL" -out "$WORK/packets.json" 2>&1 | tee "$WORK/bot.log" || status=1

grep -q 'SCENARIO_DONE' "$WORK/server.log" || { echo "scenario did not run"; status=1; }
if grep -nE '(WARN|ERROR|FATAL)|Exception' "$WORK/proxy.log"; then
  echo "proxy reported problems (see lines above)"; status=1
fi
if grep -nE 'CRITICAL|EMERGENCY' "$WORK/server.log"; then
  echo "server reported problems"; status=1
fi
[ "$status" = 0 ] || tail -n 50 "$WORK/server.log" "$WORK/proxy.log"
exit "$status"
