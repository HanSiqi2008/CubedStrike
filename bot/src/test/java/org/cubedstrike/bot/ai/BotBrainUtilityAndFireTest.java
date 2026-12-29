// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavConnection;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshPathfinder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BotBrainUtilityAndFireTest {

    @Test
    void areaIntersectsFireChecksHorizontalFootprintAndVerticalTolerance() {
        final NavArea area = new NavArea(1, 10, 14, 10, 14, 64.0d, "");

        assertTrue(NavMeshPathfinder.areaIntersectsCircle(area, 12.0d, 64.0d, 12.0d, 3.0d, 2.6d));
        assertTrue(NavMeshPathfinder.areaIntersectsCircle(area, 17.5d, 64.5d, 12.0d, 3.0d, 2.6d));
        assertFalse(NavMeshPathfinder.areaIntersectsCircle(area, 20.0d, 64.0d, 12.0d, 3.0d, 2.6d));
        // Different floor (> 2.6 blocks vertical separation) should not be treated as burning.
        assertFalse(NavMeshPathfinder.areaIntersectsCircle(area, 12.0d, 69.0d, 12.0d, 4.0d, 2.6d));
    }

    @Test
    void pathfinderDetoursAroundMolotovPenalizedCorridor() {
        // Two routes from area 1 -> area 4:
        // Direct short corridor through area 2 (burning), or detour through area 3 (safe).
        final NavArea a1 = new NavArea(1, 0, 2, 0, 2, 64.0d, "");
        a1.putConnection(new NavConnection(2, NavLinkType.WALK, 3.0d, 64.0d, 1.5d));
        a1.putConnection(new NavConnection(3, NavLinkType.WALK, 1.5d, 64.0d, 3.0d));

        final NavArea a2 = new NavArea(2, 3, 6, 0, 2, 64.0d, "");
        a2.putConnection(new NavConnection(1, NavLinkType.WALK, 3.0d, 64.0d, 1.5d));
        a2.putConnection(new NavConnection(4, NavLinkType.WALK, 7.0d, 64.0d, 1.5d));

        final NavArea a3 = new NavArea(3, 0, 6, 3, 6, 64.0d, "");
        a3.putConnection(new NavConnection(1, NavLinkType.WALK, 1.5d, 64.0d, 3.0d));
        a3.putConnection(new NavConnection(4, NavLinkType.WALK, 7.0d, 64.0d, 4.0d));

        final NavArea a4 = new NavArea(4, 7, 9, 0, 6, 64.0d, "");
        a4.putConnection(new NavConnection(2, NavLinkType.WALK, 7.0d, 64.0d, 1.5d));
        a4.putConnection(new NavConnection(3, NavLinkType.WALK, 7.0d, 64.0d, 4.0d));

        final NavMesh mesh = new NavMesh("test", List.of(a1, a2, a3, a4));

        // Without fire, shortest route goes through area 2.
        final List<NavMeshPathfinder.PathStep> normalPath = NavMeshPathfinder.findPath(
                mesh, 1.5d, 64.0d, 1.5d, 8.5d, 64.0d, 1.5d, null);
        assertTrue(normalPath.stream().anyMatch(s -> s.areaId() == 2));

        // With molotov penalty on area 2, route detours cleanly through safe area 3.
        final List<NavMeshPathfinder.PathStep> fireSafePath = NavMeshPathfinder.findPath(
                mesh, 1.5d, 64.0d, 1.5d, 8.5d, 64.0d, 1.5d, Map.of(2, 280.0d));
        assertFalse(fireSafePath.isEmpty());
        assertFalse(fireSafePath.stream().anyMatch(s -> s.areaId() == 2));
        assertTrue(fireSafePath.stream().anyMatch(s -> s.areaId() == 3));
        assertEquals(4, fireSafePath.getLast().areaId());
    }

    @Test
    void facingFlashHandlesWrapAroundAngles() {
        assertTrue(AimController.isWithinYawCone(170.0f, -175.0f, 100.0f));
        assertTrue(AimController.isWithinYawCone(-170.0f, 175.0f, 100.0f));
        assertTrue(AimController.isWithinYawCone(0.0f, 95.0f, 100.0f));
        // Looking completely away from the flash detonation point is safe.
        assertFalse(AimController.isWithinYawCone(0.0f, 150.0f, 100.0f));
        assertFalse(AimController.isWithinYawCone(-170.0f, 10.0f, 100.0f));
    }
}
