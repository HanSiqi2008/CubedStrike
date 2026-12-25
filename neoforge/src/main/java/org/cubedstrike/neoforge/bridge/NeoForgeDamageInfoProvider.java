// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.DamageInfoProvider;
import org.cubedstrike.api.damage.DamageResult;
import org.cubedstrike.api.damage.DeathInfo;
import org.cubedstrike.api.damage.HitZone;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Platform-specialized NeoForge implementation of {@link DamageInfoProvider}, registered
 * at {@link PlatformSpecializedRegistry#IMPL_PRIORITY_GAMEPLATFORM}.
 *
 * <p>When TaCZ is present, {@link TaczCompatBridge} feeds pre-hurt firearm hit metadata
 * (headshot, headshot multiplier, base damage, weapon id) into {@link #recordGunHit},
 * which enriches the immediately following {@link LivingIncomingDamageEvent} and
 * {@link LivingDeathEvent} on the same server tick.</p>
 */
public final class NeoForgeDamageInfoProvider implements DamageInfoProvider {
    public static final String ID = "neoforge";
    private static final long MAX_DEATH_TICK_AGE = 1L;

    private final ConcurrentHashMap<UUID, GunHitSnapshot> pendingGunHits =
            new ConcurrentHashMap<>();

    @Override
    public String id() {
        return ID;
    }

    /**
     * Records firearm hit metadata captured from TaCZ {@code EntityHurtByGunEvent.Pre}
     * on the server thread right before vanilla {@code LivingEntity#hurt}.
     */
    public void recordGunHit(
            final UUID victimId,
            final UUID attackerId,
            final boolean headshot,
            final double headshotMultiplier,
            final double baseDamage,
            final double finalDamage,
            final String weaponId,
            final long serverTick
    ) {
        if (victimId == null) {
            return;
        }
        this.pendingGunHits.put(victimId, new GunHitSnapshot(
                attackerId, headshot, headshotMultiplier,
                baseDamage, finalDamage, weaponId, serverTick));
    }

    public void clearPending() {
        this.pendingGunHits.clear();
    }

    public void onLivingIncomingDamage(final LivingIncomingDamageEvent event) {
        if (!PlatformSpecializedRegistry.isActiveDamageInfoProvider(this)) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer victim)) {
            return;
        }
        final DamageSource source = event.getSource();
        final UUID attackerId = resolveAttackerId(source);
        final boolean explosion = source != null && source.is(DamageTypeTags.IS_EXPLOSION);
        final String damageTypeId = resolveDamageTypeId(source);
        final double amount = event.getAmount();
        final long currentTick = victim.server.getTickCount();

        final GunHitSnapshot gunHit = this.matchGunHit(victim.getUUID(), attackerId, currentTick, 0L);
        final DamageInfo.Builder builder = DamageInfo.builder(ID, victim.getUUID())
                .attackerId(attackerId != null ? attackerId : (gunHit == null ? null : gunHit.attackerId()))
                .damageTypeId(damageTypeId)
                .explosion(explosion)
                .baseDamage(gunHit != null ? gunHit.baseDamage() : amount)
                .finalDamage(amount);
        if (gunHit != null) {
            builder.hitZone(gunHit.headshot() ? HitZone.HEAD : HitZone.BODY)
                    .zoneMultiplier(gunHit.headshot() ? gunHit.headshotMultiplier() : 1.0d)
                    .weaponId(gunHit.weaponId())
                    .multiplier("headshot", gunHit.headshot() ? gunHit.headshotMultiplier() : 1.0d);
        }

        if (PlatformSpecializedRegistry.dispatchDamage(this, builder.build())
                == DamageResult.CANCEL) {
            event.setCanceled(true);
        }
    }

    public void onLivingDeath(final LivingDeathEvent event) {
        if (!PlatformSpecializedRegistry.isActiveDamageInfoProvider(this)) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer victim)) {
            return;
        }
        final DamageSource source = event.getSource();
        final UUID killerId = resolveAttackerId(source);
        final long currentTick = victim.server.getTickCount();
        final GunHitSnapshot gunHit = this.matchGunHit(
                victim.getUUID(), killerId, currentTick, MAX_DEATH_TICK_AGE);
        this.pendingGunHits.remove(victim.getUUID());

        final DamageInfo fatalDamage;
        if (gunHit != null) {
            fatalDamage = DamageInfo.builder(ID, victim.getUUID())
                    .attackerId(killerId != null ? killerId : gunHit.attackerId())
                    .damageTypeId(resolveDamageTypeId(source))
                    .explosion(source != null && source.is(DamageTypeTags.IS_EXPLOSION))
                    .baseDamage(gunHit.baseDamage())
                    .finalDamage(gunHit.finalDamage())
                    .hitZone(gunHit.headshot() ? HitZone.HEAD : HitZone.BODY)
                    .zoneMultiplier(gunHit.headshot() ? gunHit.headshotMultiplier() : 1.0d)
                    .weaponId(gunHit.weaponId())
                    .multiplier("headshot", gunHit.headshot() ? gunHit.headshotMultiplier() : 1.0d)
                    .build();
        } else {
            fatalDamage = null;
        }

        final DeathInfo deathInfo = new DeathInfo(
                ID,
                victim.getUUID(),
                killerId != null ? killerId : (gunHit == null ? null : gunHit.attackerId()),
                source != null,
                fatalDamage
        );
        PlatformSpecializedRegistry.dispatchDeath(this, deathInfo);
    }

    private GunHitSnapshot matchGunHit(
            final UUID victimId,
            final UUID attackerId,
            final long currentTick,
            final long maxTickAge
    ) {
        final GunHitSnapshot snapshot = this.pendingGunHits.get(victimId);
        if (snapshot == null) {
            return null;
        }
        final long age = currentTick - snapshot.serverTick();
        if (age < 0L || age > maxTickAge) {
            if (age > MAX_DEATH_TICK_AGE) {
                this.pendingGunHits.remove(victimId, snapshot);
            }
            return null;
        }
        if (attackerId != null && snapshot.attackerId() != null
                && !attackerId.equals(snapshot.attackerId())) {
            return null;
        }
        return snapshot;
    }

    private static UUID resolveAttackerId(final DamageSource source) {
        if (source == null) {
            return null;
        }
        final Entity indirect = source.getEntity();
        if (indirect instanceof ServerPlayer player) {
            return player.getUUID();
        }
        final Entity direct = source.getDirectEntity();
        if (direct instanceof ServerPlayer player) {
            return player.getUUID();
        }
        return null;
    }

    private static String resolveDamageTypeId(final DamageSource source) {
        if (source == null) {
            return null;
        }
        return source.typeHolder()
                .unwrapKey()
                .map(key -> key.location().toString())
                .orElse(null);
    }

    private record GunHitSnapshot(
            UUID attackerId,
            boolean headshot,
            double headshotMultiplier,
            double baseDamage,
            double finalDamage,
            String weaponId,
            long serverTick
    ) {
    }
}
