// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.platform;

import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.DamageInfoProvider;
import org.cubedstrike.api.damage.DamageResult;
import org.cubedstrike.api.damage.DeathInfo;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.cause.entity.damage.DamageTypes;
import org.spongepowered.api.event.cause.entity.damage.source.DamageSource;
import org.spongepowered.api.event.entity.DamageEntityEvent;
import org.spongepowered.api.event.entity.DestructEntityEvent;
import org.spongepowered.api.registry.RegistryTypes;

import java.util.UUID;

/**
 * Default Sponge API implementation of {@link DamageInfoProvider} registered at
 * {@link PlatformSpecializedRegistry#IMPL_PRIORITY_BASE}.
 *
 * <p>When a higher-priority platform-specialized provider (such as NeoForge at
 * {@link PlatformSpecializedRegistry#IMPL_PRIORITY_GAMEPLATFORM})
 * is registered, this provider automatically stands down and becomes a no-op.</p>
 */
public final class SpongeDamageInfoProvider implements DamageInfoProvider {
    public static final String ID = "sponge";

    @Override
    public String id() {
        return ID;
    }

    @Listener
    public void onDamage(final DamageEntityEvent event) {
        if (!PlatformSpecializedRegistry.isActiveDamageInfoProvider(this)) {
            return;
        }
        if (!(event.entity() instanceof ServerPlayer victim)) {
            return;
        }
        final DamageSource source = event.cause().first(DamageSource.class).orElse(null);
        final UUID attackerId = resolveAttackerId(source);
        final boolean explosion = source != null
                && source.type().equals(DamageTypes.EXPLOSION.get());
        final String damageTypeId = source == null ? null
                : source.type().findKey(RegistryTypes.DAMAGE_TYPE)
                        .map(Object::toString)
                        .orElse(null);

        final DamageInfo info = DamageInfo.builder(ID, victim.uniqueId())
                .attackerId(attackerId)
                .damageTypeId(damageTypeId)
                .explosion(explosion)
                .baseDamage(event.baseDamage())
                .finalDamage(event.finalDamage())
                .build();

        if (PlatformSpecializedRegistry.dispatchDamage(this, info) == DamageResult.CANCEL) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onDeath(final DestructEntityEvent.Death event) {
        if (!PlatformSpecializedRegistry.isActiveDamageInfoProvider(this)) {
            return;
        }
        if (!(event.entity() instanceof ServerPlayer victim)) {
            return;
        }
        final DamageSource source = event.cause().first(DamageSource.class).orElse(null);
        final UUID killerId = resolveAttackerId(source);
        final DeathInfo deathInfo = new DeathInfo(
                ID,
                victim.uniqueId(),
                killerId,
                source != null,
                null
        );
        PlatformSpecializedRegistry.dispatchDeath(this, deathInfo);
    }

    private static UUID resolveAttackerId(final DamageSource source) {
        if (source == null) {
            return null;
        }
        return source.source()
                .filter(ServerPlayer.class::isInstance)
                .map(ServerPlayer.class::cast)
                .map(ServerPlayer::uniqueId)
                .orElseGet(() -> source.indirectSource()
                        .filter(ServerPlayer.class::isInstance)
                        .map(ServerPlayer.class::cast)
                        .map(ServerPlayer::uniqueId)
                        .orElse(null));
    }
}
