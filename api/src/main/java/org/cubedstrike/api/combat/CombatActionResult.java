// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.combat;

/**
 * Synchronous decision returned to the emitting {@link CombatActionGuard}.
 */
public enum CombatActionResult {
    ALLOW,
    CANCEL,
    PASS
}
