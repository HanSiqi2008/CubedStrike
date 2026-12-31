// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TacticalAnalyzerTest {
    static NavMesh corridor() {
        var a = new NavArea(1, 0, 0, 0, 0, 0, "");
        var b = new NavArea(2, 10, 10, 0, 0, 0, "");
        var c = new NavArea(3, 20, 20, 0, 0, 0, "");
        a.flags().add("T_SPAWN");
        c.flags().add("CT_SPAWN");
        c.flags().add("BOMB_SITE");
        c.setPlaceName("SITE_A");
        var mesh = new NavMesh("test", List.of(a,b,c));
        mesh.addOrUpdateConnection(1,2,NavLinkType.WALK,true);
        mesh.addOrUpdateConnection(2,3,NavLinkType.WALK,true);
        return mesh;
    }

    @Test
    void adjacentTilesRejoiningDoNotCreateAnExtraBranch() {
        var a = new NavArea(1,0,1,0,0,0,"");
        var mesh = new NavMesh("split", List.of(a,new NavArea(2,0,0,1,1,0,""),
                new NavArea(3,1,1,1,1,0,""),new NavArea(4,0,1,-1,-1,0,"")));
        for (int i=2; i<=4; i++) mesh.addOrUpdateConnection(1,i,NavLinkType.WALK,true);
        assertEquals(3,TacticalAnalyzer.branches(mesh,a));
        mesh.addOrUpdateConnection(2,3,NavLinkType.WALK,true);
        assertEquals(2,TacticalAnalyzer.branches(mesh,a));
    }

    @Test
    void contestedNarrowPassAndCover() {
        var mesh = corridor();
        org.cubedstrike.bot.ai.BallisticSolver.SegmentCollision walls =
                (x,y,z,u,v,w) -> Math.abs(w - 0.5) >= 1 || Math.abs(u - x) > 14;
        var messages = new java.util.ArrayList<String>();
        var points = TacticalAnalyzer.analyze(mesh, walls, messages::add);
        assertEquals(5, messages.size());
        for (String type : List.of("CHOKE_POINT","ENCOUNTER","COVER","HOLD_A","SMOKE_SPOT","HE_SPOT")) {
            assertTrue(points.stream().anyMatch(p -> p.type().equals(type) && p.areaId()==2), type);
        }
        assertEquals(3,points.stream().filter(p -> p.type().equals("CHOKE_POINT"))
                .findFirst().orElseThrow().watchAreas().getFirst());
        mesh.replacePoints(points);
        assertTrue(points.stream().noneMatch(p -> p.type().equals("RAT_SPOT")),
                "An exposed straight corridor is not a blind corner");
        var cluster = mesh.findFlagClusters("HOLD_A").getFirst();
        assertEquals("HOLD_A", mesh.anchor(cluster.colorId()).type());
        assertTrue(mesh.choke(mesh.area(2)));
        assertFalse(mesh.area(2).flags().contains("RAT_SPOT"));
        assertEquals(points,TacticalAnalyzer.analyze(mesh,walls));
        assertEquals(2, points.stream().filter(p -> p.type().equals("HE_SPOT")).findFirst().orElseThrow().watchAreas().size());
        assertTrue(TacticalAnalyzer.analyze(mesh,(x,y,z,u,v,w) -> false).stream()
                .noneMatch(p -> p.type().equals("CHOKE_POINT") || p.type().equals("ENCOUNTER")));
        assertTrue(TacticalAnalyzer.analyze(mesh,(x,y,z,u,v,w) -> true).isEmpty());
    }

    @Test
    void detectsLostSiteEvenWhenOtherTeamCanStillReachIt() {
        var mesh = corridor();
        assertTrue(TacticalAnalyzer.reachableSites(mesh, "T_SPAWN").contains("SITE_A"));
        mesh.removeConnection(2,3,false);
        assertTrue(TacticalAnalyzer.reachableSites(mesh, "T_SPAWN").isEmpty());
        assertEquals(0,TacticalAnalyzer.unreachableCount(mesh));
        mesh.removeConnection(1,2,false);
        mesh.removeConnection(3,2,false);
        assertEquals(1,TacticalAnalyzer.unreachableCount(mesh));
    }

    @Test
    void respectsOneWayAndAvoid() {
        var mesh = corridor();
        mesh.removeConnection(2,1,false);
        assertFalse(TacticalAnalyzer.arrivals(mesh,"CT_SPAWN").containsKey(1));
        mesh.area(2).flags().add("AVOID");
        assertTrue(TacticalAnalyzer.analyze(mesh,(x,y,z,u,v,w) -> false).isEmpty());
    }
}
