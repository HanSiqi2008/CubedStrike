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

import java.util.UUID;

/**
 * Platform-specialized NeoForge implementation of {@link DamageInfoProvider}, registered
 * at {@link PlatformSpecializedRegistry#PRIORITY_PLATFORM_SPECIALIZED} ({@code 1000}).
 *
 * <p>Mod-specific combat hooks (such as TaCZ headshot/multiplier events) can enrich the
 * {@link DamageInfo} / {@link DeathInfo} emitted here without changing {@code :api} or
 * the Sponge host.</p>
 */
public final class NeoForgeDamageInfoProvider implements DamageInfoProvider {
    public static final String ID = "neoforge";

    @Override
    public String id() {
        return ID;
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

        final DamageInfo info = DamageInfo.builder(ID, victim.getUUID())
                .attackerId(attackerId)
                .damageTypeId(damageTypeId)
                .explosion(explosion)
                .baseDamage(amount)
                .finalDamage(amount)
                .build();

        if (PlatformSpecializedRegistry.dispatchDamage(this, info) == DamageResult.CANCEL) {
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
        final DeathInfo deathInfo = new DeathInfo(
                ID,
                victim.getUUID(),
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
}
