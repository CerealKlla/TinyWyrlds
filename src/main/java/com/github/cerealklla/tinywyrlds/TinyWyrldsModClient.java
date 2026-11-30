package com.github.cerealklla.tinywyrlds;

import com.github.cerealklla.tinywyrlds.registration.ModBlocks;
import com.github.cerealklla.tinywyrlds.registration.ModEntities;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.ExitPortalPingMarkerRenderer;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.WyrldEntranceRenderer;
import com.github.cerealklla.tinywyrlds.wyrldprint.interactive.client.TagPromptScreen;
import com.github.cerealklla.tinywyrlds.wyrldprint.interactive.ClientTagPromptRequests;
import com.github.cerealklla.tinywyrlds.wyrldprint.workbench.ClientWyrldPrintRequests;
import com.github.cerealklla.tinywyrlds.wyrldprint.workbench.WyrldWorkbenchScreen;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;

// This class will not load on dedicated servers. Accessing client side code from here is safe --
// same precedent as every other mod in this suite's own *ModClient (see Blueprynts' CLAUDE.md).
@Mod(value = TinyWyrldsMod.MODID, dist = Dist.CLIENT)
@EventBusSubscriber(modid = TinyWyrldsMod.MODID, value = Dist.CLIENT)
public class TinyWyrldsModClient {

    /** Gold tint for {@code ModBlocks.EXIT_PORTAL} -- "a different color if possible, maybe gold"
     *  (see {@code wyrldprint.entrance.ExitPortalBlock}'s own doc for why multiply-tinting the
     *  real nether_portal texture is the real color-math here, not a true clean gold). */
    private static final int GOLD_TINT = 0xFFD700;

    /** Same look-at hint an exit portal shows ("Right Click to use Portal"), for the Dungeon Entrance
     *  door -- explicit user request, 2026-11-30. Registered with Nuclyus' shared prompt overlay. */
    public TinyWyrldsModClient() {
        com.github.cerealklla.nuclyus.portal.client.BlockPromptRegistry.register(
                state -> state.getBlock() instanceof com.github.cerealklla.tinywyrlds.wyrldprint.entrance.DungeonEntranceBlock,
                net.minecraft.network.chat.Component.translatable("hud.tinywyrlds.dungeon_entrance"));
    }

    @SubscribeEvent
    static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(ModEntities.WYRLD_ENTRANCE.get(), WyrldEntranceRenderer::new);
        event.registerEntityRenderer(ModEntities.EXIT_PORTAL_PING_MARKER.get(), ExitPortalPingMarkerRenderer::new);
        // Arena NPCs (2026-11-30) are real Villager subclasses -- vanilla's own villager renderer, no bespoke model.
        event.registerEntityRenderer(ModEntities.ARENA_NPC.get(), net.minecraft.client.renderer.entity.VillagerRenderer::new);
    }

    @SubscribeEvent
    static void onRegisterBlockTintSources(RegisterColorHandlersEvent.BlockTintSources event) {
        event.register(java.util.List.of(state -> GOLD_TINT), ModBlocks.EXIT_PORTAL.get());
    }

    /** Polls the zero-server-refs bridge for a pending Workbench screen-open request every client
     *  tick -- always replaces the screen, since a Save resends this payload specifically to
     *  refresh an already-open screen's Load list with fresh authoritative state. */
    @SubscribeEvent
    static void onClientTick(ClientTickEvent.Post event) {
        ClientWyrldPrintRequests.takePendingWorkbenchScreen()
                .ifPresent(request -> Minecraft.getInstance().setScreen(new WyrldWorkbenchScreen(request)));
        ClientTagPromptRequests.takePendingPrompt()
                .ifPresent(request -> Minecraft.getInstance().setScreen(new TagPromptScreen(request.pos(), request.currentTag())));
    }
}
