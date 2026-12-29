// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;

/**
 * Flood-fill + balanced rectangular merging + post-merge optimization navigation mesh baker
 * using exact floating-point surface heights ({@code double surfaceY}), pure-geometry
 * horizontal clearance / edge blocking, and stair-aware transitions.
 */
public final class NavMeshBaker {
    public static final int MAX_OPTIMIZED_SIDE = 64;
    public static final int DEFAULT_MAX_CELLS = 60_000;
    public static final double MAX_STEP_UP = 0.6d;
    public static final double MAX_STAIR_STEP_UP = 1.05d;
    public static final double MAX_JUMP_UP = 1.25d;
    public static final double MAX_DROP_DOWN = 4.0d;

    public enum CellType {
        BLOCKED,
        WALKABLE,
        CROUCH
    }

    public record SampledCell(
            CellType type,
            double surfaceY,
            boolean stair,
            boolean door
    ) {
        public static final SampledCell BLOCKED =
                new SampledCell(CellType.BLOCKED, Double.NaN, false, false);

        public static SampledCell walkable(final double surfaceY) {
            return new SampledCell(CellType.WALKABLE, surfaceY, false, false);
        }

        public static SampledCell walkable(final double surfaceY, final boolean stair, final boolean door) {
            return new SampledCell(CellType.WALKABLE, surfaceY, stair, door);
        }

        public static SampledCell crouch(final double surfaceY) {
            return new SampledCell(CellType.CROUCH, surfaceY, false, false);
        }

        public static SampledCell crouch(final double surfaceY, final boolean stair, final boolean door) {
            return new SampledCell(CellType.CROUCH, surfaceY, stair, door);
        }

        public boolean isWalkable() {
            return this.type != CellType.BLOCKED;
        }
    }

    @FunctionalInterface
    public interface WalkabilitySampler {
        SampledCell sample(int x, int y, int z);

        /**
         * Returns {@code true} if the single block cell {@code (x, y, z)} has enough horizontal
         * clearance (or is a hand-openable door) for a player to pass through.
         */
        default boolean isPassable(final int x, final int y, final int z) {
            return true;
        }

        /**
         * Returns {@code true} if moving horizontally from {@code (cx, y, cz)} to {@code (nx, y, nz)}
         * is NOT blocked by a thin edge barrier (e.g. a closed iron door or glass pane on the shared border).
         */
        default boolean canCrossEdge(final int cx, final int y, final int cz, final int nx, final int nz) {
            return true;
        }

        /**
         * Vertical-band variant of {@link #canCrossEdge} that only considers collision sub-boxes
         * intersecting the player's actual vertical span {@code [minWorldY, maxWorldY]}.
         * Prevents top-slabs above a 2-block-tall bottom-slab tunnel from falsely blocking passage.
         */
        default boolean canCrossEdgeInBand(
                final int cx, final int y, final int cz,
                final int nx, final int nz,
                final double minWorldY, final double maxWorldY
        ) {
            return this.canCrossEdge(cx, y, cz, nx, nz);
        }

        /**
         * Returns {@code true} if the block at {@code (nx, ledgeBlockY, nz)} is a thin obstacle
         * (e.g. iron bars / glass pane) resting on a solid block at {@code ledgeBlockY - 1} that
         * leaves a >= 0.30 block step-up ledge on the side facing {@code (cx, cz)}.
         */
        default boolean hasThinLedgeStep(
                final int cx, final int cz,
                final int nx, final int ledgeBlockY, final int nz
        ) {
            return false;
        }

        /**
         * Returns {@code true} if the block at {@code (x, y, z)} is climbable (e.g. ladder or vine).
         */
        default boolean isClimbable(final int x, final int y, final int z) {
            return false;
        }
    }

    private record LadderColumn(int x, int yBottom, int yTop, int z) {
    }

    public record SeedPoint(int x, int y, int z) {
    }

    public record BombSiteZone(double x, double y, double z, double radius, String name) {
    }

    private NavMeshBaker() {
    }

    public static NavMesh bake(
            final String arenaName,
            final List<SeedPoint> seeds,
            final WalkabilitySampler sampler,
            final int maxCells
    ) {
        return bake(arenaName, seeds, sampler, maxCells, List.of());
    }

