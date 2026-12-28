package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import io.github.chernegasergiy.versionbridge.content.ItemRenames;
import io.github.chernegasergiy.versionbridge.content.KnownContent;
import io.github.chernegasergiy.versionbridge.content.KnownItems;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;

/** Per-connection item registries of the server and the client, and the naming rules between them. */
final class ItemTable {
    private final Map<String, ItemDefinition> serverItems = new HashMap<>();
    private final Map<Integer, ItemDefinition> serverItemsById = new HashMap<>();
    private final Map<String, ItemDefinition> clientItems = new HashMap<>();
    private final Map<Integer, ItemDefinition> clientItemsById = new HashMap<>();
    // Definitions created here, compared by identity: anything carrying one is already translated.
    private final Set<ItemDefinition> translated = Collections.newSetFromMap(new IdentityHashMap<>());
    private KnownContent items;
    private ItemRenames renames = ItemRenames.NONE;
    private KnownItems itemPalette;

    /** Forgets the previous world and loads the content lists for the client version. */
    void reset(int clientProtocol) {
        items = KnownContent.load("items", clientProtocol);
        renames = ItemRenames.load(clientProtocol);
        itemPalette = KnownItems.load(clientProtocol);
        serverItems.clear();
        serverItemsById.clear();
        clientItems.clear();
        clientItemsById.clear();
        translated.clear();
    }

    /** Whether the content list for the client version is available. */
    boolean hasItemList() {
        return items != null;
    }

    /** True if there is no content list, or the list contains the item. */
    boolean isKnown(String identifier) {
        return items == null || items.contains(identifier);
    }

    ItemRenames renames() {
        return renames;
    }

    ItemDefinition serverItem(String identifier) {
        return serverItems.get(identifier);
    }

    ItemDefinition clientItem(String identifier) {
        return clientItems.get(identifier);
    }

    ItemDefinition clientItem(int runtimeId) {
        return clientItemsById.get(runtimeId);
    }

    boolean isTranslated(ItemDefinition definition) {
        return translated.contains(definition);
    }

    /** Registers the server definitions and returns the ones to send to the client. */
    List<ItemDefinition> install(List<ItemDefinition> definitions, TranslationContext context) {
        installServerItems(definitions, context);
        List<ItemDefinition> target = mapItemDefinitions(definitions);
        context.clientItemDefinitions(clientItems.values().stream().distinct()
                .collect(Collectors.toCollection(ArrayList::new)));
        return target;
    }

    private void installServerItems(List<ItemDefinition> definitions, TranslationContext context) {
        for (ItemDefinition definition : definitions) {
            if (definition.getIdentifier() != null) {
                serverItems.put(definition.getIdentifier(), definition);
                serverItemsById.put(definition.getRuntimeId(), definition);
            }
        }
        context.serverItemDefinitions(new ArrayList<>(serverItems.values()));
    }

    private List<ItemDefinition> mapItemDefinitions(List<ItemDefinition> definitions) {
        List<ItemDefinition> target = new ArrayList<>(definitions.size());
        Map<String, ItemDefinition> byClientName = new HashMap<>();
        for (ItemDefinition definition : definitions) {
            String identifier = definition.getIdentifier();
            if (identifier == null) continue;
            String clientName = identifier;
            if (!isKnown(identifier)) {
                ItemRenames.Alias alias = renames.toClient(identifier);
                if (alias == null) continue;
                clientName = alias.name();
            }
            // Several server items may share one legacy definition (split by meta).
            ItemDefinition mapped = byClientName.get(clientName);
            if (mapped == null) {
                Integer runtimeId = itemPalette == null ? null : itemPalette.runtimeId(clientName);
                if (itemPalette != null && runtimeId == null && !definition.isComponentBased()) continue;
                int id = runtimeId == null ? definition.getRuntimeId() : runtimeId;
                mapped = new SimpleItemDefinition(clientName, id, definition.getVersion(),
                        definition.isComponentBased(), definition.getComponentData());
                byClientName.put(clientName, mapped);
                translated.add(mapped);
                target.add(mapped);
            }
            clientItems.put(identifier, mapped);
            clientItemsById.put(mapped.getRuntimeId(), mapped);
        }
        return target;
    }

    Integer remapItemIdToClient(int serverRuntimeId) {
        ItemDefinition serverDef = serverItemsById.get(serverRuntimeId);
        if (serverDef == null || serverDef.getIdentifier() == null) return null;
        ItemDefinition clientDef = clientItems.get(serverDef.getIdentifier());
        return clientDef == null ? null : clientDef.getRuntimeId();
    }

    int clientMeta(int serverRuntimeId, int meta) {
        ItemDefinition serverDef = serverItemsById.get(serverRuntimeId);
        ItemRenames.Alias alias = serverDef == null ? null : renames.toClient(serverDef.getIdentifier());
        return alias == null ? meta : alias.applyTo(meta);
    }

    String serverName(String clientName, int meta) {
        String split = renames.splitToServer(clientName, meta);
        if (split != null) return split;
        if (serverItems.containsKey(clientName)) return clientName;
        String renamed = renames.renamedToServer(clientName);
        return renamed == null ? clientName : renamed;
    }
}
