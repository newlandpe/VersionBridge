package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import java.util.List;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.CraftingDataPacket;

/**
 * 1.26.30 ↔ 1.26.40:
 * - PlayerList і SetScore перейшли з пакетної дії на дію в кожному записі.
 * - CraftingData перейшов зі спільного craftingData на окремі списки рецептів.
 */
public final class V1001ToV2168 implements ProtocolStep {

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (packet instanceof CraftingDataPacket crafting && crafting.getCraftingData().isEmpty()) {
            convertCraftingData(crafting, context.clientProtocol());
        }
        for (BedrockPacket converted : LegacyFormats.convert(packet)) {
            out.accept(converted);
        }
    }

    private static void convertCraftingData(CraftingDataPacket crafting, int clientProtocol) {
        List<org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.RecipeData> out = crafting.getCraftingData();
        out.addAll(crafting.getShapedData());
        out.addAll(crafting.getShapelessData());
        out.addAll(crafting.getMultiData());
        out.addAll(crafting.getShapelessUserData());
        out.addAll(crafting.getShapelessChemistryData());
        out.addAll(crafting.getShapedChemistryData());
        if (clientProtocol >= 567) {
            out.addAll(crafting.getSmithingTransformData());
        }
        if (clientProtocol >= 582) {
            out.addAll(crafting.getSmithingTrimData());
        }
        crafting.getShapedData().clear();
        crafting.getShapelessData().clear();
        crafting.getMultiData().clear();
        crafting.getShapelessUserData().clear();
        crafting.getShapelessChemistryData().clear();
        crafting.getShapedChemistryData().clear();
        crafting.getSmithingTransformData().clear();
        crafting.getSmithingTrimData().clear();
    }
}