    public static NavMesh bake(
            final String arenaName,
            final List<SeedPoint> seeds,
            final WalkabilitySampler sampler,
            final int maxCells,
            final List<BombSiteZone> bombSites
    ) {
        final Map<Long, SampledCell> visited = sampleCells(seeds, sampler, maxCells);
        final NavMesh raw = buildFromCells(arenaName, visited, sampler, bombSites);
        raw.optimize(MAX_OPTIMIZED_SIDE);
        return raw;
    }

    /**
     * Stage 1 (world-thread): flood-fills reachable cells from the given seeds using exact
     * floating-point surface height, geometry edge blocking, and stair-aware transitions.
     */
    public static Map<Long, SampledCell> sampleCells(
            final List<SeedPoint> seeds,
            final WalkabilitySampler sampler,
            final int maxCells
    ) {
        final int limit = maxCells <= 0 ? DEFAULT_MAX_CELLS : maxCells;
        final Map<Long, SampledCell> visited = new HashMap<>();
        final Queue<long[]> queue = new ArrayDeque<>();

        for (final SeedPoint seed : seeds) {
            final int resolvedY = findGroundY(seed.x(), seed.y(), seed.z(), sampler);
            if (resolvedY == Integer.MIN_VALUE) {
                continue;
            }
            final SampledCell cell = sampler.sample(seed.x(), resolvedY, seed.z());
            final long key = pack(seed.x(), resolvedY, seed.z());
            if (visited.putIfAbsent(key, cell) == null) {
                queue.add(new long[]{seed.x(), resolvedY, seed.z()});
            }
        }

        final int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        final int[] dyOffsets = {0, 1, 2, -1, -2, -3, -4};

        while (!queue.isEmpty() && visited.size() < limit) {
            final long[] cur = queue.poll();
            final int cx = (int) cur[0];
            final int cy = (int) cur[1];
            final int cz = (int) cur[2];
            final SampledCell curCell = visited.get(pack(cx, cy, cz));
            if (curCell == null) {
                continue;
            }

            for (final int[] dir : dirs) {
                final int nx = cx + dir[0];
                final int nz = cz + dir[1];
                for (final int dy : dyOffsets) {
                    final int ny = cy + dy;
                    final long nKey = pack(nx, ny, nz);
                    final SampledCell existing = visited.get(nKey);
                    final SampledCell nCell = existing != null ? existing : sampler.sample(nx, ny, nz);
                    if (!nCell.isWalkable()) {
                        continue;
                    }
                    if (!canTransition(cx, cy, cz, curCell, nx, ny, nz, nCell, sampler)) {
                        continue;
                    }
                    if (existing == null) {
                        visited.put(nKey, nCell);
                        queue.add(new long[]{nx, ny, nz});
                    }
                    break;
                }
            }

            // Discover vertical ladder columns touching (cx, cy, cz) or its 4 horizontal neighbors
            // so upper/lower platforms reachable only via ladders are included in the NavMesh.
            discoverLadderExits(cx, cy, cz, sampler, visited, queue, limit);
        }
        return visited;
    }

    private static void discoverLadderExits(
            final int cx,
            final int cy,
            final int cz,
            final WalkabilitySampler sampler,
            final Map<Long, SampledCell> visited,
            final Queue<long[]> queue,
            final int limit
    ) {
        final int[][] offsets = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        final int[] yChecks = {0, 1, -1, -2};
        for (final int[] off : offsets) {
            final int lx = cx + off[0];
            final int lz = cz + off[1];
            int seedY = Integer.MIN_VALUE;
            for (final int dy : yChecks) {
                if (sampler.isClimbable(lx, cy + dy, lz)) {
                    seedY = cy + dy;
                    break;
                }
            }
            if (seedY == Integer.MIN_VALUE) {
                continue;
            }
            int yBottom = seedY;
            while (yBottom > seedY - 64 && sampler.isClimbable(lx, yBottom - 1, lz)) {
                yBottom--;
            }
            int yTop = seedY;
            while (yTop < seedY + 64 && sampler.isClimbable(lx, yTop + 1, lz)) {
                yTop++;
            }
            if (yTop - yBottom < 1) {
                continue;
            }
            // Enqueue walkable exits along the entire ladder height [yBottom - 1 .. yTop + 1]
            // so both mid-ladder platforms and ceiling-capped ladders (exit at yTop - 1) are discovered.
            for (int ey = yBottom - 1; ey <= yTop + 1; ey++) {
                for (final int[] eOff : offsets) {
                    if (visited.size() >= limit) {
                        return;
                    }
                    final int ex = lx + eOff[0];
                    final int ez = lz + eOff[1];
                    final long eKey = pack(ex, ey, ez);
                    if (visited.containsKey(eKey)) {
                        continue;
                    }
                    final SampledCell eCell = sampler.sample(ex, ey, ez);
                    if (eCell.isWalkable()) {
                        visited.put(eKey, eCell);
                        queue.add(new long[]{ex, ey, ez});
                    }
                }
            }
        }
    }

