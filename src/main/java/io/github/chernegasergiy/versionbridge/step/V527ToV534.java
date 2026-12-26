package io.github.chernegasergiy.versionbridge.step;

import io.github.chernegasergiy.versionbridge.api.ProtocolStep;
import io.github.chernegasergiy.versionbridge.api.TranslationContext;
import java.util.function.Consumer;
import org.cloudburstmc.protocol.bedrock.data.Ability;
import org.cloudburstmc.protocol.bedrock.data.AbilityLayer;
import org.cloudburstmc.protocol.bedrock.data.AdventureSetting;
import org.cloudburstmc.protocol.bedrock.packet.AdventureSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.UpdateAbilitiesPacket;

/** 1.19.0 does not know UpdateAbilities yet: flight permissions are sent in AdventureSettings. */
public final class V527ToV534 implements ProtocolStep {

    @Override
    public void clientbound(BedrockPacket packet, TranslationContext context, Consumer<BedrockPacket> out) {
        if (!(packet instanceof UpdateAbilitiesPacket abilities)) {
            out.accept(packet);
            return;
        }
        AdventureSettingsPacket settings = new AdventureSettingsPacket();
        settings.setUniqueEntityId(abilities.getUniqueEntityId());
        settings.setPlayerPermission(abilities.getPlayerPermission());
        settings.setCommandPermission(abilities.getCommandPermission());
        for (AbilityLayer layer : abilities.getAbilityLayers()) {
            copy(layer, Ability.BUILD, AdventureSetting.BUILD, settings);
            copy(layer, Ability.MINE, AdventureSetting.MINE, settings);
            copy(layer, Ability.DOORS_AND_SWITCHES, AdventureSetting.DOORS_AND_SWITCHES, settings);
            copy(layer, Ability.OPEN_CONTAINERS, AdventureSetting.OPEN_CONTAINERS, settings);
            copy(layer, Ability.ATTACK_PLAYERS, AdventureSetting.ATTACK_PLAYERS, settings);
            copy(layer, Ability.ATTACK_MOBS, AdventureSetting.ATTACK_MOBS, settings);
            copy(layer, Ability.OPERATOR_COMMANDS, AdventureSetting.OPERATOR, settings);
            copy(layer, Ability.TELEPORT, AdventureSetting.TELEPORT, settings);
            copy(layer, Ability.MAY_FLY, AdventureSetting.MAY_FLY, settings);
            copy(layer, Ability.FLYING, AdventureSetting.FLYING, settings);
            copy(layer, Ability.NO_CLIP, AdventureSetting.NO_CLIP, settings);
            copy(layer, Ability.MUTED, AdventureSetting.MUTED, settings);
            copy(layer, Ability.WORLD_BUILDER, AdventureSetting.WORLD_BUILDER, settings);
        }
        out.accept(settings);
    }

    private static void copy(AbilityLayer layer, Ability from, AdventureSetting to, AdventureSettingsPacket settings) {
        if (layer.getAbilityValues().contains(from)) {
            settings.getSettings().add(to);
        }
    }
}
