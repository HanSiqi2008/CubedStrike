// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.*;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AttackPlanTest {
    @Test void escortsExcludeCarrierRegardlessOfSlotOrder() {
        UUID c = new UUID(0,1), a = new UUID(0,2), b = new UUID(0,3), d = new UUID(0,4);
        var team = List.of(b,d,c,a);
        assertTrue(AttackPlan.escort(a,c,team));
        assertTrue(AttackPlan.escort(b,c,team));
        assertFalse(AttackPlan.escort(c,c,team));
        assertFalse(AttackPlan.escort(d,c,team));
        assertEquals(0,AttackPlan.initial(0,2,2).site());
        assertEquals(1,AttackPlan.initial(0,3,2).site());
    }

    @Test void plantOnReachableFloorInsideZoneAndSkipFailedSite() {
        var mesh = new NavMesh("test",List.of(new NavArea(1,0,1,0,1,0,""),
                new NavArea(2,10,11,0,1,0,""),new NavArea(3,10,11,0,1,6,"")));
        var start = new BotPosition(1,0,1);
        var zone = new BotPosition(11,6,1);
        var failed = new FailedGoals();
        failed.advance(mesh,1);
        assertNull(AttackPlan.plantPosition(mesh,start,zone,2,failed));
        mesh.addOrUpdateConnection(1,2,NavLinkType.WALK,false);
        var target = AttackPlan.plantPosition(mesh,start,zone,2,failed);
        assertEquals(new BotPosition(11,0,1),target);
        failed.reject(target);
        assertNull(AttackPlan.plantPosition(mesh,start,zone,2,failed));
    }
}
