// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.chat;

import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.api.damage.DamageInfo;

import java.util.Objects;

/**
 * Immutable context passed into {@link DeathMessageFormatter}.
 */
public record DeathMessageContext(
        String killerName,
        NamedTextColor killerColor,
        String victimName,
        NamedTextColor victimColor,
        DamageInfo fatalDamage,
        int combo,
        boolean friendlyFire,
        boolean suicide,
        boolean knifeKill,
        boolean attackerFlashed,
        boolean victimFlashed,
        boolean victimReloading,
        double killerHealth,
        double distance,
        boolean ace
) {
    public static final String TAG_ATTACKER_IN_SMOKE = "attacker_in_smoke";
    public static final String TAG_VICTIM_IN_SMOKE = "victim_in_smoke";
    public static final String TAG_WALLBANG = "wallbang";

    public DeathMessageContext {
        Objects.requireNonNull(victimName, "victimName");
        Objects.requireNonNull(victimColor, "victimColor");
    }

    public DeathMessageContext(
            final String killerName,
            final NamedTextColor killerColor,
            final String victimName,
            final NamedTextColor victimColor,
            final DamageInfo fatalDamage,
            final int combo
    ) {
        this(killerName, killerColor, victimName, victimColor, fatalDamage, combo,
                false, false, false, false, false, false, Double.NaN, Double.NaN, false);
    }

    public boolean hasKiller() {
        return this.killerName != null && !this.killerName.isBlank()
                && this.killerColor != null;
    }

    public boolean isExplosion() {
        return this.fatalDamage != null && this.fatalDamage.explosion();
    }

    public boolean isHeadshot() {
        return this.fatalDamage != null && this.fatalDamage.isHeadshot();
    }

    public boolean attackerInSmoke() {
        return this.fatalDamage != null && this.fatalDamage.hasTag(TAG_ATTACKER_IN_SMOKE);
    }

    public boolean victimInSmoke() {
        return this.fatalDamage != null && this.fatalDamage.hasTag(TAG_VICTIM_IN_SMOKE);
    }

    public boolean isWallbang() {
        return this.fatalDamage != null && this.fatalDamage.hasTag(TAG_WALLBANG);
    }

    public boolean isFireDamage() {
        if (this.fatalDamage == null || this.fatalDamage.damageTypeId() == null) {
            return false;
        }
        final String type = this.fatalDamage.damageTypeId();
        return type.contains("fire") || type.contains("lava") || type.contains("burn")
                || type.contains("molotov") || type.contains("incendiary");
    }

    public boolean isFallDamage() {
        if (this.fatalDamage == null || this.fatalDamage.damageTypeId() == null) {
            return false;
        }
        return this.fatalDamage.damageTypeId().contains("fall");
    }

    public boolean isLowHpKill() {
        return !Double.isNaN(this.killerHealth) && this.killerHealth > 0.0d
                && this.killerHealth <= 2.0d;
    }

    public boolean isLongRange() {
        return !Double.isNaN(this.distance) && this.distance >= 40.0d;
    }

    public boolean isPointBlank() {
        return !Double.isNaN(this.distance) && this.distance <= 3.0d;
    }
}
