package com.github.cerealklla.tinywyrlds.instance;

import java.util.Set;

import com.github.cerealklla.tinywyrlds.TinyWyrldsMod;
import com.github.cerealklla.tinywyrlds.registration.ModAttachments;
import com.github.cerealklla.tinywyrlds.space.FreeRect;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceData;
import com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintArea;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/**
 * Login safety check -- explicit user request, 2026-11-30 ("I would like the on-login safety check added
 * too"), designed with Arenas' {@code resetonleave} (see design-document.md): Wyrld occupancy only counts
 * online players, so a player who disconnects inside a Wyrld can have it deleted under them (immediately
 * with {@code resetonleave}, or after the normal idle sweep) and would otherwise log back in standing in empty
 * void. On login inside Wyrld Space, if the Wyrld they're tracked in no longer exists -- or they aren't in any
 * Wyrld or the WyrldPrint crafting area at all -- they're sent back out the way they came in ({@link
 * WyrldManager#leave}, which also skips any enclosing Wyrld that's gone), or to the world spawn if no way back
 * is recorded.
 */
public final class WyrldLoginSafetyListener {

    @SubscribeEvent
    public void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !(player.level() instanceof ServerLevel level)
                || !level.dimension().equals(WyrldSpaceDimension.KEY)) {
            return;
        }
        PlayerWyrldData data = player.getData(ModAttachments.WYRLD_DATA);
        WyrldSpaceData space = WyrldSpaceData.get(level.getServer());
        boolean wyrldExists = data.currentWyrldId().flatMap(space::getInstance).isPresent();
        if (wyrldExists || (data.currentWyrldId().isEmpty() && inCraftZone(player.blockPosition()))) {
            return;
        }
        TinyWyrldsMod.LOGGER.info("Login safety: {} logged in inside a Wyrld that no longer exists ({}) -- sending them back out.",
                player.getName().getString(), data.currentWyrldId().map(Object::toString).orElse("untracked"));
        if (WyrldManager.leave(player)) {
            return;
        }
        player.setData(ModAttachments.WYRLD_DATA, data.leavingAllWyrlds());
        ServerLevel overworld = level.getServer().overworld();
        BlockPos spawn = overworld.getRespawnData().pos();
        player.teleportTo(overworld, spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, Set.of(), player.getYRot(), player.getXRot(), true);
    }

    private static boolean inCraftZone(BlockPos pos) {
        FreeRect area = WyrldPrintArea.RESERVED_BOUNDS;
        return pos.getX() >= area.x1() && pos.getX() < area.x2() && pos.getZ() >= area.z1() && pos.getZ() < area.z2();
    }
}
