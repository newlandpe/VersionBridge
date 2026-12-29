package io.github.chernegasergiy.versionbridge.waterdog;

import com.google.gson.JsonObject;
import com.nimbusds.jwt.SignedJWT;
import dev.waterdog.waterdogpe.network.protocol.ProtocolVersion;
import dev.waterdog.waterdogpe.network.protocol.user.HandshakeUtils;
import dev.waterdog.waterdogpe.network.protocol.user.LoginData;
import io.github.chernegasergiy.versionbridge.block.BlockMapping;
import io.github.chernegasergiy.versionbridge.core.TranslationSession;
import io.github.chernegasergiy.versionbridge.core.Versions;
import io.netty.buffer.ByteBufAllocator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.*;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleBlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemCategory;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemGroup;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemVersion;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.CraftingDataType;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.RecipeUnlockingRequirement;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.ShapedRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.ShapelessRecipeData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.DefaultDescriptor;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.util.VarInts;

/** Login, blocks, startup, recipes, and main packets for every protocol from 527 to 2225. */
public class AllVersionsTest {
    private static final int AIR_HASH = (int) 3690217760L;
    private static final int INFO_UPDATE_HASH = (int) 2407365888L;
    private static final int OAK_STAIRS_NONE = (int) 4172483059L;
    private static final int OAK_STAIRS_OUTER_LEFT = 1289467210;

