// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import java.util.UUID;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DefenseTest {
    private BotPlayerSnapshot player(int id, double x, float yaw) {
        return new BotPlayerSnapshot(new UUID(0,id),"CT","CT",true,false,true,0,x,0,0,yaw,0,false);
    }
    @Test void oneDefenderCanRotateWithoutAbandoningBothSites() {
        var a = new BotPosition(0,0,0);
        var b = new BotPosition(65,0,0);
        var sites = List.of(a,b);
        var near = player(2,4,0);
        var far = player(1,2,0);
        var pair = List.of(near,far);
        assertNull(Defense.uncoveredSite(near,List.of(near),sites));
        assertNull(Defense.uncoveredSite(far,pair,sites));
        assertEquals(b,Defense.uncoveredSite(near,pair,sites));
        assertNull(Defense.uncoveredSite(near,List.of(near,far,player(3,60,0)),sites));
        assertTrue(Defense.crowded(near,pair));
        assertFalse(Defense.crowded(far,pair));
        assertFalse(Defense.crowded(near,List.of(player(1,3,180))));
        assertTrue(Defense.supported(far,near,b));
        assertFalse(Defense.supported(near,far,b));
    }
}
