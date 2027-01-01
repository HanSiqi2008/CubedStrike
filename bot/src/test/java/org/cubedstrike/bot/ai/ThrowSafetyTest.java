// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.FunnelSmoother.SmoothWaypoint;
import org.cubedstrike.bot.nav.NavLinkType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ThrowSafetyTest {
    @Test void retriesAreBoundedAndOnlyUncommittedThrowsYieldToContact() {
        assertFalse(ThrowSafety.shouldAbort(1,17,false,0,false,false));
        assertTrue(ThrowSafety.shouldAbort(5,17,false,0,false,false));
        assertTrue(ThrowSafety.shouldAbort(40,17,true,0,false,false));
        assertTrue(ThrowSafety.shouldAbort(12,24,true,11,true,false));
        assertFalse(ThrowSafety.shouldAbort(12,24,true,11,true,true));
        assertFalse(ThrowSafety.shouldAbort(19,24,true,18,true,false));
    }

    @Test void protectThrowerAndUpcomingRoute() {
        var start = new BotPosition(0, 0, 0);
        var bend = List.of(new SmoothWaypoint(16, 0, 0, NavLinkType.WALK, 2));
        var goal = new BotPosition(16, 0, 18);
        for (String item : List.of("m67", "flash", "molotov"))
            assertFalse(ThrowSafety.safe(item, start, start, bend, 0, goal));
        assertFalse(ThrowSafety.safe("molotov", start, new BotPosition(16,0,9), bend, 0, goal));
        assertTrue(ThrowSafety.safe("molotov", start, new BotPosition(16,6,9), bend, 0, goal));
        assertFalse(ThrowSafety.safe("m67", start, new BotPosition(12,0,0), bend, 0, goal));
        assertTrue(ThrowSafety.safe("m67", start, new BotPosition(-12,0,0), bend, 0, goal));
        assertTrue(ThrowSafety.safe("smoke", start, start, bend, 0, goal));
    }
}
