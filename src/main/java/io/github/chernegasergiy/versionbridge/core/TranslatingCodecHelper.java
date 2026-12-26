package io.github.chernegasergiy.versionbridge.core;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount;

/**
 * Dynamic proxy over BedrockCodecHelper that intercepts outer item, ingredient,
 * and entity metadata write calls across all 220+ packet types without manual traversal.
 */
final class TranslatingCodecHelper {
    private static final Set<String> ITEM_WRITERS = Set.of(
            "writeItem",
            "writeNetItem",
            "writeNetworkItemStackDescriptor",
            "writeItemInstance"
    );

    private TranslatingCodecHelper() {
    }

    static BedrockCodecHelper wrap(
            BedrockCodecHelper delegate,
            UnaryOperator<ItemData> itemRemapper,
            UnaryOperator<ItemDescriptorWithCount> ingredientRemapper,
            Consumer<EntityDataMap> entityDataSanitizer
    ) {
        return (BedrockCodecHelper) Proxy.newProxyInstance(
                BedrockCodecHelper.class.getClassLoader(),
                new Class<?>[]{BedrockCodecHelper.class},
                (proxy, method, args) -> {
                    if (args != null && args.length == 2) {
                        String name = method.getName();
                        if (ITEM_WRITERS.contains(name) && args[1] instanceof ItemData item) {
                            ItemData mapped = itemRemapper.apply(item);
                            args[1] = mapped != null ? mapped : ItemData.AIR;
                        } else if ("writeIngredient".equals(name)
                                && args[1] instanceof ItemDescriptorWithCount ingredient) {
                            ItemDescriptorWithCount mapped = ingredientRemapper.apply(ingredient);
                            args[1] = mapped != null ? mapped : ItemDescriptorWithCount.EMPTY;
                        } else if ("writeEntityData".equals(name) && args[1] instanceof EntityDataMap metadata) {
                            entityDataSanitizer.accept(metadata);
                        }
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getTargetException();
                    }
                }
        );
    }
}
