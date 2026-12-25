// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.damage;

/**
 * Synchronous decision returned to the emitting {@link DamageInfoProvider}.
 */
public enum DamageResult {
    /**
     * Damage is allowed by CubedStrike rules.
     */
    ALLOW,
    /**
     * Damage must be cancelled by the platform provider.
     */
    CANCEL,
    /**
     * Event was ignored (for example, the emitting provider is not the active provider
     * or no handler is currently bound).
     */
    PASS
}