    public static void main(String[] args) throws Exception {
        var generator = java.security.KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp384r1"));
        var keys = generator.generateKeyPair();
        int failures = 0;
        int checked = 0;
        for (ProtocolVersion version : ProtocolVersion.values()) {
            int protocol = version.getProtocol();
            if (protocol < 475 || protocol > 2225) continue;
            checked++;
            try {
                login(version, keys);
                blocks(protocol);
                packets(version);
                System.out.println("OK   " + version.name() + " (" + protocol + ")");
            } catch (Throwable e) {
                failures++;
                System.out.println("FAIL " + version.name() + " (" + protocol + ") " + e);
                e.printStackTrace(System.out);
            }
        }
        try {
            itemRuntimeIds();
            startupRegistries();
            contentAndEntityEnhancements();
            codecLevelAndFallbackTests();
        } catch (Throwable e) {
            failures++;
            System.out.println("FAIL startup registry remapping " + e);
            e.printStackTrace(System.out);
        }
        System.out.println("Checked " + checked + " protocol entries, failures=" + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    static void login(ProtocolVersion version, java.security.KeyPair keys) throws Exception {
        var clientData = new JsonObject();
        clientData.addProperty("GameVersion", version.getMinecraftVersion());
        var data = LoginData.builder().displayName("Player").uuid(UUID.randomUUID()).xuid("")
                .protocol(version).keyPair(keys).clientData(clientData).shouldSendCertificateChain(true).build();
        var serverVersion = ProtocolVersion.MINECRAFT_PE_1_26_70;
        var session = new TranslationSession(version.getCodec(), serverVersion.getCodec(),
                Versions.steps(version.getProtocol(), 2259).orElseThrow(), System.out::println);
        session.loginUpgrader(new LoginUpgrade(data));
        var out = session.serverbound(BedrockPacketWrapper.create(1, 0, 0, data.rebuildLoginPacket(), null),
                ByteBufAllocator.DEFAULT);
        require(out.size() == 1, "Login відкинуто");

        BedrockCodec server = serverVersion.getCodec();
        var helper = server.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        var buf = out.get(0).getPacketBuffer().retainedSlice();
        VarInts.readUnsignedInt(buf);
        var login = (LoginPacket) server.tryDecode(helper, buf, out.get(0).getPacketId(), PacketRecipient.SERVER);
        buf.release();
        out.forEach(BedrockPacketWrapper::release);
        require(login.getProtocolVersion() == 2259, "протокол " + login.getProtocolVersion());
        var publicKey = (ECPublicKey) keys.getPublic();
        var token = SignedJWT.parse(((TokenPayload) login.getAuthPayload()).getToken());
        require(HandshakeUtils.verifyJwt(token, publicKey), "підпис токена");
        for (String claim : new String[]{"cpk", "leguuid", "xname", "mid", "aud"}) {
            require(token.getJWTClaimsSet().getClaim(claim) != null, "немає " + claim);
        }
        var client = SignedJWT.parse(login.getClientJwt());
        require(HandshakeUtils.verifyJwt(client, publicKey), "підпис даних клієнта");
        require(client.getJWTClaimsSet().getClaim("MemoryTier") != null, "немає MemoryTier");
        require(client.getJWTClaimsSet().getClaim("ProfileHash") != null, "немає ProfileHash");
        require(version.getMinecraftVersion().equals(client.getJWTClaimsSet().getClaim("GameVersion")),
                "наявне поле перезаписано");
    }

    static void blocks(int protocol) {
        var mapping = BlockMapping.forProtocol(protocol);
        require(mapping.toClient(AIR_HASH) != mapping.toClient(12345), "повітря без відповідника");
        require(mapping.toServer(mapping.toClient(AIR_HASH)) == AIR_HASH, "повітря не повертається назад");
        require(mapping.knows(OAK_STAIRS_OUTER_LEFT), "oak_stairs outer_left не знайдено у таблиці");
        int stairsClient = mapping.toClient(OAK_STAIRS_OUTER_LEFT);
        int infoUpdateClient = mapping.toClient(INFO_UPDATE_HASH);
        require(stairsClient != infoUpdateClient, "oak_stairs outer_left впав у info_update");
        if (protocol < 2193) {
            require(stairsClient == mapping.toClient(OAK_STAIRS_NONE), "oak_stairs outer_left != none");
        }
        require(mapping.toServer(mapping.toClient(OAK_STAIRS_NONE)) == OAK_STAIRS_NONE,
                "oak_stairs none не повертається у канонічний стан сервера");
    }

    static void itemRuntimeIds() {
        var clientCodec = ProtocolVersion.MINECRAFT_PE_1_19_80.getCodec();
        var serverCodec = ProtocolVersion.MINECRAFT_PE_1_26_70.getCodec();
        var warnings = new ArrayList<String>();
        var session = new TranslationSession(clientCodec, serverCodec,
                Versions.steps(582, 2259).orElseThrow(), warnings::add);
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        sendClient(session, start).forEach(BedrockPacketWrapper::release);

        var serverStone = new SimpleItemDefinition("minecraft:stone", 99, ItemVersion.LEGACY, false, NbtMap.EMPTY);
        var newerComponentItem = new SimpleItemDefinition(
                "minecraft:new_component_item", 100, ItemVersion.DATA_DRIVEN, true, NbtMap.EMPTY);
        var itemComponents = new ItemComponentPacket();
        itemComponents.getItems().add(serverStone);
        var serverPlanks = new SimpleItemDefinition("minecraft:mangrove_planks", 101,
                ItemVersion.LEGACY, false, NbtMap.EMPTY);
        itemComponents.getItems().add(serverPlanks);
        itemComponents.getItems().add(newerComponentItem);
        var definitions = sendClient(session, itemComponents);
        require(definitions.size() == 2, "StartGame + ItemComponent не пройшли зіставлення runtime ID");
        var decodedStart = (StartGamePacket) decodeClient(clientCodec, definitions.get(0));
        require(decodedStart.getItemDefinitions().size() == 2
                        && decodedStart.getItemDefinitions().stream().anyMatch(item ->
                        "minecraft:stone".equals(item.getIdentifier()) && item.getRuntimeId() == 1),
                "minecraft:stone не отримав runtime ID протоколу 582");
        definitions.forEach(BedrockPacketWrapper::release);

        var content = new InventoryContentPacket();
        content.setContainerId(org.cloudburstmc.protocol.bedrock.data.inventory.ContainerId.INVENTORY);
        content.getContents().add(ItemData.builder().definition(serverStone).count(1).build());
        var inventory = sendClient(session, content);
        require(inventory.size() == 1, "InventoryContent зник після зіставлення runtime ID");
        var decodedInventory = (InventoryContentPacket) decodeClient(clientCodec, inventory.get(0));
        require(decodedInventory.getContents().get(0).getDefinition().getRuntimeId() == 1,
                "інвентар не зіставив runtime ID за identifier");
        inventory.forEach(BedrockPacketWrapper::release);

        var recipeItem = ItemData.builder().definition(serverStone).count(1).build();
        var recipe = new CraftingDataPacket();
        recipe.getShapedData().add(ShapedRecipeData.of(CraftingDataType.SHAPED, "runtime_id_test", 1, 1,
                List.of(new ItemDescriptorWithCount(
                        new DefaultDescriptor(serverStone, 0, "minecraft:stone"), 1)),
                List.of(recipeItem), UUID.randomUUID(), "crafting_table", 0, 1, false,
                RecipeUnlockingRequirement.INVALID));
        var recipeOut = sendClient(session, recipe);
        require(recipeOut.size() == 1, "CraftingData зник під час зіставлення runtime ID");
        var decodedRecipe = (CraftingDataPacket) decodeClient(clientCodec, recipeOut.get(0));
        var decodedShaped = (ShapedRecipeData) decodedRecipe.getCraftingData().get(0);
        var decodedIngredient = (DefaultDescriptor) decodedShaped.getIngredients().get(0).getDescriptor();
        require(decodedIngredient.getItemId().getRuntimeId() == 1,
                "інгредієнт рецепта зберіг серверний runtime ID замість клієнтського");
        recipeOut.forEach(BedrockPacketWrapper::release);

        Integer clientPlankId = io.github.chernegasergiy.versionbridge.content.KnownItems.load(582)
                .runtimeId("minecraft:mangrove_planks");
        require(clientPlankId != null, "немає runtime ID mangrove planks для 1.19.80");
        var clientPlanks = new SimpleItemDefinition("minecraft:mangrove_planks", clientPlankId,
                ItemVersion.LEGACY, false, NbtMap.EMPTY);
        var itemRequest = new ItemStackRequestPacket();
        itemRequest.getRequests().add(new org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.ItemStackRequest(
                -9, new org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.ItemStackRequestAction[]{
                        new org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request.action.CraftResultsDeprecatedAction(
                                new ItemData[]{ItemData.builder().definition(clientPlanks).count(1).build()}, 1)
                }, new String[0]));
        var requestOut = session.serverbound(
                BedrockPacketWrapper.create(0, 0, 0, itemRequest, null), ByteBufAllocator.DEFAULT);
        require(requestOut.size() == 1, "ItemStackRequest з crafted result відкинуто");
        require(warnings.isEmpty(), "ItemStackRequest має попередження серіалізації: " + warnings);
        requestOut.forEach(BedrockPacketWrapper::release);
    }

    static void startupRegistries() {
        var clientCodec = ProtocolVersion.MINECRAFT_PE_1_19_80.getCodec();
        var serverCodec = ProtocolVersion.MINECRAFT_PE_1_26_70.getCodec();
        var session = new TranslationSession(clientCodec, serverCodec,
                Versions.steps(582, 2259).orElseThrow(), ignored -> {});
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        start.getBlockProperties().add(new org.cloudburstmc.protocol.bedrock.data.BlockPropertyData(
                "minecraft:calcite", NbtMap.EMPTY));
        start.getBlockProperties().add(new org.cloudburstmc.protocol.bedrock.data.BlockPropertyData(
                "minecraft:black_concrete_double_slab", NbtMap.EMPTY));
        require(sendClient(session, start).isEmpty(), "StartGame не очікує item definitions");
        var released = sendClient(session, new ItemComponentPacket());
        require(released.size() == 2, "StartGame не вийшов після ItemComponent");
        var decodedStart = (StartGamePacket) decodeClient(clientCodec, released.get(0));
        require(decodedStart.getBlockProperties().stream().map(p -> p.getName()).toList()
                        .equals(List.of("minecraft:calcite")),
                "StartGame містить blockProperties, яких немає в 1.19.80");
        released.forEach(BedrockPacketWrapper::release);

        var entities = new AvailableEntityIdentifiersPacket();
        Integer pigRuntimeId = io.github.chernegasergiy.versionbridge.content.KnownEntityRuntimeIds.load(582)
                .runtimeId("minecraft:pig");
        require(pigRuntimeId != null, "немає runtime ID свині для 1.19.80");
        var knownEntity = NbtMap.builder().putString("id", "minecraft:pig").putInt("rid", 999).build();
        var newEntity = NbtMap.builder().putString("id", "minecraft:copper_golem").build();
        entities.setIdentifiers(NbtMap.builder()
                .putList("idlist", org.cloudburstmc.nbt.NbtType.COMPOUND, List.of(knownEntity, newEntity)).build());
        var entityOut = sendClient(session, entities);
        require(entityOut.size() == 1, "AvailableEntityIdentifiers відкинуто");
        var decodedEntities = (AvailableEntityIdentifiersPacket) decodeClient(clientCodec, entityOut.get(0));
        var idList = decodedEntities.getIdentifiers().getList("idlist", org.cloudburstmc.nbt.NbtType.COMPOUND);
        require(idList.size() == 1 && "minecraft:pig".equals(idList.get(0).getString("id")),
                "реєстр сутностей не відфільтровано для 1.19.80");
        require(idList.get(0).getInt("rid") == pigRuntimeId,
                "entity runtime ID не зіставлено для 1.19.80");
        entityOut.forEach(BedrockPacketWrapper::release);

        var biome = new org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitionData(
                1, 0.5f, 0.5f, 0.1f, 0.2f, 0.3f, java.awt.Color.BLUE, true, List.of(), null);
        var biomes = new BiomeDefinitionListPacket();
        biomes.setBiomes(new org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions(
                Map.of("minecraft:plains", biome, "minecraft:cherry_grove", biome)));
        var biomeOut = sendClient(session, biomes);
        require(biomeOut.size() == 1, "BiomeDefinitionList відкинуто");
        var decodedBiomes = (BiomeDefinitionListPacket) decodeClient(clientCodec, biomeOut.get(0));
        require(decodedBiomes.getDefinitions().containsKey("minecraft:plains")
                        && !decodedBiomes.getDefinitions().containsKey("minecraft:cherry_grove"),
                "реєстр біомів не відфільтровано для 1.19.80");
        biomeOut.forEach(BedrockPacketWrapper::release);
    }

    static void packets(ProtocolVersion version) {
        int protocol = version.getProtocol();
        BedrockCodec clientCodec = version.getCodec();
        BedrockCodec serverCodec = ProtocolVersion.MINECRAFT_PE_1_26_70.getCodec();
        var warnings = new ArrayList<String>();
        var session = new TranslationSession(clientCodec, serverCodec,
                Versions.steps(protocol, 2259).orElseThrow(), warnings::add);

        // StartGame + ItemComponent
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        var stoneDef = new SimpleItemDefinition("minecraft:stone", 1, ItemVersion.LEGACY, false, NbtMap.EMPTY);
        var items = new ItemComponentPacket();
        items.getItems().add(stoneDef);
        if (protocol <= 766) {
            require(sendClient(session, start).isEmpty(), "StartGame має чекати ItemComponent");
            var released = sendClient(session, items);
            require(released.size() == 2, "StartGame + ItemComponent мають вийти разом");
            released.forEach(p -> decodeClient(clientCodec, p));
            released.forEach(BedrockPacketWrapper::release);
        } else {
            var sOut = sendClient(session, start);
            require(sOut.size() == 1, "StartGame має виходити одразу");
            sOut.forEach(p -> decodeClient(clientCodec, p));
            sOut.forEach(BedrockPacketWrapper::release);
            var iOut = sendClient(session, items);
            require(iOut.size() == 1, "ItemComponent має виходити одразу");
            iOut.forEach(p -> decodeClient(clientCodec, p));
            iOut.forEach(BedrockPacketWrapper::release);
        }

        // Metadata introduced in 1.21.20 (712) must not break older client codecs.
        var metadata = new SetEntityDataPacket();
        metadata.setRuntimeEntityId(42);
        metadata.getMetadata().put(EntityDataTypes.VISIBLE_MOB_EFFECTS, 0L);
        metadata.getMetadata().setFlag(org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag.BABY, true);
        metadata.getMetadata().setFlag(org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag.NAMEPLATE_DEPTH_TESTED, true);
        var metadataOut = sendClient(session, metadata);
        require(metadataOut.size() == 1, "SetEntityData відкинуто: " + warnings);
        var decodedMetadata = (SetEntityDataPacket) decodeClient(clientCodec, metadataOut.get(0));
        metadataOut.forEach(BedrockPacketWrapper::release);
        require(decodedMetadata.getMetadata().containsKey(EntityDataTypes.VISIBLE_MOB_EFFECTS) == (protocol >= 712),
                "VISIBLE_MOB_EFFECTS некоректно перекладено для протоколу " + protocol);
        require(decodedMetadata.getMetadata().getFlag(org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag.BABY),
                "EntityFlag.BABY втрачено для протоколу " + protocol);
        require(!decodedMetadata.getMetadata().getFlag(org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag.NAMEPLATE_DEPTH_TESTED),
                "невідомий EntityFlag.NAMEPLATE_DEPTH_TESTED залишився для протоколу " + protocol);

        // Wire ID 2 maps to both VARIANT and BLOCK; villager_v2 profession must survive translation.
        var villager = new AddEntityPacket();
        villager.setUniqueEntityId(43);
        villager.setRuntimeEntityId(43);
        villager.setIdentifier("minecraft:villager_v2");
        villager.setPosition(Vector3f.ZERO);
        villager.setMotion(Vector3f.ZERO);
        villager.setRotation(Vector2f.ZERO);
        villager.setHeadRotation(0f);
        villager.setBodyRotation(0f);
        villager.getMetadata().put(EntityDataTypes.VARIANT, 5);
        villager.getMetadata().put(EntityDataTypes.MARK_VARIANT, 1);
        var villagerOut = sendClient(session, villager);
        require(villagerOut.size() == 1, "AddEntity villager_v2 відкинуто для протоколу " + protocol + ": " + warnings);
        var decodedVillager = (AddEntityPacket) decodeClient(clientCodec, villagerOut.get(0));
        villagerOut.forEach(BedrockPacketWrapper::release);
        require(Integer.valueOf(5).equals(decodedVillager.getMetadata().get(EntityDataTypes.VARIANT)),
                "villager_v2 VARIANT зіпсовано для протоколу " + protocol + ": " + decodedVillager.getMetadata().get(EntityDataTypes.VARIANT));
        require(Integer.valueOf(1).equals(decodedVillager.getMetadata().get(EntityDataTypes.MARK_VARIANT)),
                "villager_v2 MARK_VARIANT втрачено для протоколу " + protocol);

        var villagerUpdate = new SetEntityDataPacket();
        villagerUpdate.setRuntimeEntityId(43);
        villagerUpdate.getMetadata().put(EntityDataTypes.VARIANT, 1);
        var villagerUpdateOut = sendClient(session, villagerUpdate);
        require(villagerUpdateOut.size() == 1, "SetEntityData villager_v2 відкинуто для протоколу " + protocol + ": " + warnings);
        var decodedVillagerUpdate = (SetEntityDataPacket) decodeClient(clientCodec, villagerUpdateOut.get(0));
        villagerUpdateOut.forEach(BedrockPacketWrapper::release);
        require(Integer.valueOf(1).equals(decodedVillagerUpdate.getMetadata().get(EntityDataTypes.VARIANT)),
                "villager_v2 SetEntityData VARIANT зіпсовано для протоколу " + protocol + ": " + decodedVillagerUpdate.getMetadata().get(EntityDataTypes.VARIANT));

        var falling = new AddEntityPacket();
        falling.setUniqueEntityId(44);
        falling.setRuntimeEntityId(44);
        falling.setIdentifier("minecraft:falling_block");
        falling.setPosition(Vector3f.ZERO);
        falling.setMotion(Vector3f.ZERO);
        falling.setRotation(Vector2f.ZERO);
        falling.setHeadRotation(0f);
        falling.setBodyRotation(0f);
        falling.getMetadata().put(EntityDataTypes.VARIANT, 123456);
        var fallingOut = sendClient(session, falling);
        require(fallingOut.size() == 1, "AddEntity falling_block відкинуто для протоколу " + protocol + ": " + warnings);
        var decodedFalling = (AddEntityPacket) decodeClient(clientCodec, fallingOut.get(0));
        fallingOut.forEach(BedrockPacketWrapper::release);
        int expectedFalling = BlockMapping.forProtocol(protocol).toClient(123456);
        require(Integer.valueOf(expectedFalling).equals(decodedFalling.getMetadata().get(EntityDataTypes.VARIANT)),
                "falling_block VARIANT некоректний для протоколу " + protocol + ": " + decodedFalling.getMetadata().get(EntityDataTypes.VARIANT));

        // PlayerList
        var list = new PlayerListPacket();
        var entry = new PlayerListPacket.Entry(UUID.randomUUID());
        entry.setAction(PlayerListPacket.Action.REMOVE);
        list.getEntries().add(entry);
        checkClientRoundTrip(session, clientCodec, list, "PlayerList");

        // SetScore
        var score = new SetScorePacket();
        score.getInfos().add(new ScoreInfo(1, "kills", 5, "Player"));
        checkClientRoundTrip(session, clientCodec, score, "SetScore");

        // BiomeDefinitionList
        var biomes = new BiomeDefinitionListPacket();
        biomes.setBiomes(new org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitions(new HashMap<>()));
        checkClientRoundTrip(session, clientCodec, biomes, "BiomeDefinitionList");

        // TextPacket
        var text = new TextPacket();
        text.setType(TextPacket.Type.RAW);
        text.setSourceName("");
        text.setMessage("hello");
        text.setXuid("");
        text.setPlatformChatId("");
        checkClientRoundTrip(session, clientCodec, text, "TextPacket");

        // CraftingDataPacket (v2259 split lists -> decoded cleanly on client with recipes intact)
        var stoneItem = ItemData.builder().definition(stoneDef).count(1)
                .blockDefinition(new SimpleBlockDefinition("minecraft:stone", AIR_HASH, NbtMap.EMPTY)).build();
        var crafting = new CraftingDataPacket();
        crafting.getShapedData().add(ShapedRecipeData.of(
                CraftingDataType.SHAPED, "test_shaped", 1, 1,
                List.of(new ItemDescriptorWithCount(new DefaultDescriptor(stoneDef, 0, "minecraft:stone"), 1)),
                List.of(stoneItem), UUID.randomUUID(), "crafting_table", 1, 1, false,
                RecipeUnlockingRequirement.INVALID));
        crafting.getShapelessData().add(ShapelessRecipeData.of(
                CraftingDataType.SHAPELESS, "test_shapeless",
                List.of(new ItemDescriptorWithCount(new DefaultDescriptor(stoneDef, 0, "minecraft:stone"), 1)),
                List.of(stoneItem), UUID.randomUUID(), "crafting_table", 1, 2,
                RecipeUnlockingRequirement.INVALID));
        var craftOut = sendClient(session, crafting);
        require(craftOut.size() == 1, "CraftingData відкинуто: " + warnings);
        var decodedCraft = (CraftingDataPacket) decodeClient(clientCodec, craftOut.get(0));
        craftOut.forEach(BedrockPacketWrapper::release);
        int recipeCount = protocol < 2168
                ? decodedCraft.getCraftingData().size()
                : decodedCraft.getShapedData().size() + decodedCraft.getShapelessData().size();
        require(recipeCount == 2, "CraftingData рецепти втрачено: " + recipeCount);

        // CreativeContentPacket (group + item)
        var creative = new CreativeContentPacket();
        creative.getGroups().add(new CreativeItemGroup(CreativeItemCategory.CONSTRUCTION, "blocks", stoneItem));
        creative.getContents().add(new CreativeItemData(stoneItem, 1, 0));
        checkClientRoundTrip(session, clientCodec, creative, "CreativeContent");

        // AddPlayerPacket (especially critical for 1001 / 1.26.31.1!)
        var player = new AddPlayerPacket();
        player.setUuid(UUID.randomUUID());
        player.setUsername("VitalikBee11");
        player.setUniqueEntityId(42);
        player.setRuntimeEntityId(42);
        player.setPlatformChatId("");
        player.setPosition(Vector3f.ZERO);
        player.setMotion(Vector3f.ZERO);
        player.setRotation(Vector3f.ZERO);
        player.setHand(stoneItem);
        player.setGameType(GameType.SURVIVAL);
        player.setDeviceId("");
        player.setBuildPlatform(org.cloudburstmc.protocol.bedrock.data.BuildPlatform.values()[0]);
        player.setAbilityLayers(new ArrayList<>());
        var ability = new AbilityLayer();
        ability.setLayerType(AbilityLayer.Type.BASE);
        player.getAbilityLayers().add(ability);
        checkClientRoundTrip(session, clientCodec, player, "AddPlayer");

        // LevelEventPacket (PARTICLE_DESTROY_BLOCK)
        var levelEvent = new LevelEventPacket();
        levelEvent.setType(LevelEvent.PARTICLE_DESTROY_BLOCK);
        levelEvent.setPosition(Vector3f.ZERO);
        levelEvent.setData(OAK_STAIRS_OUTER_LEFT);
        var leOut = sendClient(session, levelEvent);
        require(leOut.size() == 1, "LevelEvent відкинуто");
        var decodedLe = (LevelEventPacket) decodeClient(clientCodec, leOut.get(0));
        leOut.forEach(BedrockPacketWrapper::release);
        require(decodedLe.getData() == BlockMapping.forProtocol(protocol).toClient(OAK_STAIRS_OUTER_LEFT),
                "LevelEvent blockId не перекладено");

        // LevelSoundEventPacket (PLACE)
        var sound = new LevelSoundEventPacket();
        sound.setSound(SoundEvent.PLACE);
        sound.setPosition(Vector3f.ZERO);
        sound.setExtraData(OAK_STAIRS_OUTER_LEFT);
        sound.setIdentifier(":");
        var sOut = sendClient(session, sound);
        require(sOut.size() == 1, "LevelSoundEvent відкинуто");
        var decodedSound = (LevelSoundEventPacket) decodeClient(clientCodec, sOut.get(0));
        sOut.forEach(BedrockPacketWrapper::release);
        require(decodedSound.getExtraData() == BlockMapping.forProtocol(protocol).toClient(OAK_STAIRS_OUTER_LEFT),
                "LevelSoundEvent extraData не перекладено");

        // PlayerAuthInputPacket (serverbound)
        var input = new PlayerAuthInputPacket();
        input.setRotation(Vector3f.ZERO);
        input.setPosition(Vector3f.ZERO);
        input.setMotion(Vector2f.ZERO);
        input.setDelta(Vector3f.ZERO);
        input.setInputMode(InputMode.MOUSE);
        input.setPlayMode(ClientPlayMode.NORMAL);
        input.setInputInteractionModel(InputInteractionModel.CROSSHAIR);
        input.setAnalogMoveVector(Vector2f.ZERO);
        input.setInteractRotation(Vector2f.ZERO);
        input.setCameraOrientation(Vector3f.ZERO);
        input.setRawMoveVector(Vector2f.ZERO);
        var inOut = session.serverbound(BedrockPacketWrapper.create(0, 0, 0, input, null), ByteBufAllocator.DEFAULT);
        require(inOut.size() == 1, "PlayerAuthInput відкинуто");
        inOut.forEach(BedrockPacketWrapper::release);

        require(warnings.isEmpty(), "Неочікувані попередження: " + warnings);
    }

    static void contentAndEntityEnhancements() {
        var clientCodec = ProtocolVersion.MINECRAFT_PE_1_19_0.getCodec();
        var serverCodec = ProtocolVersion.MINECRAFT_PE_1_26_70.getCodec();
        var warnings = new ArrayList<String>();
        var session = new TranslationSession(clientCodec, serverCodec,
                Versions.steps(527, 2259).orElseThrow(), warnings::add);

        // Initialize registries (1.19.0 = 527)
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        sendClient(session, start).forEach(BedrockPacketWrapper::release);

        var serverStone = new SimpleItemDefinition("minecraft:stone", 99, ItemVersion.LEGACY, false, NbtMap.EMPTY);
        var serverUnknown = new SimpleItemDefinition("minecraft:copper_golem_spawn_egg", 100, ItemVersion.LEGACY, false, NbtMap.EMPTY);
        var itemComponents = new ItemComponentPacket();
        itemComponents.getItems().add(serverStone);
        itemComponents.getItems().add(serverUnknown);
        sendClient(session, itemComponents).forEach(BedrockPacketWrapper::release);

        // PotionMixData, ContainerMixData, and MaterialReducer remapping
        var crafting = new CraftingDataPacket();
        crafting.getPotionMixData().add(new org.cloudburstmc.protocol.bedrock.data.inventory.crafting.PotionMixData(
                99, 0, 99, 0, 99, 0));
        crafting.getPotionMixData().add(new org.cloudburstmc.protocol.bedrock.data.inventory.crafting.PotionMixData(
                99, 0, 100, 0, 99, 0)); // unknown reagent -> dropped
        crafting.getContainerMixData().add(new org.cloudburstmc.protocol.bedrock.data.inventory.crafting.ContainerMixData(
                99, 99, 99));
        crafting.getContainerMixData().add(new org.cloudburstmc.protocol.bedrock.data.inventory.crafting.ContainerMixData(
                99, 100, 99)); // unknown reagent -> dropped
        var counts = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition>();
        counts.put(serverStone, 2);
        crafting.getMaterialReducers().add(new org.cloudburstmc.protocol.bedrock.data.inventory.crafting.MaterialReducer(
                (99 << 16) | 3, counts));
        var craftOut = sendClient(session, crafting);
        require(craftOut.size() == 1, "CraftingData with mixes dropped");
        var decodedCraft = (CraftingDataPacket) decodeClient(clientCodec, craftOut.get(0));
        craftOut.forEach(BedrockPacketWrapper::release);
        require(decodedCraft.getPotionMixData().size() == 1
                        && decodedCraft.getPotionMixData().get(0).getInputId() == 1,
                "PotionMixData not remapped/filtered");
        require(decodedCraft.getContainerMixData().size() == 1
                        && decodedCraft.getContainerMixData().get(0).getOutputId() == 1,
                "ContainerMixData not remapped/filtered");
        require(decodedCraft.getMaterialReducers().size() == 1
                        && decodedCraft.getMaterialReducers().get(0).getInputId() == ((1 << 16) | 3),
                "MaterialReducer not remapped");

        // UpdateTradePacket filters offers with unknown items
        var validOffer = NbtMap.builder()
                .putCompound("buyA", NbtMap.builder().putString("Name", "minecraft:stone").build())
                .putCompound("sell", NbtMap.builder().putString("Name", "minecraft:stone").build())
                .build();
        var invalidOffer = NbtMap.builder()
                .putCompound("buyA", NbtMap.builder().putString("Name", "minecraft:copper_golem_spawn_egg").build())
                .putCompound("sell", NbtMap.builder().putString("Name", "minecraft:stone").build())
                .build();
        var trade = new UpdateTradePacket();
        trade.setContainerType(org.cloudburstmc.protocol.bedrock.data.inventory.ContainerType.TRADE);
        trade.setDisplayName("Villager");
        trade.setOffers(NbtMap.builder()
                .putList("Recipes", org.cloudburstmc.nbt.NbtType.COMPOUND, List.of(validOffer, invalidOffer)).build());
        var tradeOut = sendClient(session, trade);
        require(tradeOut.size() == 1, "UpdateTradePacket dropped");
        var decodedTrade = (UpdateTradePacket) decodeClient(clientCodec, tradeOut.get(0));
        tradeOut.forEach(BedrockPacketWrapper::release);
        require(decodedTrade.getOffers().getList("Recipes", org.cloudburstmc.nbt.NbtType.COMPOUND).size() == 1,
                "UpdateTradePacket did not filter unknown item offer");

        // Legacy Sign BlockEntityDataPacket conversion for < 1.20.0 (589)
        var sign = new BlockEntityDataPacket();
        sign.setBlockPosition(org.cloudburstmc.math.vector.Vector3i.ZERO);
        sign.setData(NbtMap.builder()
                .putString("id", "Sign")
                .putCompound("FrontText", NbtMap.builder()
                        .putString("Text", "Hello 1.19")
                        .putInt("SignTextColor", -1)
                        .putBoolean("IgnoreLighting", true)
                        .build())
                .build());
        var signOut = sendClient(session, sign);
        require(signOut.size() == 1, "BlockEntityDataPacket dropped");
        var decodedSign = (BlockEntityDataPacket) decodeClient(clientCodec, signOut.get(0));
        signOut.forEach(BedrockPacketWrapper::release);
        require("Hello 1.19".equals(decodedSign.getData().getString("Text"))
                        && decodedSign.getData().getInt("SignTextColor") == -1
                        && decodedSign.getData().getBoolean("IgnoreLighting"),
                "legacy sign FrontText not converted for 1.19.0");

        // V527ToV534 copies full player abilities
        var abilities = new UpdateAbilitiesPacket();
        abilities.setUniqueEntityId(10);
        abilities.setPlayerPermission(PlayerPermission.MEMBER);
        abilities.setCommandPermission(org.cloudburstmc.protocol.bedrock.data.command.CommandPermission.ANY);
        var layer = new AbilityLayer();
        layer.setLayerType(AbilityLayer.Type.BASE);
        layer.getAbilityValues().addAll(List.of(
                Ability.BUILD, Ability.MINE, Ability.OPEN_CONTAINERS,
                Ability.OPERATOR_COMMANDS, Ability.MAY_FLY));
        abilities.getAbilityLayers().add(layer);
        var abOut = sendClient(session, abilities);
        require(abOut.size() == 1, "UpdateAbilitiesPacket dropped");
        var decodedSettings = (AdventureSettingsPacket) decodeClient(clientCodec, abOut.get(0));
        abOut.forEach(BedrockPacketWrapper::release);
        require(decodedSettings.getSettings().containsAll(List.of(
                        AdventureSetting.BUILD, AdventureSetting.MINE, AdventureSetting.OPEN_CONTAINERS,
                        AdventureSetting.OPERATOR, AdventureSetting.MAY_FLY)),
                "V527ToV534 missing expected AdventureSetting flags");

        // Hidden entity tracking drops follow-up packets and clears on RemoveEntityPacket
        var unknownEntity = new AddEntityPacket();
        unknownEntity.setUniqueEntityId(500);
        unknownEntity.setRuntimeEntityId(501);
        unknownEntity.setIdentifier("minecraft:copper_golem");
        unknownEntity.setPosition(Vector3f.ZERO);
        unknownEntity.setMotion(Vector3f.ZERO);
        unknownEntity.setRotation(Vector2f.ZERO);
        require(sendClient(session, unknownEntity).isEmpty(), "unknown AddEntity was not dropped");

        var moveAbs = new MoveEntityAbsolutePacket();
        moveAbs.setRuntimeEntityId(501);
        moveAbs.setPosition(Vector3f.ZERO);
        moveAbs.setRotation(Vector3f.ZERO);
        require(sendClient(session, moveAbs).isEmpty(), "hidden entity MoveEntityAbsolute not dropped");

        var moveDelta = new MoveEntityDeltaPacket();
        moveDelta.setRuntimeEntityId(501);
        require(sendClient(session, moveDelta).isEmpty(), "hidden entity MoveEntityDelta not dropped");

        var motion = new SetEntityMotionPacket();
        motion.setRuntimeEntityId(501);
        motion.setMotion(Vector3f.ZERO);
        require(sendClient(session, motion).isEmpty(), "hidden entity SetEntityMotion not dropped");

        var event = new EntityEventPacket();
        event.setRuntimeEntityId(501);
        event.setType(org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType.HURT);
        require(sendClient(session, event).isEmpty(), "hidden entity EntityEvent not dropped");

        var data = new SetEntityDataPacket();
        data.setRuntimeEntityId(501);
        require(sendClient(session, data).isEmpty(), "hidden entity SetEntityData not dropped");

        var remove = new RemoveEntityPacket();
        remove.setUniqueEntityId(500);
        require(sendClient(session, remove).isEmpty(), "hidden entity RemoveEntity not dropped");

        // After removal, reusing the runtime ID must not remain suppressed.
        var afterRemove = new SetEntityDataPacket();
        afterRemove.setRuntimeEntityId(501);
        var afterOut = sendClient(session, afterRemove);
        require(afterOut.size() == 1, "runtime ID remained hidden after RemoveEntity");
        afterOut.forEach(BedrockPacketWrapper::release);

        // AvailableCommandsPacket replaces unsupported CommandParam types with STRING
        var cmdParam = new org.cloudburstmc.protocol.bedrock.data.command.CommandParamData();
        cmdParam.setName("marker");
        cmdParam.setType(org.cloudburstmc.protocol.bedrock.data.command.CommandParam.CLOCK_TIME_MARKER_NAME);
        var cmd = new org.cloudburstmc.protocol.bedrock.data.command.CommandData(
                "testcmd", "desc", java.util.Set.of(),
                org.cloudburstmc.protocol.bedrock.data.command.CommandPermission.ANY,
                null, List.of(),
                new org.cloudburstmc.protocol.bedrock.data.command.CommandOverloadData[]{
                        new org.cloudburstmc.protocol.bedrock.data.command.CommandOverloadData(
                                false,
                                new org.cloudburstmc.protocol.bedrock.data.command.CommandParamData[]{cmdParam})
                });
        var commands = new AvailableCommandsPacket();
        commands.getCommands().add(cmd);
        var cmdOut = sendClient(session, commands);
        require(cmdOut.size() == 1, "AvailableCommandsPacket with new CommandParam dropped");
        var decodedCmds = (AvailableCommandsPacket) decodeClient(clientCodec, cmdOut.get(0));
        cmdOut.forEach(BedrockPacketWrapper::release);
        require(decodedCmds.getCommands().get(0).getOverloads()[0].getOverloads()[0].getType()
                        == org.cloudburstmc.protocol.bedrock.data.command.CommandParam.STRING,
                "unsupported CommandParam was not replaced with STRING");

        require(warnings.isEmpty(), "Unexpected warnings: " + warnings);
    }

    static void codecLevelAndFallbackTests() {
        var clientCodec = ProtocolVersion.MINECRAFT_PE_1_19_80.getCodec();
        var serverCodec = ProtocolVersion.MINECRAFT_PE_1_26_70.getCodec();
        var warnings = new ArrayList<String>();
        var session = new TranslationSession(clientCodec, serverCodec,
                Versions.steps(582, 2259).orElseThrow(), warnings::add);
        var start = fill(new StartGamePacket());
        start.setBlockNetworkIdsHashed(true);
        sendClient(session, start).forEach(BedrockPacketWrapper::release);
        var serverStone = new SimpleItemDefinition("minecraft:stone", 99, ItemVersion.LEGACY, false, NbtMap.EMPTY);
        var items = new ItemComponentPacket();
        items.getItems().add(serverStone);
        sendClient(session, items).forEach(BedrockPacketWrapper::release);

        var mapping = BlockMapping.forProtocol(582);

        // UpdateBlockPacket remapped purely via read-time TranslatedBlockDefinition
        var update = new UpdateBlockPacket();
        update.setBlockPosition(org.cloudburstmc.math.vector.Vector3i.from(1, 64, 2));
        update.setDefinition(new SimpleBlockDefinition("unknown", OAK_STAIRS_OUTER_LEFT, NbtMap.EMPTY));
        update.setDataLayer(0);
        var updateOut = sendClient(session, update);
        require(updateOut.size() == 1, "UpdateBlockPacket dropped");
        var decodedUpdate = (UpdateBlockPacket) decodeClient(clientCodec, updateOut.get(0));
        updateOut.forEach(BedrockPacketWrapper::release);
        require(decodedUpdate.getDefinition().getRuntimeId() == mapping.toClient(OAK_STAIRS_OUTER_LEFT),
                "UpdateBlockPacket was not remapped by read-time block registry");

        // UpdateSubChunkBlocksPacket remapped purely via read-time TranslatedBlockDefinition
        var subUpdate = new UpdateSubChunkBlocksPacket();
        subUpdate.setPosition(org.cloudburstmc.math.vector.Vector3i.from(0, 4, 0));
        subUpdate.getStandardBlocks().add(new BlockChangeEntry(
                org.cloudburstmc.math.vector.Vector3i.from(1, 64, 2),
                new SimpleBlockDefinition("unknown", OAK_STAIRS_OUTER_LEFT, NbtMap.EMPTY),
                0, 0, BlockChangeEntry.MessageType.NONE));
        var subOut = sendClient(session, subUpdate);
        require(subOut.size() == 1, "UpdateSubChunkBlocksPacket dropped");
        var decodedSub = (UpdateSubChunkBlocksPacket) decodeClient(clientCodec, subOut.get(0));
        subOut.forEach(BedrockPacketWrapper::release);
        require(decodedSub.getStandardBlocks().get(0).getDefinition().getRuntimeId()
                        == mapping.toClient(OAK_STAIRS_OUTER_LEFT),
                "UpdateSubChunkBlocksPacket was not remapped by read-time block registry");

        // MobEquipmentPacket remapped purely via TranslatingCodecHelper
        var equip = new MobEquipmentPacket();
        equip.setRuntimeEntityId(1);
        equip.setItem(ItemData.builder().definition(serverStone).count(1)
                .blockDefinition(new SimpleBlockDefinition("unknown", OAK_STAIRS_NONE, NbtMap.EMPTY)).build());
        var equipOut = sendClient(session, equip);
        require(equipOut.size() == 1, "MobEquipmentPacket dropped");
        var decodedEquip = (MobEquipmentPacket) decodeClient(clientCodec, equipOut.get(0));
        equipOut.forEach(BedrockPacketWrapper::release);
        require(decodedEquip.getItem().getDefinition().getRuntimeId() == 1
                        && decodedEquip.getItem().getBlockDefinition().getRuntimeId() == mapping.toClient(OAK_STAIRS_NONE),
                "MobEquipmentPacket was not remapped by TranslatingCodecHelper");

        // InventorySlotPacket remapped purely via TranslatingCodecHelper
        var slot = new InventorySlotPacket();
        slot.setContainerId(org.cloudburstmc.protocol.bedrock.data.inventory.ContainerId.INVENTORY);
        slot.setSlot(0);
        slot.setItem(ItemData.builder().definition(serverStone).count(5)
                .blockDefinition(new SimpleBlockDefinition("unknown", OAK_STAIRS_NONE, NbtMap.EMPTY)).build());
        var slotOut = sendClient(session, slot);
        require(slotOut.size() == 1, "InventorySlotPacket dropped");
        var decodedSlot = (InventorySlotPacket) decodeClient(clientCodec, slotOut.get(0));
        slotOut.forEach(BedrockPacketWrapper::release);
        require(decodedSlot.getItem().getDefinition().getRuntimeId() == 1
                        && decodedSlot.getItem().getBlockDefinition().getRuntimeId() == mapping.toClient(OAK_STAIRS_NONE),
                "InventorySlotPacket was not remapped by TranslatingCodecHelper");

        require(warnings.isEmpty(), "Unexpected warnings in codec-level tests: " + warnings);

        // PacketNormalizer fills the null TextPacket fields a step left behind instead of dropping the packet
        var fallbackWarnings = new ArrayList<String>();
        // Clientbound steps run from last to first, so the nulling step runs before the normalizer.
        var nullingSession = new TranslationSession(clientCodec, serverCodec,
                List.of(new io.github.chernegasergiy.versionbridge.step.PacketNormalizer(),
                        new io.github.chernegasergiy.versionbridge.api.ProtocolStep() {
                    @Override
                    public void clientbound(BedrockPacket packet,
                                            io.github.chernegasergiy.versionbridge.api.TranslationContext context,
                                            java.util.function.Consumer<BedrockPacket> out) {
                        if (packet instanceof TextPacket t) {
                            t.setType(null);
                            t.setSourceName(null);
                            t.setMessage(null);
                            t.setXuid(null);
                            t.setPlatformChatId(null);
                        }
                        out.accept(packet);
                    }
                }), fallbackWarnings::add);
        var validText = new TextPacket();
        validText.setType(TextPacket.Type.RAW);
        validText.setSourceName("");
        validText.setMessage("hello");
        validText.setXuid("");
        validText.setPlatformChatId("");
        var recovered = sendClient(nullingSession, validText);
        require(recovered.size() == 1, "TextPacket with null fields was dropped");
        require(fallbackWarnings.isEmpty(), "Unexpected warnings for a normalized TextPacket: " + fallbackWarnings);
        recovered.forEach(BedrockPacketWrapper::release);
    }

    static void checkClientRoundTrip(TranslationSession session, BedrockCodec clientCodec,
                                     BedrockPacket packet, String name) {
        var out = sendClient(session, packet);
        require(out.size() == 1, name + " відкинуто");
        decodeClient(clientCodec, out.get(0));
        out.forEach(BedrockPacketWrapper::release);
    }

    static BedrockPacket decodeClient(BedrockCodec codec, BedrockPacketWrapper wrapper) {
        var helper = codec.createHelper();
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        var stoneDef = new SimpleItemDefinition("minecraft:stone", 1, ItemVersion.LEGACY, false, NbtMap.EMPTY);
        helper.setItemDefinitions(new org.cloudburstmc.protocol.common.DefinitionRegistry<>() {
            @Override
            public org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition getDefinition(int runtimeId) {
                return runtimeId == 1 ? stoneDef : new SimpleItemDefinition("unknown", runtimeId, false);
            }

            @Override
            public org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition getDefinition(String identifier) {
                return "minecraft:stone".equals(identifier) ? stoneDef : null;
            }

            @Override
            public boolean isRegistered(org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition definition) {
                return true;
            }
        });
        helper.setBlockDefinitions(new org.cloudburstmc.protocol.common.DefinitionRegistry<>() {
            @Override
            public org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition getDefinition(int runtimeId) {
                return new SimpleBlockDefinition("unknown", runtimeId, NbtMap.EMPTY);
            }

            @Override
            public boolean isRegistered(org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition definition) {
                return true;
            }
        });
        var buf = wrapper.getPacketBuffer().retainedSlice();
        VarInts.readUnsignedInt(buf);
        try {
            return codec.tryDecode(helper, buf, wrapper.getPacketId(), PacketRecipient.CLIENT);
        } finally {
            buf.release();
        }
    }

    static List<BedrockPacketWrapper> sendClient(TranslationSession session, BedrockPacket packet) {
        return session.clientbound(BedrockPacketWrapper.create(0, 0, 0, packet, null), ByteBufAllocator.DEFAULT);
    }

    static <T> T fill(T object) {
        try {
            for (var field : object.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                if (field.get(object) != null) continue;
                Class<?> type = field.getType();
                if (type.isEnum()) field.set(object, type.getEnumConstants()[0]);
                else if (type == String.class || type == CharSequence.class) field.set(object, "");
                else if (type == UUID.class) field.set(object, new UUID(0, 0));
                else if (type == Vector3f.class) field.set(object, Vector3f.ZERO);
                else if (type == org.cloudburstmc.math.vector.Vector3i.class) field.set(object, org.cloudburstmc.math.vector.Vector3i.ZERO);
                else if (type == Vector2f.class) field.set(object, Vector2f.ZERO);
                else if (type == NbtMap.class) field.set(object, NbtMap.EMPTY);
                else if (type == org.cloudburstmc.protocol.common.util.OptionalBoolean.class) field.set(object, org.cloudburstmc.protocol.common.util.OptionalBoolean.empty());
                else if (type == OptionalInt.class) field.set(object, OptionalInt.empty());
                else if (type == Optional.class) field.set(object, Optional.empty());
            }
            return object;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static void require(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
