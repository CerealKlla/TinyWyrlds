package com.github.cerealklla.tinywyrlds.wyrldprint.entrance;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;

/**
 * "Dungeon Entrance" -- explicit user spec, 2026-11-30: a door that looks exactly like a Dark Oak
 * door; right-clicking it takes the player into a different Wyrld (a lower dungeon level), "the
 * details of that wyrld would be baked into that door so if it needs to re-generate a new layout
 * with those parameters it can have a reference." A real vanilla {@link DoorBlock} (two halves, Dark
 * Oak block set, vanilla's own dark_oak_door models/blockstate copied verbatim) with {@link
 * EntityBlock} added -- same "vanilla block + block entity" shape as {@code
 * interactive.TaggedLeverBlock}. Only the LOWER half carries a {@link DungeonEntranceBlockEntity};
 * clicking either half enters through it. Never opens: a right-click is the way in, not a swing.
 *
 * <p>Authored by hand into an ENTRANCE-type WyrldPrint tagged {@code DungeonEntrance} (see {@code
 * generate.OneOffGenerator}'s Dungeon Entrance closing-pass roll); the door is only linked to a
 * lower level once a real generation stamps it -- one placed anywhere else just reports that it
 * leads nowhere.
 */
public class DungeonEntranceBlock extends DoorBlock implements EntityBlock {

    public DungeonEntranceBlock(Properties properties) {
        super(BlockSetType.DARK_OAK, properties);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return state.getValue(HALF) == DoubleBlockHalf.LOWER ? new DungeonEntranceBlockEntity(pos, state) : null;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.isClientSide() || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        BlockPos lower = state.getValue(HALF) == DoubleBlockHalf.LOWER ? pos : pos.below();
        if (level.getBlockEntity(lower) instanceof DungeonEntranceBlockEntity entrance) {
            entrance.enter(serverPlayer);
        }
        return InteractionResult.SUCCESS;
    }
}
