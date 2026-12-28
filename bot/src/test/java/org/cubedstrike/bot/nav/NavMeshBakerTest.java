// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class NavMeshBakerTest {

    @Test
    void bakesFlatRoomWithStepAndFindsPath(@TempDir final Path tempDir) throws Exception {
        // 0..9 x 0..5 at y=64, plus a raised step 10..13 x 0..5 at y=65.
        final NavMeshBaker.WalkabilitySampler sampler = (x, y, z) -> {
            if (z < 0 || z > 5) {
                return NavMeshBaker.CellType.BLOCKED;
            }
            if (x >= 0 && x <= 9 && y == 64) {
                return NavMeshBaker.CellType.WALKABLE;
            }
            if (x >= 10 && x <= 13 && y == 65) {
                return NavMeshBaker.CellType.WALKABLE;
            }
            return NavMeshBaker.CellType.BLOCKED;
        };

        final NavMesh mesh = NavMeshBaker.bake(
                "test_arena",
                List.of(new NavMeshBaker.SeedPoint(1, 64, 2)),
                sampler,
                1000
        );

        assertTrue(mesh.areaCount() >= 2 && mesh.areaCount() <= 8,
                "Expected merged rectangular areas, got " + mesh.areaCount());

        final List<NavMeshPathfinder.PathStep> path = NavMeshPathfinder.findPath(
                mesh, 1.5, 64, 2.5, 12.5, 65, 2.5, null);
        assertFalse(path.isEmpty(), "Path should cross the 1-block jump step");
        assertTrue(path.stream().anyMatch(step -> step.linkType() == NavLinkType.JUMP),
                "Path should include a JUMP link onto y=65");

        // Verify JSON codec round-trip.
        final Path file = tempDir.resolve("test_arena.nav.json");
        NavMeshCodec.save(mesh, file);
        final NavMesh reloaded = NavMeshCodec.load(file);
        assertEquals(mesh.areaCount(), reloaded.areaCount());
        assertNotNull(reloaded.findNearestArea(12.5, 65, 2.5));
    }
}
