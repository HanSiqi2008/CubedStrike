// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

/**
 * Directed connection from one {@link NavArea} to an adjacent {@link NavArea}.
 */
public record NavConnection(
        int targetAreaId,
        NavLinkType type,
        double portalX,
        double portalY,
        double portalZ
) {
}
