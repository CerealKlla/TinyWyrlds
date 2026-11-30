package com.github.cerealklla.tinywyrlds.wyrldprint.marker;

import com.github.cerealklla.tinywyrlds.registration.ModBlockEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * A spawn marker's optional <b>group</b> -- added 2026-11-30 for Arenas (see design-document.md "Arenas"):
 * markers carry a group name ({@code wave1}, {@code boss}, {@code herald}) so an arena's rule list can spawn
 * that group at the right moment instead of on generation. Set in the crafting zone the same way a tagged
 * lever is (shift+right-click -> tag prompt, {@code interactive.TagInteractListener}), captured onto the
 * cell's {@code tag} by {@code WyrldPrintCapture}. Blank = no group (ordinary marker).
 *
 * <p>Deliberately its own block entity, not {@code TaggedInteractiveBlockEntity}: that one registers itself
 * for lever toggling, which a marker must never be part of.
 */
public class MarkerBlockEntity extends BlockEntity {

    private String group = "";

    public MarkerBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.MARKER.get(), pos, state);
    }

    public String group() {
        return group;
    }

    public void setGroup(String group) {
        this.group = group == null ? "" : group.trim();
        setChanged();
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        group = input.getStringOr("Group", "");
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putString("Group", group);
    }
}
