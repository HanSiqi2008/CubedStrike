// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

/**
 * Traversal type for a directed link between two {@link NavArea} nodes.
 */
public enum NavLinkType {
    WALK(1.0d),
    JUMP(1.8d),
    DROP(1.15d),
    CROUCH(1.5d),
    LADDER(1.4d);

    private final double costMultiplier;

    NavLinkType(final double costMultiplier) {
        this.costMultiplier = costMultiplier;
    }

    public double costMultiplier() {
        return this.costMultiplier;
    }
}
