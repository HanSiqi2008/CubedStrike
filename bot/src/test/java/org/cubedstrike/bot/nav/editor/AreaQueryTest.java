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
        assertTrue(hit.describe(mesh, false).contains("战术点 0"));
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
        String preview = query.describe(mesh,false);
        String chat = query.describe(mesh,true);
        assertTrue(preview.contains("STAIR") && preview.contains("HOLD_B"));
        assertTrue(chat.contains("#2 DROP") && chat.contains("手动 CT") && chat.contains("0.75"));
        String other = AreaQuery.cast(mesh,4,66,1,0,-1,0).describe(mesh,true);
        assertTrue(other.contains("[1]"));
        assertFalse(other.contains("HOLD_B"));
    }
}
