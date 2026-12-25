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
        int combo
) {
    public static final String TAG_ATTACKER_IN_SMOKE = "attacker_in_smoke";
    public static final String TAG_VICTIM_IN_SMOKE = "victim_in_smoke";

    public DeathMessageContext {
        Objects.requireNonNull(victimName, "victimName");
        Objects.requireNonNull(victimColor, "victimColor");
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
}