    static boolean canTransition(
            final int cx, final int cy, final int cz, final SampledCell src,
            final int nx, final int ny, final int nz, final SampledCell dst,
            final WalkabilitySampler sampler
    ) {
        final double deltaY = dst.surfaceY() - src.surfaceY();
        if (deltaY < -MAX_DROP_DOWN) {
            return false;
        }
        boolean viaThinLedge = false;
        if (deltaY > MAX_JUMP_UP) {
            // Allow 2-step climb onto a 1-block thin obstacle (e.g. iron bars on a full block)
            // from an adjacent bottom slab: step onto the exposed block rim (<= 0.6), then jump onto top (<= 1.25).
            final int ledgeBlockY = ny - 1;
            if (deltaY <= 1.65d
                    && (ledgeBlockY - src.surfaceY()) <= MAX_STEP_UP + 1e-4d
                    && (dst.surfaceY() - ledgeBlockY) <= MAX_JUMP_UP + 1e-4d
                    && sampler.hasThinLedgeStep(cx, cz, nx, ledgeBlockY, nz)) {
                viaThinLedge = true;
            } else {
                return false;
            }
        }
        // Check horizontal edge barrier within the player's actual vertical body band.
        // When stepping down (ny < cy) into a 2-block-tall sunken tunnel, check head edge at ny + 1.
        final double bodyMinY = Math.max(src.surfaceY(), dst.surfaceY()) + 0.05d;
        final double bodyMaxY = Math.max(src.surfaceY(), dst.surfaceY())
                + (dst.type() == CellType.CROUCH ? 1.45d : 1.75d);
        final int footCheckY = Math.max(cy, ny);
        if (!sampler.canCrossEdgeInBand(cx, footCheckY, cz, nx, nz, bodyMinY, bodyMaxY)) {
            return false;
        }
        final int headEdgeY = ny < cy ? (ny + 1) : (footCheckY + 1);
        if (dst.type() == CellType.WALKABLE
                && !sampler.canCrossEdgeInBand(cx, headEdgeY, cz, nx, nz, bodyMinY, bodyMaxY)) {
            return false;
        }

        final boolean stairStep = !viaThinLedge
                && (src.stair() || dst.stair()) && deltaY <= MAX_STAIR_STEP_UP;
        if (deltaY > MAX_STEP_UP && !stairStep) {
            // Requires jumping: check headroom at source cell (~2.15 blocks above standing surface).
            final int headCheckY = (int) Math.floor(src.surfaceY() + 2.15d);
            return sampler.isPassable(cx, headCheckY, cz)
                    && sampler.isPassable(cx, cy + 2, cz);
        }
        if (deltaY < -0.5d) {
            // Check destination drop shaft from ny up to max(ny + 1, cy) so 2-block-tall sunken
            // tunnel entrances are not falsely blocked by their ceiling at cy + 1.
            final int minHeadY = dst.type() == CellType.CROUCH ? ny : (ny + 1);
            final int topCheckY = Math.max(minHeadY, cy);
            for (int y = ny; y <= topCheckY; y++) {
                if (!sampler.isPassable(nx, y, nz)) {
                    return false;
                }
            }
            return true;
        }
        return true;
    }

    /**
     * Stage 2: merges sampled cells into balanced rectangular {@link NavArea}s grouped by
     * quantized floating-point surface height (1/16 block) and constructs directed connections.
     */
    public static NavMesh buildFromCells(
            final String arenaName,
            final Map<Long, SampledCell> visited,
            final WalkabilitySampler sampler
    ) {
        return buildFromCells(arenaName, visited, sampler, List.of());
    }

