// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.damage;

import java.util.Objects;
import java.util.UUID;

/**
 * Platform-agnostic, immutable death payload emitted by the active {@link DamageInfoProvider}.
 *
 * @param providerId      Identifier of the emitting provider
 * @param victimId        UUID of the player who died (non-null)
 * @param killerId        UUID of the killing player if directly/indirectly attributed, or {@code null}
 * @param hasDamageSource Whether the platform provided a damage source for this death
 * @param fatalDamage     Optional detailed {@link DamageInfo} of the fatal hit (e.g. headshot/weapon)
 */
public record DeathInfo(
        String providerId,
        UUID victimId,
        UUID killerId,
        boolean hasDamageSource,
        DamageInfo fatalDamage
) {
    public DeathInfo {
        Objects.requireNonNull(providerId, "providerId");
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        Objects.requireNonNull(victimId, "victimId");
    }
}
