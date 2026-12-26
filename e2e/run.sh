#!/usr/bin/env bash
# Usage: PHP=... SERVER_PHAR=... WATERDOG_JAR=... PLUGIN_JAR=... BOT=... PROTOCOL=2168 e2e/run.sh
set -euo pipefail
: "${PHP:?}" "${SERVER_PHAR:?}" "${WATERDOG_JAR:?}" "${PLUGIN_JAR:?}" "${BOT:?}" "${PROTOCOL:?}"

ROOT=$(cd "$(dirname "$0")/.." && pwd)
for v in PHP SERVER_PHAR WATERDOG_JAR PLUGIN_JAR BOT; do
  printf -v "$v" '%s' "$(realpath "${!v}")"
done
: "${SERVER_PORT:=19133}" "${PROXY_PORT:=19132}"
WORK="$ROOT/e2e-work/$PROTOCOL"
rm -rf "$WORK"
mkdir -p "$WORK/server/plugins" "$WORK/proxy/plugins"

mkdir -p "$WORK/server/plugins/E2EScenario"
cp "$ROOT/e2e/scenario/E2EScenario/Scenario.php" "$WORK/server/plugins/E2EScenario/"
cp "$ROOT/e2e/scenario/E2EScenario/plugin.yml" "$WORK/server/plugins/E2EScenario/"
cp "$PLUGIN_JAR" "$WORK/proxy/plugins/VersionBridge.jar"

# WaterdogPE opens its downstream RakNet session with the client's RakNet
# version. PocketMine 5.53 accepts only RakNet 11, while Bedrock before 1.19.30
# used RakNet 10. Match the test server transport to the client being tested.
if (( PROTOCOL < 554 )); then
  "$PHP" -d phar.readonly=0 -r '
$phar = new Phar($argv[1]);
$path = "src/network/mcpe/raklib/RakLibInterface.php";
$source = $phar[$path]->getContent();
$needle = "private const MCPE_RAKNET_PROTOCOL_VERSION = 11;";
if(substr_count($source, $needle) !== 1){
    fwrite(STDERR, "PocketMine RakNet protocol constant not found\n");
    exit(1);
}
$phar[$path] = str_replace($needle, "private const MCPE_RAKNET_PROTOCOL_VERSION = 10;", $source);
' "$SERVER_PHAR"
fi

cat > "$WORK/server/server.properties" <<CFG
server-port=$SERVER_PORT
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
  host: 0.0.0.0:$PROXY_PORT
  priorities:
    - lobby
servers:
  lobby:
    address: 127.0.0.1:$SERVER_PORT
    server_type: bedrock
online_mode: false
use_login_extras: false
network_settings:
  connection_throttle: -1
  login_throttle: -1
CFG

# Each process runs in its own group: PocketMine leaves a console reader child that keeps the port.
PIDS=()
cleanup() { for p in "${PIDS[@]}"; do kill -KILL -- "-$p" 2>/dev/null || true; done; }
trap cleanup EXIT

(cd "$WORK/server" && exec setsid "$PHP" "$SERVER_PHAR" --no-wizard --disable-ansi \
  --data="$WORK/server" --plugins="$WORK/server/plugins" < <(exec tail -f /dev/null)) > "$WORK/server.log" 2>&1 &
PIDS+=($!)

for _ in $(seq 60); do
  grep -q 'Done (' "$WORK/server.log" && break
  sleep 2
done
grep -q 'Done (' "$WORK/server.log" || { cat "$WORK/server.log"; echo "server did not start"; exit 1; }

(cd "$WORK/proxy" && exec setsid java -jar "$WATERDOG_JAR" < <(exec tail -f /dev/null)) > "$WORK/proxy.log" 2>&1 &
PIDS+=($!)
sleep 10

status=0
"$BOT" -addr "127.0.0.1:$PROXY_PORT" -protocol "$PROTOCOL" -out "$WORK/packets.json" 2>&1 | tee "$WORK/bot.log" || status=1

grep -q 'SCENARIO_DONE' "$WORK/server.log" || { echo "scenario did not run"; status=1; }
grep -q 'E2E_CHAT_RECEIVED' "$WORK/server.log" || { echo "server did not receive the chat probe"; status=1; }
grep -q 'E2E_DROP_RECEIVED' "$WORK/server.log" || { echo "server did not receive the drop action"; status=1; }
grep -q 'E2E_BREAK_RECEIVED' "$WORK/server.log" || { echo "server did not receive the block break action"; status=1; }
grep -q 'E2E_CHEST_INTERACT' "$WORK/server.log" || { echo "server did not receive the chest interaction"; status=1; }
grep -q 'E2E_CHEST_CLOSED' "$WORK/server.log" || { echo "server did not receive the chest close"; status=1; }
# Startup noise from WaterdogPE itself, unrelated to translation.
NOISE='STUN |UDP socket creation failed|Address resolution failed for stun|Send failed, errno=101|Custom build\?|Log4j|Advanced terminal|does not exist in protocol'
if grep -nE '(WARN|ERROR|FATAL)|Exception' "$WORK/proxy.log" | grep -vE "$NOISE"; then
  echo "proxy reported problems (see lines above)"; status=1
fi
if grep -nE 'CRITICAL|EMERGENCY' "$WORK/server.log"; then
  echo "server reported problems"; status=1
fi
[ "$status" = 0 ] || tail -n 50 "$WORK/server.log" "$WORK/proxy.log"
exit "$status"