    public static NavMesh buildFromCells(
            final String arenaName,
            final Map<Long, SampledCell> visited,
            final WalkabilitySampler sampler,
            final List<BombSiteZone> bombSites
    ) {
        final int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        final int[] dyOffsets = {0, 1, 2, -1, -2, -3, -4};
        final List<BombSiteZone> sites = bombSites == null ? List.of() : bombSites;

        // Group cells by (quantized surfaceY, cellType, stair, door, bombSiteIndex) so
        // BOMB_SITE cells are partitioned into strictly independent NavAreas that never
        // spill outside the valid C4 plant radius.
        final Map<String, Map<Long, SampledCell>> byLayerGroup = new TreeMap<>();
        final Map<String, Integer> groupSiteIndex = new HashMap<>();
        for (final Map.Entry<Long, SampledCell> entry : visited.entrySet()) {
            final long packed = entry.getKey();
            final SampledCell c = entry.getValue();
            final long surfaceLayer = quantizeY(c.surfaceY());
            final int siteIdx = findBombSiteIndex(
                    unpackX(packed) + 0.5d, c.surfaceY(), unpackZ(packed) + 0.5d, sites);
            final String groupKey = surfaceLayer + "|" + c.type().ordinal()
                    + "|" + (c.stair() ? 1 : 0) + "|" + (c.door() ? 1 : 0)
                    + "|site:" + siteIdx;
            byLayerGroup.computeIfAbsent(groupKey, ignored -> new HashMap<>())
                    .put(packed, c);
            groupSiteIndex.putIfAbsent(groupKey, siteIdx);
        }

        final List<NavArea> areas = new ArrayList<>();
        final Map<Long, Integer> cellToArea = new HashMap<>(visited.size());
        final Map<Integer, Integer> areaCellY = new HashMap<>();
        final Map<Integer, SampledCell> areaRepresentative = new HashMap<>();
        int nextId = 1;

        for (final Map.Entry<String, Map<Long, SampledCell>> groupEntry : byLayerGroup.entrySet()) {
            final Map<Long, SampledCell> layerCells = groupEntry.getValue();
            if (layerCells.isEmpty()) {
                continue;
            }
            final int siteIdx = groupSiteIndex.getOrDefault(groupEntry.getKey(), -1);
            final SampledCell rep = layerCells.values().iterator().next();
            final double surfaceY = quantizeY(rep.surfaceY()) / 16.0d;
            final Map<Long, Long> xzToPacked = new HashMap<>(layerCells.size());
            final Set<Long> xzSet = new HashSet<>(layerCells.size());
            int groupCellY = 0;
            for (final long packed : layerCells.keySet()) {
                final int x = unpackX(packed);
                final int z = unpackZ(packed);
                groupCellY = unpackY(packed);
                final long xz = RectilinearPartitioner.packXZ(x, z);
                xzToPacked.put(xz, packed);
                xzSet.add(xz);
            }
            final int checkY = groupCellY;
            final double bodyMinY = surfaceY + 0.05d;
            final double bodyMaxY = surfaceY + (rep.type() == CellType.CROUCH ? 1.45d : 1.75d);
            final RectilinearPartitioner.EdgePassableCheck edgeCheck = sampler == null
                    ? null
                    : (x1, z1, x2, z2) -> sampler.canCrossEdgeInBand(x1, checkY, z1, x2, z2, bodyMinY, bodyMaxY)
                    && (rep.type() != CellType.WALKABLE
                    || sampler.canCrossEdgeInBand(x1, checkY + 1, z1, x2, z2, bodyMinY, bodyMaxY));

            // 1. Connected components -> 2. Polynomial-time minimum rectilinear rectangle partition.
            final List<RectilinearPartitioner.Rect> rects =
                    RectilinearPartitioner.partitionAll(xzSet, edgeCheck);

            for (final RectilinearPartitioner.Rect rect : rects) {
                final String placeName = siteIdx >= 0 && siteIdx < sites.size()
                        ? sites.get(siteIdx).name()
                        : "";
                final NavArea area = new NavArea(
                        nextId++, rect.minX(), rect.maxX(), rect.minZ(), rect.maxZ(), surfaceY, placeName);
                if (rep.type() == CellType.CROUCH) {
                    area.flags().add("CROUCH");
                }
                if (rep.stair()) {
                    area.flags().add("STAIR");
                }
                if (rep.door()) {
                    area.flags().add("DOOR");
                }
                if (siteIdx >= 0) {
                    area.flags().add("BOMB_SITE");
                }
                areas.add(area);
                areaCellY.put(area.id(), checkY);
                areaRepresentative.put(area.id(), rep);
                for (int x = rect.minX(); x <= rect.maxX(); x++) {
                    for (int z = rect.minZ(); z <= rect.maxZ(); z++) {
                        final Long p = xzToPacked.get(RectilinearPartitioner.packXZ(x, z));
                        if (p != null) {
                            cellToArea.put(p, area.id());
                        }
                    }
                }
            }
        }

        // Build directed connections between neighboring areas using exact surfaceY delta.
        final Map<Integer, NavArea> areaMap = new HashMap<>(areas.size());
        for (final NavArea area : areas) {
            areaMap.put(area.id(), area);
        }

        for (final NavArea area : areas) {
            final int srcCellY = areaCellY.getOrDefault(area.id(), (int) Math.floor(area.y()));
            final SampledCell srcCell = areaRepresentative.get(area.id());
            final Map<Integer, List<double[]>> portalsByTarget = new HashMap<>();
            final Map<Integer, NavLinkType> linkTypes = new HashMap<>();

            for (int x = area.minX(); x <= area.maxX(); x++) {
                for (int z = area.minZ(); z <= area.maxZ(); z++) {
                    if (x > area.minX() && x < area.maxX() && z > area.minZ() && z < area.maxZ()) {
                        continue;
                    }
                    for (final int[] dir : dirs) {
                        final int nx = x + dir[0];
                        final int nz = z + dir[1];
                        for (final int dy : dyOffsets) {
                            final int ny = srcCellY + dy;
                            final Integer targetId = cellToArea.get(pack(nx, ny, nz));
                            if (targetId == null || targetId == area.id()) {
                                continue;
                            }
                            final NavArea target = areaMap.get(targetId);
                            final SampledCell dstCell = areaRepresentative.get(targetId);
                            if (sampler != null && srcCell != null && dstCell != null
                                    && !canTransition(x, srcCellY, z, srcCell, nx, ny, nz, dstCell, sampler)) {
                                continue;
                            }
                            final double deltaY = target.y() - area.y();
                            final boolean stairWalk = (area.flags().contains("STAIR")
                                    || target.flags().contains("STAIR"))
                                    && deltaY <= MAX_STAIR_STEP_UP && deltaY >= -MAX_STAIR_STEP_UP;
                            final NavLinkType linkType;
                            if (target.flags().contains("CROUCH")) {
                                linkType = NavLinkType.CROUCH;
                            } else if (stairWalk) {
                                linkType = NavLinkType.WALK;
                            } else if (deltaY > MAX_STEP_UP) {
                                linkType = NavLinkType.JUMP;
                            } else if (deltaY < -0.5d) {
                                linkType = NavLinkType.DROP;
                            } else {
                                linkType = NavLinkType.WALK;
                            }
                            final double px = (x + nx + 1) * 0.5d;
                            final double pz = (z + nz + 1) * 0.5d;
                            portalsByTarget.computeIfAbsent(targetId, ignored -> new ArrayList<>())
                                    .add(new double[]{px, target.y(), pz});
                            linkTypes.putIfAbsent(targetId, linkType);
                            break;
                        }
                    }
                }
            }

            for (final Map.Entry<Integer, List<double[]>> entry : portalsByTarget.entrySet()) {
                final List<double[]> pts = entry.getValue();
                double sx = 0.0d;
                double sy = 0.0d;
                double sz = 0.0d;
                for (final double[] p : pts) {
                    sx += p[0];
                    sy += p[1];
                    sz += p[2];
                }
                final int n = pts.size();
                area.connections().add(new NavConnection(
                        entry.getKey(),
                        linkTypes.get(entry.getKey()),
                        sx / n,
                        sy / n,
                        sz / n
                ));
            }
        }

        // Build bidirectional LADDER connections for every ladder column touching baked areas.
        if (sampler != null) {
            buildLadderConnections(areas, visited, cellToArea, areaMap, sampler);
        }

        return new NavMesh(arenaName, areas);
    }

