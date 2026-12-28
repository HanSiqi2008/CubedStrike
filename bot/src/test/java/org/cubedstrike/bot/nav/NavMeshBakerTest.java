// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class NavMeshBakerTest {

    @Test
    void bakesFlatRoomWithStepAndFindsPath(@TempDir final Path tempDir) throws Exception {
        // 0..9 x 0..5 at y=64.0, plus a raised step 10..13 x 0..5 at y=65.0.
        final NavMeshBaker.WalkabilitySampler sampler = (x, y, z) -> {
            if (z < 0 || z > 5) {
                return NavMeshBaker.SampledCell.BLOCKED;
            }
            if (x >= 0 && x <= 9 && y == 64) {
                return NavMeshBaker.SampledCell.walkable(64.0d);
            }
            if (x >= 10 && x <= 13 && y == 65) {
                return NavMeshBaker.SampledCell.walkable(65.0d);
            }
            return NavMeshBaker.SampledCell.BLOCKED;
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
                mesh, 1.5, 64.0, 2.5, 12.5, 65.0, 2.5, null);
        assertFalse(path.isEmpty(), "Path should cross the 1-block jump step");
        assertTrue(path.stream().anyMatch(step -> step.linkType() == NavLinkType.JUMP),
                "Path should include a JUMP link onto y=65");

        // Verify compact JSON codec round-trip (no pretty-print newlines).
        final Path file = tempDir.resolve("test_arena.nav.json");
        NavMeshCodec.save(mesh, file);
        final String raw = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(raw.contains("\n"), "Expected compact JSON without pretty-print newlines");

        final NavMesh reloaded = NavMeshCodec.load(file);
        assertEquals(mesh.areaCount(), reloaded.areaCount());
        assertNotNull(reloaded.findNearestArea(12.5, 65.0, 2.5));
    }

    @Test
    void supportsAreaAndConnectionCrudAndAutoBackup(@TempDir final Path tempDir) throws Exception {
        final NavMesh mesh = new NavMesh("crud_arena", List.of());
        final NavArea a = mesh.createArea(0, 3, 0, 3, 64.0d, "SITE_A");
        final NavArea b = mesh.createArea(4, 7, 0, 3, 65.0d, "LONG");

        assertTrue(mesh.addOrUpdateConnection(a.id(), b.id(), NavLinkType.JUMP, true));
        assertEquals(NavLinkType.JUMP, a.connectionTo(b.id()).orElseThrow().type());
        assertEquals(NavLinkType.JUMP, b.connectionTo(a.id()).orElseThrow().type());

        assertTrue(mesh.updateConnectionType(b.id(), a.id(), NavLinkType.DROP));
        assertEquals(NavLinkType.DROP, b.connectionTo(a.id()).orElseThrow().type());

        assertTrue(mesh.updateConnectionPortal(a.id(), b.id(), 4.0d, 65.0d, 1.5d));
        assertEquals(1.5d, a.connectionTo(b.id()).orElseThrow().portalZ());

        // Deleting B cascades removal of A -> B.
        assertTrue(mesh.deleteArea(b.id()));
        assertNull(mesh.area(b.id()));
        assertTrue(a.connectionTo(b.id()).isEmpty());

        // Verify auto-backup creates a timestamped copy in backups/.
        final Path navFile = tempDir.resolve("crud_arena.nav.json");
        NavMeshCodec.save(mesh, navFile);
        final Optional<Path> backup = NavMeshCodec.backupIfExists(
                navFile, tempDir.resolve("backups"), "crud_arena");
        assertTrue(backup.isPresent());
        assertTrue(Files.isRegularFile(backup.get()));
    }

    @Test
    void doesNotPhaseThroughSolidWallToLowerGroundOutsideMap() {
        final NavMeshBaker.WalkabilitySampler sampler = new NavMeshBaker.WalkabilitySampler() {
            @Override
            public NavMeshBaker.SampledCell sample(final int x, final int y, final int z) {
                if (z < 0 || z > 3) {
                    return NavMeshBaker.SampledCell.BLOCKED;
                }
                if (x >= 0 && x <= 3 && y == 64) {
                    return NavMeshBaker.SampledCell.walkable(64.0d);
                }
                if (x >= 4 && x <= 8 && y == 61) {
                    return NavMeshBaker.SampledCell.walkable(61.0d);
                }
                return NavMeshBaker.SampledCell.BLOCKED;
            }

            @Override
            public boolean isPassable(final int x, final int y, final int z) {
                if (x == 4 && (y == 64 || y == 65)) {
                    return false;
                }
                return true;
            }
        };

        final NavMesh mesh = NavMeshBaker.bake(
                "walled_arena",
                List.of(new NavMeshBaker.SeedPoint(1, 64, 1)),
                sampler,
                1000
        );

        assertEquals(1, mesh.areaCount(), "Flood fill must not phase through wall at x=4");
        assertTrue(mesh.areas().stream().allMatch(a -> a.maxX() <= 3 && a.y() == 64.0d));
    }

    @Test
    void bottomSlabCannotJumpToTwoBlockHighSurfaceButCanWalkToOneBlockSurface() {
        // x in [0..2]: bottom slab at y=0..0.5 -> cellY=1, surfaceY=0.5
        // x in [3..4]: full block at y=1 -> cellY=2, surfaceY=2.0 (deltaY = +1.5 > 1.25 -> UNREACHABLE!)
        // x in [-2..-1]: full block at y=0 -> cellY=1, surfaceY=1.0 (deltaY = +0.5 <= 0.6 -> WALK!)
        final NavMeshBaker.WalkabilitySampler sampler = (x, y, z) -> {
            if (z != 0) {
                return NavMeshBaker.SampledCell.BLOCKED;
            }
            if (x >= 0 && x <= 2 && y == 1) {
                return NavMeshBaker.SampledCell.walkable(0.5d);
            }
            if (x >= 3 && x <= 4 && y == 2) {
                return NavMeshBaker.SampledCell.walkable(2.0d);
            }
            if (x >= -2 && x <= -1 && y == 1) {
                return NavMeshBaker.SampledCell.walkable(1.0d);
            }
            return NavMeshBaker.SampledCell.BLOCKED;
        };

        final NavMesh mesh = NavMeshBaker.bake(
                "slab_test",
                List.of(new NavMeshBaker.SeedPoint(1, 1, 0)),
                sampler,
                1000
        );

        // Must have reached x in [-2..-1] (y=1.0) and x in [0..2] (y=0.5), NOT x in [3..4] (y=2.0).
        assertEquals(2, mesh.areaCount());
        assertTrue(mesh.areas().stream().noneMatch(a -> a.y() == 2.0d),
                "Bottom slab (0.5) must NOT jump 1.5 blocks to surface y=2.0");

        final NavArea slabArea = mesh.findNearestArea(1.5, 0.5, 0.5);
        final NavArea fullArea = mesh.findNearestArea(-1.5, 1.0, 0.5);
        assertNotNull(slabArea);
        assertNotNull(fullArea);
        assertEquals(0.5d, slabArea.y());
        assertEquals(1.0d, fullArea.y());
        assertEquals(NavLinkType.WALK, slabArea.connectionTo(fullArea.id()).orElseThrow().type(),
                "0.5 -> 1.0 step-up should be WALK, not JUMP");
    }

    @Test
    void stairsUseWalkLinkAndOptimizeMergesIdenticalEdgeAreas() {
        // Staircase stepping up 1 block per step: x=0 (y=64), x=1 (y=65, stair), x=2 (y=66, stair)
        final NavMeshBaker.WalkabilitySampler sampler = (x, y, z) -> {
            if (z != 0) {
                return NavMeshBaker.SampledCell.BLOCKED;
            }
            if (x == 0 && y == 64) {
                return NavMeshBaker.SampledCell.walkable(64.0d, false, false);
            }
            if (x == 1 && y == 65) {
                return NavMeshBaker.SampledCell.walkable(65.0d, true, false);
            }
            if (x == 2 && y == 66) {
                return NavMeshBaker.SampledCell.walkable(66.0d, true, false);
            }
            return NavMeshBaker.SampledCell.BLOCKED;
        };

        final NavMesh stairMesh = NavMeshBaker.bake(
                "stair_test",
                List.of(new NavMeshBaker.SeedPoint(0, 64, 0)),
                sampler,
                1000
        );
        final NavArea a0 = stairMesh.findNearestArea(0.5, 64.0, 0.5);
        final NavArea a1 = stairMesh.findNearestArea(1.5, 65.0, 0.5);
        final NavArea a2 = stairMesh.findNearestArea(2.5, 66.0, 0.5);
        assertEquals(NavLinkType.WALK, a0.connectionTo(a1.id()).orElseThrow().type());
        assertEquals(NavLinkType.WALK, a1.connectionTo(a2.id()).orElseThrow().type());

        // Optimize merges two adjacent 4x4 areas sharing exact X-span into one 4x8 area.
        final NavMesh optMesh = new NavMesh("opt_test", List.of());
        final NavArea r1 = optMesh.createArea(0, 3, 0, 3, 64.0d, "");
        final NavArea r2 = optMesh.createArea(0, 3, 4, 7, 64.0d, "");
        final NavArea r3 = optMesh.createArea(4, 7, 4, 7, 64.0d, "");
        optMesh.addOrUpdateConnection(r1.id(), r2.id(), NavLinkType.WALK, true);
        optMesh.addOrUpdateConnection(r2.id(), r3.id(), NavLinkType.WALK, true);

        final int merges = optMesh.optimize(16);
        assertEquals(1, merges);
        assertEquals(2, optMesh.areaCount());
        assertTrue(r1.connectionTo(r3.id()).isPresent(), "Connections must remap to merged area");
        assertTrue(r3.connectionTo(r1.id()).isPresent(), "Inbound connections must remap to merged area");
    }

    @Test
    void partitionsRectilinearPolygonsIntoMinimumRectangles() {
        // 1. L-shape (6x6 minus 3x3 corner): minimum = 2 rectangles.
        final java.util.Set<Long> lShape = new java.util.HashSet<>();
        for (int x = 0; x < 6; x++) {
            for (int z = 0; z < 6; z++) {
                if (x >= 3 && z >= 3) continue;
                lShape.add(RectilinearPartitioner.packXZ(x, z));
            }
        }
        assertEquals(2, RectilinearPartitioner.partitionAll(lShape, null).size(),
                "L-shape should partition into exactly 2 rectangles");

        // 2. H-shape (two 2x6 vertical pillars connected by a 4x2 bar): minimum = 3 rectangles.
        final java.util.Set<Long> hShape = new java.util.HashSet<>();
        for (int z = 0; z < 6; z++) {
            for (int x = 0; x < 2; x++) hShape.add(RectilinearPartitioner.packXZ(x, z));
            for (int x = 6; x < 8; x++) hShape.add(RectilinearPartitioner.packXZ(x, z));
        }
        for (int x = 2; x < 6; x++) {
            for (int z = 2; z < 4; z++) hShape.add(RectilinearPartitioner.packXZ(x, z));
        }
        assertEquals(3, RectilinearPartitioner.partitionAll(hShape, null).size(),
                "H-shape should partition into exactly 3 rectangles");

        // 3. Two disconnected same-Y rooms: must stay 2 separate rectangles (never merged).
        final java.util.Set<Long> twoRooms = new java.util.HashSet<>();
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                twoRooms.add(RectilinearPartitioner.packXZ(x, z));
                twoRooms.add(RectilinearPartitioner.packXZ(x + 10, z));
            }
        }
        assertEquals(2, RectilinearPartitioner.partitionAll(twoRooms, null).size(),
                "Disconnected same-Y rooms must remain separate");

        // 4. 5x5 room with 1x1 center pillar hole: 4 rectangles.
        final java.util.Set<Long> withHole = new java.util.HashSet<>();
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                if (x == 2 && z == 2) continue;
                withHole.add(RectilinearPartitioner.packXZ(x, z));
            }
        }
        assertEquals(4, RectilinearPartitioner.partitionAll(withHole, null).size(),
                "Room with 1x1 pillar hole should partition into 4 rectangles");
    }
}
