// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

/**
 * An active smoke grenade volume currently blocking line-of-sight in an arena.
 */
public record ActiveSmokeSnapshot(
        double x,
        double y,
        double z,
        double radius,
        long expiresAtMs
) {
    public boolean isActiveAt(final long nowMs) {
        return nowMs < this.expiresAtMs;
    }
}
