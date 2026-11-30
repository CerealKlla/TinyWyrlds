package com.github.cerealklla.tinywyrlds.arena;

import java.util.UUID;

import com.github.cerealklla.tinywyrlds.bridge.AudybleNpcBridge;

import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * An arena's talking NPC -- the {@code npc <group>} action (design-document.md "Arenas", 2026-11-30; the user's
 * own example: "Just entering the room the door closes behind you and an NPC walks out talking to you, end of
 * conversation starts fight"). A villager-shaped NPC (vanilla villager renderer, no villager AI or trading) that
 * walks out to the nearest player in its arena and stands facing them. Answers local chat/voice through Audyble
 * when it's installed (name + personality from the arena's {@code npc} setting).
 *
 * <p>Raises the arena's {@code talked <group>} event once: when a conversation with it ends (the player was in an
 * Audyble conversation nearby and no longer is), or straight away on right-click. Can't be hurt -- killing the
 * herald mid-speech shouldn't break the fight's sequence.
 */
public class ArenaNpcEntity extends Villager {

    private static final double WALK_UP_DISTANCE = 3.0;
    private static final double NOTICE_DISTANCE = 24.0;
    private static final double TALK_DISTANCE = 6.0;

    private UUID arenaId;
    private String group = "";
    private String npcName = "";
    private boolean talked;
    private UUID conversingWith;

    public ArenaNpcEntity(EntityType<? extends Villager> type, Level level) {
        super(type, level);
        skipDropExperience();
        setInvulnerable(true);
    }

    public void configure(UUID arenaId, String group, String npcName) {
        this.arenaId = arenaId;
        this.group = group;
        this.npcName = npcName;
        setCustomName(Component.literal(npcName));
        setCustomNameVisible(true);
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Villager.createAttributes();
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(1, new FloatGoal(this));
        this.goalSelector.addGoal(2, new LookAtPlayerGoal(this, Player.class, 12.0F));
    }

    @Override
    protected void customServerAiStep(ServerLevel level) {
        // No villager schedule/trading AI -- movement is driven below.
        if (tickCount % 10 != 0) {
            return;
        }
        Player nearest = level.getNearestPlayer(this, NOTICE_DISTANCE);
        if (nearest == null) {
            getNavigation().stop();
            return;
        }
        if (distanceTo(nearest) > WALK_UP_DISTANCE) {
            getNavigation().moveTo(nearest, 0.5);
        } else {
            getNavigation().stop();
        }
        trackConversation(level, nearest);
    }

    /** "End of conversation" = the nearby player was in an Audyble conversation and now isn't. */
    private void trackConversation(ServerLevel level, Player nearest) {
        if (talked || arenaId == null || !AudybleNpcBridge.isLoaded() || !(nearest instanceof ServerPlayer player)) {
            return;
        }
        boolean inConversation = distanceTo(player) <= TALK_DISTANCE && AudybleNpcBridge.isInConversation(player.getUUID());
        if (inConversation) {
            conversingWith = player.getUUID();
        } else if (player.getUUID().equals(conversingWith)) {
            finishTalking(level);
        }
    }

    private void finishTalking(ServerLevel level) {
        if (talked || arenaId == null) {
            return;
        }
        talked = true;
        ArenaManager.recordTalked(level.getServer(), arenaId, group);
    }

    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (level() instanceof ServerLevel level && player instanceof ServerPlayer serverPlayer && !talked) {
            if (!AudybleNpcBridge.isLoaded()) {
                serverPlayer.sendSystemMessage(Component.literal(npcName + ": \"So. You've come.\""));
            }
            finishTalking(level);
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        output.storeNullable("ArenaId", UUIDUtil.CODEC, arenaId);
        output.putString("Group", group);
        output.putString("NpcName", npcName);
        output.putBoolean("Talked", talked);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        arenaId = input.read("ArenaId", UUIDUtil.CODEC).orElse(null);
        group = input.getStringOr("Group", "");
        npcName = input.getStringOr("NpcName", "");
        talked = input.getBooleanOr("Talked", false);
    }
}
