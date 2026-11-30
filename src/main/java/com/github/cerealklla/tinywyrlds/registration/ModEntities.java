package com.github.cerealklla.tinywyrlds.registration;

import com.github.cerealklla.tinywyrlds.TinyWyrldsMod;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.ExitPortalPingMarkerEntity;
import com.github.cerealklla.tinywyrlds.wyrldprint.entrance.WyrldEntranceEntity;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModEntities {

    private ModEntities() {
    }

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, TinyWyrldsMod.MODID);

    public static final DeferredHolder<EntityType<?>, EntityType<WyrldEntranceEntity>> WYRLD_ENTRANCE =
            ENTITY_TYPES.register("wyrld_entrance", () -> EntityType.Builder.<WyrldEntranceEntity>of(
                    WyrldEntranceEntity::new, MobCategory.MISC)
                    .sized(1.0F, 1.0F)
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Identifier.fromNamespaceAndPath(TinyWyrldsMod.MODID, "wyrld_entrance"))));

    /** An arena's talking NPC (2026-11-30, see arena.ArenaNpcEntity). Villager-sized. */
    public static final DeferredHolder<EntityType<?>, EntityType<com.github.cerealklla.tinywyrlds.arena.ArenaNpcEntity>> ARENA_NPC =
            ENTITY_TYPES.register("arena_npc", () -> EntityType.Builder.<com.github.cerealklla.tinywyrlds.arena.ArenaNpcEntity>of(
                    com.github.cerealklla.tinywyrlds.arena.ArenaNpcEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.95F)
                    .clientTrackingRange(10)
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Identifier.fromNamespaceAndPath(TinyWyrldsMod.MODID, "arena_npc"))));

    public static final DeferredHolder<EntityType<?>, EntityType<ExitPortalPingMarkerEntity>> EXIT_PORTAL_PING_MARKER =
            ENTITY_TYPES.register("exit_portal_ping_marker", () -> EntityType.Builder.<ExitPortalPingMarkerEntity>of(
                    ExitPortalPingMarkerEntity::new, MobCategory.MISC)
                    .sized(1.0F, 1.0F)
                    .build(ResourceKey.create(Registries.ENTITY_TYPE, Identifier.fromNamespaceAndPath(TinyWyrldsMod.MODID, "exit_portal_ping_marker"))));
}
