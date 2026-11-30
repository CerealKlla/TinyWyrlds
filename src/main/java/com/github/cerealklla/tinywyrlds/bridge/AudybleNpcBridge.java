package com.github.cerealklla.tinywyrlds.bridge;

import java.util.UUID;

import com.github.cerealklla.audyble.api.Audyble;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.fml.ModList;

/**
 * The one place TinyWyrlds touches Audyble (optional soft dependency, 2026-11-30) -- arena NPCs answer local
 * chat/voice like any other suite NPC. Every caller checks {@link #isLoaded()} first, same isolation convention
 * as every bridge in this suite.
 */
public final class AudybleNpcBridge {

    private AudybleNpcBridge() {
    }

    public static boolean isLoaded() {
        return ModList.get().isLoaded("audyble");
    }

    public static void bind(Entity npc, String name, String personality) {
        Audyble.bindConversationalNpc(npc, name, personality);
    }

    public static boolean isInConversation(UUID playerId) {
        return Audyble.isInConversation(playerId);
    }

    public static void speak(ServerPlayer player, Entity npc, String line) {
        Audyble.speakScriptedLine(player, npc, line);
    }
}
