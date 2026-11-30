package com.github.cerealklla.tinywyrlds.wyrldprint.marker;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** A "possible content" marker block, one real registered block per {@link MarkerKind} -- see that
 *  enum's own doc for why it needs no special capture/placement code of its own. */
public class MarkerBlock extends Block implements EntityBlock {

    private final MarkerKind kind;

    public MarkerBlock(MarkerKind kind, Properties properties) {
        super(properties);
        this.kind = kind;
    }

    public MarkerKind kind() {
        return kind;
    }

    /** Holds the marker's optional group (2026-11-30, arenas) -- see {@link MarkerBlockEntity}. */
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new MarkerBlockEntity(pos, state);
    }

    @Override
    public void animateTick(BlockState state, Level level, BlockPos pos, RandomSource random) {
        if (random.nextInt(8) != 0) {
            return;
        }
        level.addParticle(kind.particle(),
                pos.getX() + 0.5 + (random.nextDouble() - 0.5) * 0.8,
                pos.getY() + 0.5 + (random.nextDouble() - 0.5) * 0.8,
                pos.getZ() + 0.5 + (random.nextDouble() - 0.5) * 0.8,
                0.0, 0.0, 0.0);
    }
}
