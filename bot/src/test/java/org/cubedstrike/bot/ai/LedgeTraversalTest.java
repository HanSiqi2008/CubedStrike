// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.bot.nav.FunnelSmoother;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavLinkType;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.cubedstrike.bot.ai.LedgeTraversal.Phase.*;
import static org.cubedstrike.bot.nav.NavLinkType.*;
import static org.junit.jupiter.api.Assertions.*;

class LedgeTraversalTest {
    private final LedgeTraversal ledge = new LedgeTraversal();

    @Test
    void walkPrefixNeverRequiresWalkingToDestinationHeightBeforeCrossing() {
        for (NavLinkType type : List.of(JUMP, DROP)) {
            double y = type == DROP ? 60 : 65;
            var portals = List.of(
                    new FunnelSmoother.Portal(2, 0, 2, 2, 64, WALK, 2, 1, 1, 3, 1),
                    new FunnelSmoother.Portal(4, 1, 4, 1, y, type, 3, 3, 1, 5, 1));
            var path = FunnelSmoother.smooth(1, 64, 1, portals, 5, y, 1, 3);
            assertEquals(type, path.getFirst().linkType());
            assertEquals(WALK, path.getLast().linkType());
            assertEquals(5, path.getLast().x());
        }
    }

    @Test
    void dropCrossesWithoutTakeoffThenWaitsForGround() {
        assertEquals(CROSS, ledge.begin(DROP, 1, true, false, -4, 1.2, 4.5, 1));
        assertTrue(ledge.correctionX(4.1, 0) > 0);
        assertEquals(AIR, ledge.advance(2, false, false));
        assertEquals(AIR, ledge.advance(9, false, true));
        assertEquals(LANDED, ledge.advance(12, true, true));
        assertFalse(ledge.committed());
    }

    @Test
    void gapJumpWaitsForEdgeAndDoesNotRepeatTakeoff() {
        assertEquals(APPROACH, ledge.begin(JUMP, 0, true, false, 0, 1.25, 3, 1));
        assertEquals(TAKEOFF, ledge.begin(JUMP, 1, true, true, 0, 1.1, 3, 1));
        assertEquals(CROSS, ledge.advance(2, true, false));
        assertEquals(AIR, ledge.advance(3, false, false));
        assertEquals(LANDED, ledge.advance(12, true, true));
        ledge.reset();
        assertEquals(CROSS, ledge.begin(DROP, 13, true, true, -2, 1, 4, 1));
    }

    @Test
    void narrowLandingNeedsSupportAndAllowsRimCorrection() {
        var area = new NavArea(1, 4, 4, 0, 0, 65, "");
        assertFalse(LedgeTraversal.landed(area, 4.5, 65, 0.5, false));
        assertFalse(LedgeTraversal.landed(area, 4.5, 64.4, 0.5, true));
        assertFalse(LedgeTraversal.landed(area, 4.01, 65, 0.5, true));
        assertTrue(LedgeTraversal.landed(area, 4.3, 65, 0.5, true));
        assertEquals(TAKEOFF, ledge.begin(JUMP, 0, true, false, 1, 1.2, 4.5, 0.5));
        assertEquals(AIR, ledge.advance(2, false, false));
        assertTrue(ledge.correctionX(4.45, 0.25) < 0);
        assertEquals(CROSS, ledge.advance(12, true, false));
        assertEquals(LANDED, ledge.advance(14, true, true));
    }

    @Test
    void blockedTakeoffAndMissedLandingReleaseMovement() {
        ledge.begin(JUMP, 0, true, false, 1, 1, 1, 0);
        assertEquals(FAILED, ledge.advance(11, true, false));
        assertFalse(ledge.committed());
        ledge.reset();
        ledge.begin(DROP, 12, true, true, -2, 1, 1, 0);
        ledge.advance(13, false, false);
        ledge.advance(21, true, false);
        assertEquals(FAILED, ledge.advance(26, true, false));
    }
}
