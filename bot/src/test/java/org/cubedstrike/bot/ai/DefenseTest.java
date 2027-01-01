// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import org.cubedstrike.bot.nav.*;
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
        var roster = new Defense.Roster();
        roster.update(near.uuid(),10,true,null);
        roster.update(far.uuid(),10,true,null);
        assertNull(roster.uncoveredSite(near,List.of(near),sites,null,10));
        assertNull(roster.uncoveredSite(far,pair,sites,null,10));
        assertEquals(b,roster.uncoveredSite(near,pair,sites,null,10));
        assertNull(roster.uncoveredSite(near,List.of(near,far,player(3,60,0)),sites,null,10));
        assertTrue(Defense.crowded(near,pair));
        assertFalse(Defense.crowded(far,pair));
        assertFalse(Defense.crowded(near,List.of(player(1,3,180))));
        assertTrue(Defense.supported(far,near,b));
        assertFalse(Defense.supported(near,far,b));
    }
    @Test void routeAndTaskTakePriorityOverStraightLineProximity() {
        var a = new BotPosition(1,0,0.5);
        var b = new BotPosition(60,0,0.5);
        var sites = List.of(a,b);
        var mesh = new NavMesh("test",List.of(new NavArea(1,0,2,0,0,0,""),
                new NavArea(2,3,5,0,0,0,""),new NavArea(3,59,61,0,0,0,""),
                new NavArea(4,3,5,50,51,0,"")));
        mesh.addOrUpdateConnection(1,2,NavLinkType.WALK,false);
        mesh.addOrUpdateConnection(2,4,NavLinkType.WALK,false);
        mesh.addOrUpdateConnection(4,3,NavLinkType.WALK,false);
        mesh.addOrUpdateConnection(1,3,NavLinkType.WALK,false);
        var far = player(1,1,0);
        var near = player(2,4,0);
        var backup = player(3,2,0);
        var team = List.of(far,near,backup);
        var roster = new Defense.Roster();
        roster.update(near.uuid(),10,true,null);
        roster.update(far.uuid(),10,true,null);
        assertEquals(b,roster.uncoveredSite(far,team,sites,mesh,10));
        roster.update(far.uuid(),10,false,null);
        assertEquals(b,roster.uncoveredSite(near,team,sites,mesh,10));
        roster.update(far.uuid(),10,false,b);
        assertNull(roster.uncoveredSite(near,team,sites,mesh,10));
        roster.update(far.uuid(),10,false,null);
        mesh.removeConnection(2,4,false);
        assertNull(roster.uncoveredSite(near,team,sites,mesh,10));
    }
}
