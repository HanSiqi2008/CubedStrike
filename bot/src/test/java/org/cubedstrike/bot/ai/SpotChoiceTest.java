// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import java.util.UUID;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SpotChoiceTest {
    private TacticalPoint point(String type, float yaw) {
        return new TacticalPoint(type,1,0.5,0,0.5,yaw,0,false,"ANY",0.9,0.5,30,List.of(),-1,true);
    }

    @Test void sharedPositionPreservesRoleAndReservesSameSpace() {
        var mesh = new NavMesh("test", List.of(new NavArea(1,0,0,0,0,0,"")));
        mesh.replacePoints(List.of(point("SNIPER_SPOT",0),point("RAT_SPOT",180)));
        var front = SpotChoice.of(mesh,mesh.findFlagClusters("SNIPER_SPOT").getFirst());
        var rear = SpotChoice.of(mesh,mesh.findFlagClusters("RAT_SPOT").getFirst());
        assertEquals(front.locationKey("test","CT"),rear.locationKey("test","CT"));
        assertEquals(180f,rear.anchor().yaw());
        var self = player(10);
        var threat = new BotPosition(0,0,-15);
        assertTrue(rear.score(self,List.of(),null,threat) > front.score(self,List.of(),null,threat));
        assertTrue(front.score(self,List.of(player(4)),null,null) < rear.score(self,List.of(player(4)),null,null));
        assertEquals(Double.NEGATIVE_INFINITY,front.score(self,List.of(player(1)),null,null));
    }

    private BotPlayerSnapshot player(double x) {
        return new BotPlayerSnapshot(UUID.randomUUID(),"test","CT",true,false,true,0,x,0,0,0,0,false);
    }
}
