// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TraversalCheckTest {
    @Test
    void lowCeilingRejectsJumpButKeepsDrop() {
        var a = new NavArea(1,0,0,0,0,0,"");
        var b = new NavArea(2,1,1,0,0,1,"");
        var m = new NavMesh("steps", List.of(a,b));
        m.addOrUpdateConnection(1,2,NavLinkType.JUMP,false);
        m.addOrUpdateConnection(2,1,NavLinkType.DROP,false);
        assertEquals(0, TraversalCheck.prune(m, (x,y,z) -> x <= 0.7 || y >= 1));
        assertEquals(1, TraversalCheck.prune(m, (x,y,z) -> y <= 1.1 && (x <= 0.7 || y >= 1)));
        assertTrue(a.connections().isEmpty());
        assertEquals(1, b.connections().size());
        assertEquals(1, TraversalCheck.prune(m, (x,y,z) -> x >= 0.7 || y <= 0.2 || y >= 0.8));
    }
}
