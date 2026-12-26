# VersionBridge

[![build](https://github.com/newlandpe/VersionBridge/actions/workflows/build.yml/badge.svg)](https://github.com/newlandpe/VersionBridge/actions/workflows/build.yml)

WaterdogPE plugin: connects **Minecraft Bedrock 1.18.0–1.26.60** clients (protocols `475–2225`) to a **1.26.70** server (`2259`).

## Build and installation
1. Place `Waterdog.jar` in `libs/` (a build with codec `2259` support).
2. Run `python3 tools/gen_content.py` (generates item and entity lists from `axolotl-pm/BedrockData`; requires internet access).
   Then run `python3 tools/gen_item_renames.py` to refresh the legacy item names (from `axolotl-pm/BedrockItemUpgradeSchema`).
3. Run `./build.sh` (compiles for Java 17+, packages `build/VersionBridge.jar`, and runs the tests).
4. Copy `build/VersionBridge.jar` to WaterdogPE's `plugins/` directory.

## Server requirements
- Version `1.26.70` (Axolotl-PM `5.53.0`).
- Hashed block IDs enabled (`network.block-network-ids-are-hashes: true` in `pocketmine.yml`); otherwise, players are disconnected with an explanation.
- Accepts logins from the proxy (`xbox-auth=off` in `server.properties`).
- Do not run `LittleBrother` alongside this plugin for the same client versions.

## How it works
`BridgeHandler` sits on the proxy-to-server connection, so WaterdogPE sees only the client version.
CloudburstMC codecs translate field formats, while `ProtocolStep` implementations handle content changes:

    client → TranslatingCodecHelper/BlockMapping → [475 → 486 → 503 → V527ToV534 → … → V766ToV776 → V786ToV800 → … → V1001ToV2168 → … → V2225ToV2259] → server

- For clients before `1.19.30`, the plugin performs the `NetworkSettings` handshake itself and connects over RakNet 11. To do this, servers from `config.yml` are replaced with `BridgedServerInfo` instances.
- `ChunkRewriter`: downgrades `v9` subchunks to `v8` for `1.18.0` (`475`), remaps 3D biome palettes using `content/biome-ids/`, and converts `FrontText` sign block entities inside chunks/subchunks for clients before `1.20.0`.
- `V766ToV776`: for clients at or below `1.21.50`, holds `StartGame` until `ItemComponent` arrives and embeds the item registry in `StartGame`.
- `V786ToV800`: for clients at or below `1.21.70`, converts `BiomeDefinitionList` to NBT `definitions`.
- `V1001ToV2168`: for clients at or below `1.26.30`, converts `PlayerList`/`SetScore` from packet-level actions to per-entry actions and combines `CraftingData` into a shared `craftingData` list.
- `V2225ToV2259`: checks `blockNetworkIdsHashed`, registers the item dictionary by ID and name, fills required `LoginPacket` fields (`ProfileHash` and other `ClientData` fields), and converts `ChatPacket` to `TextPacket`.
- `V527ToV534`: converts `UpdateAbilities` to `AdventureSettings` for `1.19.0` (including build/mine/container/operator/flight permissions).
- `TranslatingCodecHelper` + `TranslatedBlockDefinition`: zero-traversal translation at the codec layer — intercepts `ItemData`, `ItemDescriptorWithCount`, `EntityDataMap` writes, and `BlockDefinition` reads across all 220+ packet types without per-packet `instanceof` boilerplate.
- `MethodHandleNormalizer`: cached `MethodHandle` NPE-fallback on packet encoding that fills safe non-trigger null fields (with a one-time warning) if a serializer encounters an unexpected `null`.
- `PacketNormalizer`: explicit semantic defaults for container close types, `ItemUseTransaction` metadata, `FullContainerName` on item stack requests/responses, and legacy client fields.
- `ItemRenames`: shows renamed or split items to older clients under their legacy name and meta, and maps them back to the server name.
- `BlockRemapStep`: translates chunks (including 3D biome palettes using `content/biome-ids/`), subchunks, block-related `LevelEvent` packets (break and hit particles), and `LevelSoundEvent` packets.
- `ContentRemapStep`: manages startup registries, filters unknown entities (suppressing follow-up packets for hidden entities) and villager trades, filters/translates `CraftingDataPacket` recipes/mixes/reducers and `CreativeContentPacket`, and converts `FrontText` signs for clients before `1.20.0`.
- `EntityDataSanitizer`: automatically strips `EntityDataMap` keys and `EntityFlag` bits not registered in the target client codec helper.
- `tools/gen_mappings.py` generates block tables in `resources/blocks/` from `axolotl-pm/BedrockData` and `BedrockBlockUpgradeSchema` (`1.26.70`). It also finds the closest matching state for server `addedProperties` introduced in `1.26.50–1.26.70` (stairs, fences, repeaters, scaffolding, and others). Exact matches are written first, so `toServer()` always returns the canonical server state.

## Limitations
- An unknown inventory item appears as paper labelled with its identifier (in the lore if the item has a custom name). Unknown items without a network ID appear as an empty slot, and recipes that use unknown items are skipped. Unknown entities are not created.
- Packets that cannot be decoded or encoded are dropped with a warning in the log.
- Tests check translation across all 49 `ProtocolVersion` entries (`475–2225`); live gameplay should still be checked with real clients.

## Contributing

Contributions are welcome and appreciated! Here's how you can contribute:

1. Fork the project
2. Create your feature branch (`git checkout -b feature/AmazingFeature`)
3. Commit your changes (`git commit -m 'Add some AmazingFeature'`)
4. Push to the branch (`git push origin feature/AmazingFeature`)
5. Open a Pull Request

Please make sure to update tests as appropriate and adhere to the existing coding style.

## License

This project is licensed under the CSSM Unlimited License v2.0 (CSSM-ULv2). Please note that this is a custom license. See the [LICENSE](LICENSE) file for details.
