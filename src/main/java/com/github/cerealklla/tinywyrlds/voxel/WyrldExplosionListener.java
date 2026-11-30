package com.github.cerealklla.tinywyrlds.voxel;

import java.util.ArrayList;
import java.util.List;

import com.github.cerealklla.tinywyrlds.space.WyrldSpaceDimension;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TntBlock;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;

/**
 * Explosions inside Wyrld Space -- explicit user pick, 2026-11-30 (Arenas, design-document.md): "TNT only, no
 * drops". Arenas use redstone-lit TNT to blow away parts of the floor mid-fight, so TNT must break blocks; but
 * blown-up blocks would litter the room with items, and a creeper shouldn't be able to dig through a dungeon.
 * <ul>
 * <li>TNT (lit TNT or a TNT minecart): every affected block is removed with no drops (container contents
 *     included). TNT blocks caught in the blast are left to vanilla, so chained TNT still primes.</li>
 * <li>Anything else (creepers, beds, etc.): still damages entities, breaks no blocks.</li>
 * </ul>
 */
public final class WyrldExplosionListener {

    @SubscribeEvent
    public void onDetonate(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !level.dimension().equals(WyrldSpaceDimension.KEY)) {
            return;
        }
        Entity source = event.getExplosion().getDirectSourceEntity();
        boolean isTnt = source instanceof PrimedTnt || source instanceof MinecartTNT;
        if (!isTnt) {
            event.getAffectedBlocks().clear();
            return;
        }
        List<BlockPos> chainedTnt = new ArrayList<>();
        for (BlockPos pos : event.getAffectedBlocks()) {
            if (level.getBlockState(pos).getBlock() instanceof TntBlock) {
                chainedTnt.add(pos);
                continue;
            }
            if (level.getBlockEntity(pos) instanceof Container container) {
                container.clearContent();
            }
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        }
        event.getAffectedBlocks().clear();
        event.getAffectedBlocks().addAll(chainedTnt);
    }
}
