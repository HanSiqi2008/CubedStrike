// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import org.cubedstrike.bot.nav.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PointCursorTest {
    private static TacticalPoint point(int id, String type) {
        return new TacticalPoint(type,id,1,64,1,90,5,false,"CT",1,1,10,List.of(),-1,false);
    }

    @Test
    void selectsInPanelOrderWrapsAndRestartsOnChange() {
        var a = new NavArea(1,0,2,0,2,64,"");
        var b = new NavArea(2,0,2,0,2,64,"");
        var mesh = new NavMesh("test", List.of(a,b));
        mesh.replacePoints(List.of(point(1,"COVER"), point(2,"HOLD_B"), point(1,"RAT_SPOT")));
        var first = PointCursor.select(mesh,a,null);
        var next = PointCursor.select(mesh,a,first);
        assertEquals(0,first.index());
        assertEquals("RAT_SPOT",next.point().type());
        assertEquals(first,PointCursor.select(mesh,a,next));
        var changed = PointCursor.select(mesh,b,next);
        assertEquals(0,changed.index());
        assertEquals(changed,PointCursor.select(mesh,b,changed));
        assertTrue(first.valid(mesh));
        assertFalse(first.valid(new NavMesh("test", List.of(a,b))));
        mesh.replacePoints(List.of());
        assertFalse(first.valid(mesh));
        assertNull(PointCursor.select(mesh,a,first));
    }
}
