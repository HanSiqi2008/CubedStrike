// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecentTrailTest {
    @Test void ignoreApproachUntilItGoesStale() {
        var trail = new RecentTrail();
        for (int z=0; z<=6; z++) trail.record(0,64,z,z*4);
        assertTrue(trail.behind(0,64,6,179));
        assertFalse(trail.behind(0,64,6,90));
        assertFalse(trail.behind(0,64,6,0));
        assertFalse(trail.behind(0,69,6,180));
        trail.record(0,64,6,150);
        assertFalse(trail.behind(0,64,6,180));
    }
}