    private static void buildLadderConnections(
            final List<NavArea> areas,
            final Map<Long, SampledCell> visited,
            final Map<Long, Integer> cellToArea,
            final Map<Integer, NavArea> areaMap,
            final WalkabilitySampler sampler
    ) {
        final int[][] offsets = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        final int[] yChecks = {0, 1, -1, -2};
        final Set<Long> seenColumns = new HashSet<>();
        final List<LadderColumn> columns = new ArrayList<>();

        for (final long packed : visited.keySet()) {
            final int cx = unpackX(packed);
            final int cy = unpackY(packed);
            final int cz = unpackZ(packed);
            for (final int[] off : offsets) {
                final int lx = cx + off[0];
                final int lz = cz + off[1];
                int seedY = Integer.MIN_VALUE;
                for (final int dy : yChecks) {
                    if (sampler.isClimbable(lx, cy + dy, lz)) {
                        seedY = cy + dy;
                        break;
                    }
                }
                if (seedY == Integer.MIN_VALUE) {
                    continue;
                }
                int yBottom = seedY;
                while (yBottom > seedY - 64 && sampler.isClimbable(lx, yBottom - 1, lz)) {
                    yBottom--;
                }
                int yTop = seedY;
                while (yTop < seedY + 64 && sampler.isClimbable(lx, yTop + 1, lz)) {
                    yTop++;
                }
                if (yTop - yBottom < 1) {
                    continue;
                }
                final long colKey = pack(lx, yBottom, lz);
                if (seenColumns.add(colKey)) {
                    columns.add(new LadderColumn(lx, yBottom, yTop, lz));
                }
            }
        }

        for (final LadderColumn col : columns) {
            // Collect ALL walkable NavAreas touching this ladder column at any height along
            // [yBottom - 1 .. yTop + 1], supporting ceiling-capped ladders (exit at yTop - 1)
            // as well as intermediate mid-ladder landings/platforms.
            final Set<Integer> touchingAreas = new HashSet<>();
            for (int ey = col.yBottom() - 1; ey <= col.yTop() + 1; ey++) {
                for (final int[] off : offsets) {
                    final int nx = col.x() + off[0];
                    final int nz = col.z() + off[1];
                    final Integer areaId = cellToArea.get(pack(nx, ey, nz));
                    if (areaId == null) {
                        continue;
                    }
                    final NavArea area = areaMap.get(areaId);
                    if (area != null
                            && area.y() >= col.yBottom() - 1.25d
                            && area.y() <= col.yTop() + 1.50d) {
                        touchingAreas.add(areaId);
                    }
                }
            }
            final double lx = col.x() + 0.5d;
            final double lz = col.z() + 0.5d;
            final List<Integer> touchedList = new ArrayList<>(touchingAreas);
            for (int i = 0; i < touchedList.size(); i++) {
                final int aId = touchedList.get(i);
                final NavArea aArea = areaMap.get(aId);
                if (aArea == null) {
                    continue;
                }
                for (int j = i + 1; j < touchedList.size(); j++) {
                    final int bId = touchedList.get(j);
                    final NavArea bArea = areaMap.get(bId);
                    if (bArea == null || Math.abs(aArea.y() - bArea.y()) < 0.8d) {
                        continue;
                    }
                    final var aToB = aArea.connectionTo(bId);
                    if (aToB.isEmpty() || aToB.get().type() == NavLinkType.DROP) {
                        aArea.putConnection(new NavConnection(
                                bId, NavLinkType.LADDER, lx, bArea.y(), lz));
                    }
                    final var bToA = bArea.connectionTo(aId);
                    if (bToA.isEmpty() || bToA.get().type() == NavLinkType.DROP) {
                        bArea.putConnection(new NavConnection(
                                aId, NavLinkType.LADDER, lx, aArea.y(), lz));
                    }
                }
            }
        }
    }

