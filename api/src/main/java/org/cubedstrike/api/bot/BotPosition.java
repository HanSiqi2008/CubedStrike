// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

/**
 * Immutable 3D coordinate used in bot snapshots.
 */
public record BotPosition(double x, double y, double z) {
    public double distanceSquared(final BotPosition other) {
        final double dx = this.x - other.x;
        final double dy = this.y - other.y;
        final double dz = this.z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public double horizontalDistanceSquared(final BotPosition other) {
        final double dx = this.x - other.x;
        final double dz = this.z - other.z;
        return dx * dx + dz * dz;
    }
}
