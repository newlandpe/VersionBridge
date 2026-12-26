# Test environment

## Components
- PocketMine-MP: Axolotl-PM fork `5.53.0` (`1.26.70`, protocol `2259`).
- In `pocketmine.yml`, set `network.block-network-ids-are-hashes: true` under the `network` section (the default is `false`).
- In `server.properties`, set `xbox-auth=off`. Use the firewall to allow connections to the server port only from the proxy.
- The backend transport must include `raknet`.
- Remove `LittleBrother.phar` from backend `plugins/` directories to avoid conflicts with `VersionBridge`.
- Run WaterdogPE with `VersionBridge.jar` in `plugins/`. For diagnostics, use `java -Dversionbridge.trace=true -jar Waterdog.jar`.
- Clients to test: `1.26.31.1` (`1001`), `1.26.40/44` (`2168`), `1.26.50` (`2193`), `1.26.60` (`2225`), plus `1.21.x`, `1.20.80` (`671`), `1.19.0` (`527`), and `1.18.0–1.18.30` (`475–503`).

Tracing logs packet names only. Enable it only in the test environment because the log grows very quickly.

## Login and gameplay (for each client)
- [ ] Log in; verify the server shows the correct username and skin (`ProfileHash` and required `ClientData` fields).
- [ ] Resource packs: the loading screen completes.
- [ ] Spawn: `StartGame` and `ItemComponent` arrive, and chunks are visible (stairs, fences, and repeaters do not appear as `info_update`).
- [ ] Inventory, creative mode (groups and icons), and other players (`AddPlayerPacket`) load without a crash.
- [ ] Crafting: recipes are present, and the crafting table works without disconnecting.
- [ ] Player list, scoreboard, and biome colors work.
- [ ] Break and place blocks in survival and creative; verify particles and sounds.
- [ ] Switch to a second server (`lobby-1` ↔ `survival-1`) and back.
- [ ] With a server that does not use hashed IDs, the player sees the reason for the rejection.

## Automated inventory harness

Run `./build.sh`. It runs the existing protocol checks and a byte-level harness for protocol `527` (Minecraft Bedrock `1.19.0`) against protocol `2259` (`1.26.70`). The harness checks inventory content and slot packets from server to client, plus inventory transactions and item stack requests from client to server. A passing result verifies packet encoding, bridge translation, and decoding with the other protocol codec; it does not simulate a real WaterdogPE connection or prove that the game client stays stable during live play.

## What to save when something fails
Record the client version, the action immediately before the failure, the proxy log (the last 200 tracing lines), and the server log.
