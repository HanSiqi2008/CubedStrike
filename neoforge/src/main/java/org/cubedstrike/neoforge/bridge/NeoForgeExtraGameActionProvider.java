// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.item.ItemExpireEvent;
import net.neoforged.neoforge.event.entity.living.MobEffectEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionProvider;
import org.cubedstrike.api.action.ExtraGameActionType;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Platform-specialized NeoForge implementation of {@link ExtraGameActionProvider} registered at
 * {@link PlatformSpecializedRegistry#IMPL_PRIORITY_GAMEPLATFORM}.
 *
 * <p>Captures LRTactical smoke/flash/grenade lifecycle using standard NeoForge entity and
 * mob-effect events (zero compile dependency on LRTactical), and exposes {@link #emit}
 * for {@link TaczCompatBridge} (gunfire / reload events).</p>
 */
public final class NeoForgeExtraGameActionProvider implements ExtraGameActionProvider {
    public static final String ID = "neoforge";

    private static final String LRTACTICAL_BLIND_EFFECT = "lrtactical:blinded";
    private static final String LRTACTICAL_SMOKE_ENTITY = "lrtactical:smoke_grenade";
    private static final String LRTACTICAL_STUN_ENTITY = "lrtactical:stun_grenade";
    private static final String LRTACTICAL_EXPLODE_GRENADE_ENTITY = "lrtactical:explode_grenade";
    private static final String LRTACTICAL_STICKY_GRENADE_ENTITY = "lrtactical:sticky_grenade_entity";
    private static final String LRTACTICAL_EFFECT_GRENADE_ENTITY = "lrtactical:effect_grenade";
    private static final int SMOKE_DEPLOY_TICK_THRESHOLD = 40;
    private static final double SMOKE_DEFAULT_RADIUS = 5.5d;
    private static final long SMOKE_DEFAULT_DURATION_MS = 20_000L;
    private static final int BLIND_FADEOUT_TICKS = 10;

    private final Map<UUID, TrackedSmoke> trackedSmokes = new ConcurrentHashMap<>();
    private final Map<UUID, Entity> trackedStuns = new ConcurrentHashMap<>();

    @Override
    public String id() {
        return ID;
    }

    public void emit(final ExtraGameActionEvent event) {
        PlatformSpecializedRegistry.dispatchExtraGameAction(this, event);
    }

    public void clearTracked() {
        this.trackedSmokes.clear();
        this.trackedStuns.clear();
    }

    public void onItemDestroyed(final ItemEntity entity, final DamageSource source) {
        if (!PlatformSpecializedRegistry.isActiveExtraGameActionProvider(this)) {
            return;
        }
        if (entity == null || entity.level().isClientSide()) {
            return;
        }
        final String cause = source == null ? "unknown"
                : source.typeHolder().unwrapKey()
                        .map(key -> key.location().toString())
                        .orElseGet(source::getMsgId);
        final UUID actorId = source == null ? null : resolveOwnerUuid(source.getEntity());
        this.emitItemDisappeared(entity, cause, actorId);
    }

    public void onItemExpire(final ItemExpireEvent event) {
        if (!PlatformSpecializedRegistry.isActiveExtraGameActionProvider(this)) {
            return;
        }
        final ItemEntity entity = event.getEntity();
        if (entity == null || entity.level().isClientSide()) {
            return;
        }
        this.emitItemDisappeared(entity, "expired", null);
    }

    private void emitItemDisappeared(
            final ItemEntity entity,
            final String cause,
            final UUID actorId
    ) {
        final ItemStack stack = entity.getItem();
        if (stack == null || stack.isEmpty()) {
            return;
        }
        final String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        final String detail = PlatformSpecializedRegistry.itemDetailId(stack).orElse(null);
        final String worldKey = entity.level().dimension().location().toString();
        final ExtraGameActionEvent.Builder builder = ExtraGameActionEvent.builder(
                        ID, ExtraGameActionType.ITEM_DISAPPEARED)
                .worldKey(worldKey)
                .actorId(actorId)
                .position(entity.getX(), entity.getY(), entity.getZ())
                .itemOrWeaponId(itemId)
                .attribute("cause", cause)
                .attribute("count", Integer.toString(stack.getCount()))
                .attribute("entity_id", entity.getUUID().toString());
        if (detail != null && !detail.isBlank()) {
            builder.attribute("detail", detail);
        }
        this.emit(builder.build());
    }

    public void onMobEffectAdded(final MobEffectEvent.Added event) {
        if (!PlatformSpecializedRegistry.isActiveExtraGameActionProvider(this)) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer victim)) {
            return;
        }
        final MobEffectInstance instance = event.getEffectInstance();
        if (instance == null) {
            return;
        }
        final String effectId = instance.getEffect().unwrapKey()
                .map(key -> key.location().toString())
                .orElse(null);
        if (!LRTACTICAL_BLIND_EFFECT.equals(effectId)) {
            return;
        }
        UUID actorId = resolveOwnerUuid(event.getEffectSource());
        if (actorId == null) {
            // StunGrenadeEntity invokes single-arg addEffect(MobEffectInstance) without a source,
            // so fall back to the nearest active stun_grenade in the same dimension.
            actorId = this.resolveNearestStunOwner(victim);
        }
        final int effectiveTicks = Math.max(1, instance.getDuration() - BLIND_FADEOUT_TICKS);
        final long durationMs = effectiveTicks * 50L;
        final String worldKey = victim.serverLevel().dimension().location().toString();
        this.emit(ExtraGameActionEvent.builder(ID, ExtraGameActionType.PLAYER_FLASHED)
                .worldKey(worldKey)
                .actorId(actorId)
                .targetId(victim.getUUID())
                .position(victim.getX(), victim.getY(), victim.getZ())
                .durationMs(durationMs)
                .itemOrWeaponId(LRTACTICAL_STUN_ENTITY)
                .build());
    }

    public void onEntityJoinLevel(final EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        final Entity entity = event.getEntity();
        final ResourceLocation typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        if (typeId == null) {
            return;
        }
        final String key = typeId.toString();
        if (LRTACTICAL_SMOKE_ENTITY.equals(key)) {
            this.trackedSmokes.put(entity.getUUID(), new TrackedSmoke(entity));
        } else if (LRTACTICAL_STUN_ENTITY.equals(key)) {
            this.trackedStuns.put(entity.getUUID(), entity);
        }
    }

    public void onServerTick(final ServerTickEvent.Post event) {
        if (!this.trackedStuns.isEmpty()) {
            this.trackedStuns.values().removeIf(entity -> entity.isRemoved() || !entity.isAlive());
        }
        if (this.trackedSmokes.isEmpty()) {
            return;
        }
        final Iterator<Map.Entry<UUID, TrackedSmoke>> it = this.trackedSmokes.entrySet().iterator();
        while (it.hasNext()) {
            final TrackedSmoke tracked = it.next().getValue();
            final Entity entity = tracked.entity;
            if (entity.isRemoved() || !entity.isAlive()) {
                it.remove();
                continue;
            }
            if (!tracked.deployed && entity.tickCount >= SMOKE_DEPLOY_TICK_THRESHOLD) {
                tracked.deployed = true;
                tracked.deployX = entity.getX();
                tracked.deployY = entity.getY();
                tracked.deployZ = entity.getZ();
                tracked.worldKey = entity.level().dimension().location().toString();
                this.emit(ExtraGameActionEvent.builder(ID, ExtraGameActionType.SMOKE_DEPLOYED)
                        .worldKey(tracked.worldKey)
                        .actorId(resolveOwnerUuid(entity))
                        .position(tracked.deployX, tracked.deployY, tracked.deployZ)
                        .radius(SMOKE_DEFAULT_RADIUS)
                        .durationMs(SMOKE_DEFAULT_DURATION_MS)
                        .itemOrWeaponId(LRTACTICAL_SMOKE_ENTITY)
                        .build());
            }
        }
    }

    public void onEntityLeaveLevel(final EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        final Entity entity = event.getEntity();
        this.trackedStuns.remove(entity.getUUID());
        final TrackedSmoke smoke = this.trackedSmokes.remove(entity.getUUID());
        if (smoke != null && smoke.deployed) {
            this.emit(ExtraGameActionEvent.builder(ID, ExtraGameActionType.SMOKE_CLEARED)
                    .worldKey(smoke.worldKey)
                    .actorId(resolveOwnerUuid(entity))
                    .position(smoke.deployX, smoke.deployY, smoke.deployZ)
                    .radius(SMOKE_DEFAULT_RADIUS)
                    .itemOrWeaponId(LRTACTICAL_SMOKE_ENTITY)
                    .build());
            return;
        }
        if (!PlatformSpecializedRegistry.isActiveExtraGameActionProvider(this)) {
            return;
        }
        final ResourceLocation typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        if (typeId == null) {
            return;
        }
        final String key = typeId.toString();
        final String worldKey = entity.level().dimension().location().toString();
        if (LRTACTICAL_STUN_ENTITY.equals(key)) {
            this.emit(ExtraGameActionEvent.builder(ID, ExtraGameActionType.FLASHBANG_DETONATED)
                    .worldKey(worldKey)
                    .actorId(resolveOwnerUuid(entity))
                    .position(entity.getX(), entity.getY(), entity.getZ())
                    .itemOrWeaponId(key)
                    .build());
        } else if (LRTACTICAL_EXPLODE_GRENADE_ENTITY.equals(key)
                || LRTACTICAL_STICKY_GRENADE_ENTITY.equals(key)) {
            this.emit(ExtraGameActionEvent.builder(ID, ExtraGameActionType.HE_GRENADE_DETONATED)
                    .worldKey(worldKey)
                    .actorId(resolveOwnerUuid(entity))
                    .position(entity.getX(), entity.getY(), entity.getZ())
                    .itemOrWeaponId(key)
                    .build());
        } else if (LRTACTICAL_EFFECT_GRENADE_ENTITY.equals(key)) {
            this.emit(ExtraGameActionEvent.builder(ID, ExtraGameActionType.INCENDIARY_DEPLOYED)
                    .worldKey(worldKey)
                    .actorId(resolveOwnerUuid(entity))
                    .position(entity.getX(), entity.getY(), entity.getZ())
                    .itemOrWeaponId(key)
                    .build());
        }
    }

    private UUID resolveNearestStunOwner(final ServerPlayer victim) {
        Entity nearest = null;
        double nearestDistSq = Double.MAX_VALUE;
        for (final Entity stun : this.trackedStuns.values()) {
            if (stun.level() != victim.level()) {
                continue;
            }
            final double distSq = stun.distanceToSqr(victim);
            if (distSq < nearestDistSq) {
                nearestDistSq = distSq;
                nearest = stun;
            }
        }
        return resolveOwnerUuid(nearest);
    }

    private static UUID resolveOwnerUuid(final Entity source) {
        if (source instanceof ServerPlayer player) {
            return player.getUUID();
        }
        if (source instanceof Projectile projectile) {
            final Entity owner = projectile.getOwner();
            if (owner != null) {
                return owner.getUUID();
            }
        }
        return null;
    }

    private static final class TrackedSmoke {
        private final Entity entity;
        private boolean deployed;
        private double deployX;
        private double deployY;
        private double deployZ;
        private String worldKey;

        private TrackedSmoke(final Entity entity) {
            this.entity = entity;
        }
    }
}
