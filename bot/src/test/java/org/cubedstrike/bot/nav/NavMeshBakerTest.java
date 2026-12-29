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

    @Test
    void bombSiteZonesArePartitionedIndependently() {
        final NavMeshBaker.WalkabilitySampler flatFloor = (x, y, z) ->
                (y == 0 && x >= 0 && x < 10 && z >= 0 && z < 10)
                        ? NavMeshBaker.SampledCell.walkable(0.0d)
                        : NavMeshBaker.SampledCell.BLOCKED;
        final List<NavMeshBaker.BombSiteZone> sites = List.of(
                new NavMeshBaker.BombSiteZone(2.5d, 0.0d, 2.5d, 1.8d, "SITE_A"));
        final NavMesh mesh = NavMeshBaker.bake(
                "site_test",
                List.of(new NavMeshBaker.SeedPoint(5, 0, 5)),
                flatFloor,
                1000,
                sites);

        final List<NavArea> siteAreas = mesh.areas().stream()
                .filter(a -> a.flags().contains("BOMB_SITE"))
                .toList();
        assertFalse(siteAreas.isEmpty(), "Expected dedicated BOMB_SITE NavAreas");
        for (final NavArea area : siteAreas) {
            assertEquals("SITE_A", area.placeName());
            for (int x = area.minX(); x <= area.maxX(); x++) {
                for (int z = area.minZ(); z <= area.maxZ(); z++) {
                    final double dx = (x + 0.5d) - 2.5d;
                    final double dz = (z + 0.5d) - 2.5d;
                    assertTrue(dx * dx + dz * dz <= 1.8d * 1.8d + 1e-6d,
                            "Every cell inside a BOMB_SITE area must lie strictly inside plant radius");
                }
            }
        }
        final NavArea outside = mesh.findNearestArea(8.5d, 0.0d, 8.5d);
        assertNotNull(outside);
        assertFalse(outside.flags().contains("BOMB_SITE"),
                "Outside area must not inherit BOMB_SITE flag");
    }

    @Test
    void ladderColumnCreatesBidirectionalLadderLinks() {
        // Bottom platform at y=0 (x=0..3, z=0..3), upper platform at y=5 (x=1..4, z=0..3),
        // connected ONLY by a ladder column at (x=0, z=1, y=0..4).
        final NavMeshBaker.WalkabilitySampler sampler = new NavMeshBaker.WalkabilitySampler() {
            @Override
            public NavMeshBaker.SampledCell sample(final int x, final int y, final int z) {
                if (y == 0 && x >= 0 && x <= 3 && z >= 0 && z <= 3) {
                    return NavMeshBaker.SampledCell.walkable(0.0d);
                }
                if (y == 5 && x >= 1 && x <= 4 && z >= 0 && z <= 3) {
                    return NavMeshBaker.SampledCell.walkable(5.0d);
                }
                return NavMeshBaker.SampledCell.BLOCKED;
            }

            @Override
            public boolean isClimbable(final int x, final int y, final int z) {
                return x == 0 && z == 1 && y >= 0 && y <= 4;
            }
        };

        final NavMesh mesh = NavMeshBaker.bake(
                "ladder_test",
                List.of(new NavMeshBaker.SeedPoint(2, 0, 2)),
                sampler,
                1000);

        final NavArea bottom = mesh.findNearestArea(2.5d, 0.0d, 2.5d);
        final NavArea top = mesh.findNearestArea(3.5d, 5.0d, 2.5d);
        assertNotNull(bottom);
        assertNotNull(top);
        assertTrue(bottom.id() != top.id(), "Bottom and top platforms must be distinct areas");
        assertEquals(0.0d, bottom.y(), 0.01d);
        assertEquals(5.0d, top.y(), 0.01d);

        final List<NavMeshPathfinder.PathStep> pathUp = NavMeshPathfinder.findPath(
                mesh, 2.5d, 0.0d, 2.5d, 3.5d, 5.0d, 2.5d, null);
        assertTrue(pathUp.stream().anyMatch(s -> s.linkType() == NavLinkType.LADDER),
                "Path from bottom to upper platform must use LADDER link");

        final List<NavMeshPathfinder.PathStep> pathDown = NavMeshPathfinder.findPath(
                mesh, 3.5d, 5.0d, 2.5d, 2.5d, 0.0d, 2.5d, null);
        assertTrue(pathDown.stream().anyMatch(s -> s.linkType() == NavLinkType.LADDER),
                "Path from upper to bottom platform must use LADDER link");
    }

    @Test
    void funnelSmootherStraightensOpenCorridorAndHugsCorners() {
        // 1. Open plaza split into 3 wide rectangular areas along Z (X=0..10):
        //    start=(1, 0) -> goal=(9, 15). Funnel must collapse all intermediate portals
        //    into a SINGLE direct waypoint straight to the goal!
        final List<FunnelSmoother.Portal> openPortals = List.of(
                new FunnelSmoother.Portal(0.5, 5.0, 9.5, 5.0, 0.0, NavLinkType.WALK, 2, 5.0, 2.5, 5.0, 7.5),
                new FunnelSmoother.Portal(0.5, 10.0, 9.5, 10.0, 0.0, NavLinkType.WALK, 3, 5.0, 7.5, 5.0, 12.5)
        );
        final List<FunnelSmoother.SmoothWaypoint> straight = FunnelSmoother.smooth(
                1.0, 0.0, 0.5, openPortals, 9.0, 0.0, 15.0, 3);
        assertEquals(1, straight.size(),
                "Open multi-area corridor should collapse to a single direct straight-line waypoint");
        assertEquals(9.0, straight.get(0).x(), 0.01);
        assertEquals(15.0, straight.get(0).z(), 0.01);

        // 2. L-shaped corridor turning right around a wall corner at (2.0, 5.0):
        //    start=(1, 1) -> portal1 X=[0.5..2.0] at Z=5 -> portal2 Z=[5.5..8.0] at X=2 -> goal=(8, 7).
        //    Funnel must produce a corner waypoint hugging (2.0, 5.5) and then straight to (8, 7).
        final List<FunnelSmoother.Portal> lPortals = List.of(
                new FunnelSmoother.Portal(0.5, 5.0, 2.0, 5.0, 0.0, NavLinkType.WALK, 2, 1.0, 2.5, 1.0, 6.5),
                new FunnelSmoother.Portal(2.0, 5.5, 2.0, 8.0, 0.0, NavLinkType.WALK, 3, 1.0, 6.5, 5.0, 6.5)
        );
        final List<FunnelSmoother.SmoothWaypoint> lPath = FunnelSmoother.smooth(
                1.0, 0.0, 1.0, lPortals, 8.0, 0.0, 7.0, 3);
        assertEquals(2, lPath.size(), "L-corridor should produce 1 corner waypoint + 1 goal waypoint");
        assertEquals(2.0, lPath.get(0).x(), 0.01);
        assertEquals(5.5, lPath.get(0).z(), 0.01);
        assertEquals(8.0, lPath.get(1).x(), 0.01);
        assertEquals(7.0, lPath.get(1).z(), 0.01);
    }

    @Test
    void splitAreaCellAndAxisPreserveNonOverlapAndConnectivity() {
        final NavArea big = new NavArea(1, 0, 4, 0, 4, 0.0d, "SITE_A");
        final NavArea east = new NavArea(2, 5, 6, 0, 4, 0.0d, "");
        big.putConnection(new NavConnection(2, NavLinkType.WALK, 5.0d, 0.0d, 2.5d));
        east.putConnection(new NavConnection(1, NavLinkType.WALK, 5.0d, 0.0d, 2.5d));
        final NavMesh mesh = new NavMesh("split_test", List.of(big, east));

        // Carve center 1x1 cell (2, 2) from 5x5 area #1 -> 1 focus cell + 4 non-overlapping remainders.
        final NavMesh.SplitResult res = mesh.splitAreaCell(1, 2, 2).orElseThrow();
        assertEquals(5, res.created().size(), "Carving interior 1x1 cell should create 5 non-overlapping areas");
        assertEquals(2, res.focus().minX());
        assertEquals(2, res.focus().maxX());
        assertEquals(2, res.focus().minZ());
        assertEquals(2, res.focus().maxZ());

        // Verify zero overlap among all created areas.
        for (int i = 0; i < res.created().size(); i++) {
            final NavArea a = res.created().get(i);
            for (int j = i + 1; j < res.created().size(); j++) {
                final NavArea b = res.created().get(j);
                final boolean overlapX = Math.max(a.minX(), b.minX()) <= Math.min(a.maxX(), b.maxX());
                final boolean overlapZ = Math.max(a.minZ(), b.minZ()) <= Math.min(a.maxZ(), b.maxZ());
                assertFalse(overlapX && overlapZ, "Split areas must never overlap");
            }
        }

        // Verify pathfinding still reaches from carved (2, 2) to east area #2.
        final List<NavMeshPathfinder.PathStep> path = NavMeshPathfinder.findPath(
                mesh, 2.5d, 0.0d, 2.5d, 5.5d, 0.0d, 2.5d, null);
        assertFalse(path.isEmpty(), "Carved cell must stay connected to neighboring areas");

        // Verify axis split on east area #2 along Z=2.
        final NavMesh.SplitResult axisRes = mesh.splitAreaAxis(2, false, 2).orElseThrow();
        assertEquals(2, axisRes.created().size());
        assertEquals(1, axisRes.created().get(0).maxZ());
        assertEquals(2, axisRes.created().get(1).minZ());
    }

    @Test
    void ballisticSolverLobsOverHighWallAndRejectsBlockedCeiling() {
        // Wall at Z=10 from Y=0 to Y=5 between thrower (0, 1.6, 0) and target (0, 0.5, 20).
        final org.cubedstrike.bot.ai.BallisticSolver.SegmentCollision wall =
                (x1, y1, z1, x2, y2, z2) -> {
                    final boolean crossesWallZ = (z1 <= 10.0 && z2 >= 10.0) || (z1 >= 10.0 && z2 <= 10.0);
                    return crossesWallZ && Math.min(y1, y2) <= 5.0;
                };
        final var overWall = org.cubedstrike.bot.ai.BallisticSolver.solveThrow(
                0.0, 1.6, 0.0, 0.0, 0.5, 20.0, wall);
        assertTrue(overWall.isPresent(), "Solver must find a high-arc lob clearing the 5-block wall");
        assertTrue(overWall.get().pitch() < -20.0f, "Clearing a 5-block wall requires upward pitch");

        // Low ceiling at Y=2.2 blocking every arc right in front of thrower -> must return empty.
        final org.cubedstrike.bot.ai.BallisticSolver.SegmentCollision lowBox =
                (x1, y1, z1, x2, y2, z2) -> Math.max(y1, y2) > 2.2 || Math.max(z1, z2) > 2.0;
        final var blocked = org.cubedstrike.bot.ai.BallisticSolver.solveThrow(
                0.0, 1.6, 0.0, 0.0, 0.5, 20.0, lowBox);
        assertFalse(blocked.isPresent(), "Solver must abort when all trajectories collide nearby");
    }

    @Test
    void flagClustersMergeAdjacentFragmentsIntoEqualWeightClusters() {
        // Logical spot A: 1 big area at X[0..3] Z[0..3].
        final NavArea spotA = new NavArea(1, 0, 3, 0, 3, 0.0d, "");
        spotA.flags().add("SNIPER_SPOT");

        // Logical spot B (far away at X=20..22): 6 adjacent 1x1 fragmented areas all tagged SNIPER_SPOT.
        final List<NavArea> all = new java.util.ArrayList<>();
        all.add(spotA);
        int id = 2;
        for (int x = 20; x <= 22; x++) {
            for (int z = 0; z <= 1; z++) {
                final NavArea frag = new NavArea(id++, x, x, z, z, 0.0d, "");
                frag.flags().add("SNIPER_SPOT");
                all.add(frag);
            }
        }
        final NavMesh mesh = new NavMesh("cluster_test", all);
        final List<NavMesh.FlagCluster> clusters = mesh.findFlagClusters("SNIPER_SPOT");

        assertEquals(2, clusters.size(),
                "1 big area and 6 adjacent fragments must color into exactly 2 equal-weight clusters");
        final int sizesSum = clusters.get(0).areas().size() + clusters.get(1).areas().size();
        assertEquals(7, sizesSum);
    }

    @Test
    void ceilingCappedAndMidPlatformLadderCreatesAllBidirectionalLinks() {
        // Ladder column at (2, y=1..8, 2) with SOLID ceiling at y=9 (no air above yTop=8):
        // - Bottom floor at y=1: X[0..3], Z[0..3]
        // - Mid-ladder landing at y=4: X[3..5], Z[1..3] (exits sideways off the ladder)
        // - Top landing under ceiling at y=7 (yTop - 1): X[3..5], Z[1..3]
        final NavMeshBaker.WalkabilitySampler sampler = new NavMeshBaker.WalkabilitySampler() {
            @Override
            public NavMeshBaker.SampledCell sample(final int x, final int y, final int z) {
                if (y == 1 && x >= 0 && x <= 3 && z >= 0 && z <= 3) {
                    return NavMeshBaker.SampledCell.walkable(1.0d);
                }
                if (y == 4 && x >= 3 && x <= 5 && z >= 1 && z <= 3) {
                    return NavMeshBaker.SampledCell.walkable(4.0d);
                }
                if (y == 7 && x >= 3 && x <= 5 && z >= 1 && z <= 3) {
                    return NavMeshBaker.SampledCell.walkable(7.0d);
                }
                return NavMeshBaker.SampledCell.BLOCKED;
            }

            @Override
            public boolean isClimbable(final int x, final int y, final int z) {
                return x == 2 && z == 2 && y >= 1 && y <= 8;
            }
        };

        final NavMesh mesh = NavMeshBaker.bake(
                "ladder_mid_cap_test",
                List.of(new NavMeshBaker.SeedPoint(0, 1, 0)),
                sampler,
                200
        );

        final NavArea bottom = mesh.findNearestArea(0.5d, 1.0d, 0.5d);
        final NavArea mid = mesh.findNearestArea(4.5d, 4.0d, 2.5d);
        final NavArea top = mesh.findNearestArea(4.5d, 7.0d, 2.5d);
        assertNotNull(bottom);
        assertNotNull(mid);
        assertNotNull(top);
        assertEquals(1.0d, bottom.y(), 0.01d);
        assertEquals(4.0d, mid.y(), 0.01d, "Mid-ladder platform at y=4 must be discovered");
        assertEquals(7.0d, top.y(), 0.01d, "Ceiling-capped top landing at y=7 (yTop-1) must be discovered");

        assertTrue(bottom.connectionTo(mid.id()).map(c -> c.type() == NavLinkType.LADDER).orElse(false),
                "Bottom must link to mid-ladder landing via LADDER");
        assertTrue(bottom.connectionTo(top.id()).map(c -> c.type() == NavLinkType.LADDER).orElse(false),
                "Bottom must link to ceiling-capped top landing via LADDER");
        assertTrue(mid.connectionTo(top.id()).map(c -> c.type() == NavLinkType.LADDER).orElse(false),
                "Mid-ladder landing must link to top landing via LADDER");
        assertTrue(top.connectionTo(mid.id()).map(c -> c.type() == NavLinkType.LADDER).orElse(false),
                "Top landing must link back down to mid-ladder landing via LADDER");
        assertTrue(top.connectionTo(bottom.id()).map(c -> c.type() == NavLinkType.LADDER).orElse(false),
                "Top landing must link back down to bottom via LADDER");
    }
}
