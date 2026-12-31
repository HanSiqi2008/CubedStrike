// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TacticalPointTest {
    @Test
    void preservesManualDataAcrossRenumbering(@TempDir Path dir) throws Exception {
        var file = dir.resolve("map.nav.json");
        var area = new NavArea(7, 0, 2, 0, 2, 3, "Hall");
        area.flags().add("RAT_SPOT");
        var old = new NavMesh("map", List.of(area));
        old.replacePoints(List.of(new TacticalPoint("HOLD_A", 7, 1, 3, 1, 40, 0, true,
                "CT", 1, 0.8, 20, List.of(8), 8, false)));
        NavMeshCodec.save(old, file);
        var loaded = NavMeshCodec.load(file);
        assertEquals(old.points(), loaded.points());
        var next = new NavMesh("map", List.of(new NavArea(2, 0, 2, 0, 2, 3, "")));
        next.inheritAnnotations(loaded);
        assertEquals("Hall", next.area(2).placeName());
        assertTrue(next.area(2).flags().contains("RAT_SPOT"));
        assertEquals(2, next.points().getFirst().areaId());
        assertTrue(next.points().getFirst().watchAreas().isEmpty());
    }
}
