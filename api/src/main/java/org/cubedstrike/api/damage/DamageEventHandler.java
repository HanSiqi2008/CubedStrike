// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.damage;

/**
 * Host-side consumer bound to {@link org.cubedstrike.api.PlatformSpecializedRegistry}.
 * Receives unified damage and death events exclusively from whichever
 * {@link DamageInfoProvider} currently holds the highest priority.
 */
public interface DamageEventHandler {
    /**
     * Handles an incoming damage event synchronously and decides whether it is allowed.
     */
    DamageResult onDamage(DamageInfo info);

    /**
     * Handles a player death event synchronously.
     */
    void onDeath(DeathInfo info);
}
