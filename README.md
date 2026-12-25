# VersionBridge

Плагін WaterdogPE: клієнти **1.19.0–1.26.60** (протоколи `527–2225`) на сервері **1.26.70** (`2259`).

## Збірка та встановлення
1. Покладіть `Waterdog.jar` у `libs/` (збірка з підтримкою кодека `2259`).
2. `python3 tools/gen_content.py` (списки предметів і сутностей з `axolotl-pm/BedrockData`, потрібен інтернет).
3. `./build.sh` (компіляція під Java 17+, пакування `build/VersionBridge.jar` і запуск тестів).
4. Скопіюйте `build/VersionBridge.jar` у `plugins/` WaterdogPE.

## Вимоги до сервера
- версія `1.26.70` (Axolotl-PM `5.53.0`);
- хешовані ID блоків (`network.block-network-ids-are-hashes: true` у `pocketmine.yml`), інакше гравець відключається з поясненням;
- приймає логін від проксі (`xbox-auth=off` у `server.properties`);
- не використовуйте паралельно з `LittleBrother` для тих самих клієнтських версій.

## Як це працює
`BridgeHandler` стоїть на з'єднанні проксі → сервер, тому WaterdogPE бачить лише версію клієнта.
Формат полів перекладають кодеки CloudburstMC, а зміну змісту — кроки `ProtocolStep`:

    client → BlockRemapStep → ContentRemapStep → [V527ToV534 → … → V766ToV776 → V786ToV800 → … → V1001ToV2168 → … → V2225ToV2259] → server

- До `1.19.30` плагін сам проводить рукостискання `NetworkSettings` і підключається RakNet 11
  (для цього сервери з `config.yml` замінюються на `BridgedServerInfo`).
- `V766ToV776`: для `<= 1.21.50` притримує `StartGame` до `ItemComponent` і вбудовує реєстр предметів у `StartGame`.
- `V786ToV800`: для `<= 1.21.70` переводить `BiomeDefinitionList` у NBT `definitions`.
- `V1001ToV2168`: для `<= 1.26.30` розкладає `PlayerList`/`SetScore` на пакетні дії та збирає `CraftingData` у спільний список `craftingData`.
- `V2225ToV2259`: перевіряє `blockNetworkIdsHashed`, реєструє словник предметів (за ID і назвою), доповнює `LoginPacket` (`ProfileHash` та інші обов'язкові поля `ClientData`), переводить `ChatPacket` → `TextPacket`.
- `BlockRemapStep`: перекладає чанки, підчанки, `UpdateBlock`, `UpdateSubChunkBlocks`, блокові `LevelEvent` (частинки руйнування/удару) та `LevelSoundEvent`.
- `ContentRemapStep`: фільтрує невідомі предмети/сутності, перекладає іконки `CreativeItemGroup` та фільтрує/перекладає рецепти `CraftingDataPacket`.
- Таблиці блоків у `resources/blocks/` генерує `tools/gen_mappings.py` з `axolotl-pm/BedrockData` і `BedrockBlockUpgradeSchema` (`1.26.70`), включно із запасним підбором найближчого стану для `addedProperties` у `1.26.50–1.26.70` (сходи, паркани, повторювачі, риштування тощо). Точні відповідники записуються першими, тож `toServer()` завжди повертає канонічний стан сервера.

## Обмеження
- невідомий предмет показується як порожній слот (а рецепт із ним пропускається), невідома сутність не створюється;
- пакети, які не вдалося перекодувати, відкидаються з попередженням у лозі;
- тести перевіряють перекодування всіх 46 записів `ProtocolVersion` (`527–2225`), але живу гру все одно варто перевірити з реальними клієнтами.