    private static int findGroundY(
            final int x,
            final int startY,
            final int z,
            final WalkabilitySampler sampler
    ) {
        for (int dy = 0; dy <= 3; dy++) {
            if (sampler.sample(x, startY - dy, z).isWalkable()) {
                return startY - dy;
            }
            if (dy > 0 && sampler.sample(x, startY + dy, z).isWalkable()) {
                return startY + dy;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static int findBombSiteIndex(
            final double cellCenterX,
            final double surfaceY,
            final double cellCenterZ,
            final List<BombSiteZone> sites
    ) {
        for (int i = 0; i < sites.size(); i++) {
            final BombSiteZone site = sites.get(i);
            if (Math.abs(surfaceY - site.y()) > 4.0d) {
                continue;
            }
            final double dx = cellCenterX - site.x();
            final double dz = cellCenterZ - site.z();
            if ((dx * dx + dz * dz) <= site.radius() * site.radius()) {
                return i;
            }
        }
        return -1;
    }

    private static long quantizeY(final double surfaceY) {
        return Math.round(surfaceY * 16.0d);
    }

    private static long packXZ(final int x, final int z) {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    private static long pack(final int x, final int y, final int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) z & 0x3FFFFFFL) << 12)
                | ((long) y & 0xFFFL);
    }

    private static int unpackX(final long key) {
        return (int) (key >> 38);
    }

    private static int unpackZ(final long key) {
        return (int) ((key << 26) >> 38);
    }

    private static int unpackY(final long key) {
        return (int) ((key << 52) >> 52);
    }
}
