// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import java.util.List;
import org.cubedstrike.bot.nav.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AreaQueryTest {
    @Test
    void picksNearestFloorWithoutNearestAreaFallback() {
        var lower = new NavArea(1, 0, 3, 0, 3, 60, "");
        var upper = new NavArea(2, 0, 3, 0, 3, 64, "Bridge");
        var mesh = new NavMesh("test", List.of(upper, lower));
        var hit = AreaQuery.cast(mesh, 1, 68, 1, 0, -1, 0);
        assertSame(upper, hit.area());
        assertEquals(3.94, hit.distance(), 1e-6);
        assertNull(AreaQuery.cast(mesh, 1, 68, 1, 1, 0, 0));
        assertNull(AreaQuery.cast(mesh, 5, 68, 1, 0, -1, 0));
        assertNull(AreaQuery.cast(mesh, 1, 100, 1, 0, -1, 0));
        assertEquals(1, hit.panels(mesh).size());
        assertTrue(hit.describe(mesh).contains("战术点 0"));
    }

    @Test
    void queryIncludesDirectedEdgesAndOnlyLocalPoints() {
        var a = new NavArea(1, 0, 2, 0, 2, 64, "Mid");
        var b = new NavArea(2, 3, 5, 0, 2, 63, "");
        a.flags().add("STAIR");
        var mesh = new NavMesh("test", List.of(a,b));
        mesh.addOrUpdateConnection(1,2,NavLinkType.DROP,false);
        mesh.replacePoints(List.of(new TacticalPoint("HOLD_B",1,1,64,1,90,0,true,"CT",0.75,0.5,
                16,List.of(2),2,false)));
        var query = AreaQuery.cast(mesh,1,66,1,0,-1,0);
        var panels = query.panels(mesh);
        String chat = query.describe(mesh);
        assertEquals(panels.size() - 1, chat.lines().filter(line -> line.startsWith("§8──")).count());
        assertEquals(2, panels.size());
        assertEquals(String.join("\n§8────────────────────────§r\n", panels), chat);
        assertTrue(panels.getFirst().contains("STAIR") && panels.getFirst().contains("#2 DROP"));
        assertTrue(panels.get(1).contains("HOLD_B") && panels.get(1).contains("手动 CT"));
        assertTrue(panels.get(1).contains("0.75") && panels.get(1).contains("观察区域"));
        String other = AreaQuery.cast(mesh,4,66,1,0,-1,0).describe(mesh);
        assertTrue(other.contains("[1]"));
        assertFalse(other.contains("HOLD_B"));
    }

    @Test
    void utilityReportsBothEndsWithoutCountingTargetsTwice() {
        var from = new NavArea(132, 0, 2, 0, 2, 80, "");
        var to = new NavArea(3, 10, 12, 0, 2, 80, "");
        var mesh = new NavMesh("test", List.of(from, to));
        mesh.replacePoints(List.of(new TacticalPoint("SMOKE_SPOT", 3, 11, 80, 1, 0, 0, false,
                "ANY", 1, 0, 10, List.of(132), -1, true)));
        var source = new AreaQuery(from, 2).panels(mesh);
        assertEquals(1, source.size());
        assertTrue(source.getFirst().contains("战术点 0"));
        assertTrue(source.getFirst().contains("投掷目标 §fSMOKE_SPOT → #3"));
        String target = new AreaQuery(to, 2).describe(mesh);
        assertTrue(target.contains("投掷目标 #3"));
        assertTrue(target.contains("投掷来源") && target.contains("[132]"));
    }

    @Test
    void oneFrameWinsWhenStatesOverlap() {
        assertEquals(AreaQuery.Frame.FOCUSED, AreaQuery.frame(4,4,true,4));
        assertEquals(AreaQuery.Frame.FOCUSED, AreaQuery.frame(4,4,false,4));
        assertEquals(AreaQuery.Frame.SELECTED, AreaQuery.frame(4,3,true,4));
        assertEquals(AreaQuery.Frame.QUERIED, AreaQuery.frame(4,3,false,4));
        assertEquals(AreaQuery.Frame.NEIGHBOR, AreaQuery.frame(4,3,false,-1));
    }

    @Test
    void cardsAreCenteredBelowAreaWithRoomBetweenNeighbors() {
        var main = AreaQuery.layout(0, 4, "area");
        assertTrue(main.up() > 0 && main.scale() > 0.075);
        for (int count = 2; count <= 12; count++) {
            var first = AreaQuery.layout(1, count, "");
            var last = AreaQuery.layout(count - 1, count, "");
            assertEquals(-first.right(), last.right(), 1e-6);
            assertTrue(first.up() < 0);
            if (count > 2) {
                var second = AreaQuery.layout(2, count, "");
                double gutter = second.right() - first.right() - first.width() * first.scale() * 0.025;
                assertTrue(gutter > 0 && gutter < 0.02);
            }
        }
    }
}
