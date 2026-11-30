package com.github.cerealklla.tinywyrlds.space;

import java.util.List;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.GlobalPos;
import net.minecraft.core.UUIDUtil;

/**
 * One Tunnel (sewer) door group as recorded in {@link WyrldSpaceData}'s sewer registry -- added
 * 2026-11-30 so other mods can ask "which sewers exist and where are their doors" (Myssions' sewer
 * quests: a town's sewer is the one whose doors sit inside the town). Recorded when the group is
 * created, and backfilled by each Tunnel door block entity as its chunk loads, so groups placed before
 * this registry existed are picked up too.
 */
public record TunnelGroupInfo(UUID groupId, String recipeName, List<GlobalPos> doors) {

    public static final Codec<TunnelGroupInfo> CODEC = RecordCodecBuilder.create(i -> i.group(
            UUIDUtil.CODEC.fieldOf("group_id").forGetter(TunnelGroupInfo::groupId),
            Codec.STRING.fieldOf("recipe_name").forGetter(TunnelGroupInfo::recipeName),
            GlobalPos.CODEC.listOf().fieldOf("doors").forGetter(TunnelGroupInfo::doors)
    ).apply(i, TunnelGroupInfo::new));

    public TunnelGroupInfo {
        doors = List.copyOf(doors);
    }
}
