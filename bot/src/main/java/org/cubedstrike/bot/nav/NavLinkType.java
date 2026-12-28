// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

/**
 * Traversal type for a directed link between two {@link NavArea} nodes.
 */
public enum NavLinkType {
    WALK(1.0d),
    JUMP(2.6d),
    DROP(1.3d),
    CROUCH(1.5d),
    LADDER(3.8d);

    private final double costMultiplier;

    NavLinkType(final double costMultiplier) {
        this.costMultiplier = costMultiplier;
    }

    public double costMultiplier() {
        return this.costMultiplier;
    }
}
