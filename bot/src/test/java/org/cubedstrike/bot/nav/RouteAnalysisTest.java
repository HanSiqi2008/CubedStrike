// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RouteAnalysisTest {
    @Test
    void openRectangleAndSingleWallAreNotGates() {
        var mesh = TacticalAnalyzerTest.corridor();
        assertTrue(RouteAnalysis.build(mesh,(x,y,z,u,v,w) -> false).gates.isEmpty());
        assertTrue(RouteAnalysis.build(mesh,(x,y,z,u,v,w) -> w > 1).gates.isEmpty());
        var narrow = RouteAnalysis.build(mesh,(x,y,z,u,v,w) -> Math.abs(w-0.5) >= 1);
        assertEquals(2, narrow.gates.get(2).width());
        mesh.area(2).flags().add("AVOID");
        assertTrue(RouteAnalysis.build(mesh,(x,y,z,u,v,w) -> Math.abs(w-0.5) >= 1).gates.isEmpty());
    }
}
