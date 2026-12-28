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
 * Flood-fill + greedy rectangular merging navigation mesh baker.
 * Decoupled from Minecraft {@code ServerLevel} via {@link WalkabilitySampler} so it is
 * directly unit-testable.
 */
public final class NavMeshBaker {
    public static final int MAX_AREA_SIDE = 8;
    public static final int DEFAULT_MAX_CELLS = 60_000;

    public enum CellType {
        BLOCKED,
        WALKABLE,
        CROUCH
    }

    @FunctionalInterface
    public interface WalkabilitySampler {
        CellType sample(int x, int y, int z);
    }

    public record SeedPoint(int x, int y, int z) {
    }

    private NavMeshBaker() {
    }

    public static NavMesh bake(
            final String arenaName,
            final List<SeedPoint> seeds,
            final WalkabilitySampler sampler,
            final int maxCells
    ) {
        final Map<Long, CellType> visited = sampleCells(seeds, sampler, maxCells);
        return buildFromCells(arenaName, visited);
    }

    /**
     * Stage 1 (world-thread): flood-fills reachable cells from the given seeds.
     */
    public static Map<Long, CellType> sampleCells(
            final List<SeedPoint> seeds,
            final WalkabilitySampler sampler,
            final int maxCells
    ) {
        final int limit = maxCells <= 0 ? DEFAULT_MAX_CELLS : maxCells;
        final Map<Long, CellType> visited = new HashMap<>();
        final Queue<long[]> queue = new ArrayDeque<>();

        for (final SeedPoint seed : seeds) {
            final int resolvedY = findGroundY(seed.x(), seed.y(), seed.z(), sampler);
            if (resolvedY == Integer.MIN_VALUE) {
                continue;
            }
            final CellType type = sampler.sample(seed.x(), resolvedY, seed.z());
            final long key = pack(seed.x(), resolvedY, seed.z());
            if (visited.putIfAbsent(key, type) == null) {
                queue.add(new long[]{seed.x(), resolvedY, seed.z()});
            }
        }

        final int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        final int[] dyOffsets = {0, 1, -1, -2, -3, -4};

        while (!queue.isEmpty() && visited.size() < limit) {
            final long[] cur = queue.poll();
            final int cx = (int) cur[0];
            final int cy = (int) cur[1];
            final int cz = (int) cur[2];

            for (final int[] dir : dirs) {
                final int nx = cx + dir[0];
                final int nz = cz + dir[1];
                for (final int dy : dyOffsets) {
                    final int ny = cy + dy;
                    final long nKey = pack(nx, ny, nz);
                    if (visited.containsKey(nKey)) {
                        break;
                    }
                    final CellType nType = sampler.sample(nx, ny, nz);
                    if (nType != CellType.BLOCKED) {
                        visited.put(nKey, nType);
                        queue.add(new long[]{nx, ny, nz});
                        break;
                    }
                }
            }
        }
        return visited;
    }

    /**
     * Stage 2 (thread-safe / off-thread): merges sampled cells into rectangular {@link NavArea}s
     * and constructs directed traversal connections.
     */
    public static NavMesh buildFromCells(
            final String arenaName,
            final Map<Long, CellType> visited
    ) {
        final int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        final int[] dyOffsets = {0, 1, -1, -2, -3, -4};

        // Group cells by (y, cellType) for greedy rectangular merging.
        final Map<Integer, Map<Long, CellType>> byLayer = new TreeMap<>();
        for (final Map.Entry<Long, CellType> entry : visited.entrySet()) {
            final int y = unpackY(entry.getKey());
            byLayer.computeIfAbsent(y, ignored -> new HashMap<>())
                    .put(entry.getKey(), entry.getValue());
        }

        final List<NavArea> areas = new ArrayList<>();
        final Map<Long, Integer> cellToArea = new HashMap<>(visited.size());
        int nextId = 1;

        for (final Map.Entry<Integer, Map<Long, CellType>> layerEntry : byLayer.entrySet()) {
            final int y = layerEntry.getKey();
            final Map<Long, CellType> layerCells = layerEntry.getValue();
            final Set<Long> consumed = new HashSet<>();

            final List<long[]> coords = new ArrayList<>(layerCells.size());
            for (final long key : layerCells.keySet()) {
                coords.add(new long[]{unpackX(key), unpackZ(key)});
            }
            coords.sort((a, b) -> {
                final int cmp = Long.compare(a[0], b[0]);
                return cmp != 0 ? cmp : Long.compare(a[1], b[1]);
            });

            for (final long[] coord : coords) {
                final int startX = (int) coord[0];
                final int startZ = (int) coord[1];
                final long startKey = pack(startX, y, startZ);
                if (consumed.contains(startKey)) {
                    continue;
                }
                final CellType type = layerCells.get(startKey);
                int maxX = startX;
                while ((maxX - startX + 1) < MAX_AREA_SIDE) {
                    final long nextKey = pack(maxX + 1, y, startZ);
                    if (consumed.contains(nextKey) || layerCells.get(nextKey) != type) {
                        break;
                    }
                    maxX++;
                }
                int maxZ = startZ;
                while ((maxZ - startZ + 1) < MAX_AREA_SIDE) {
                    boolean rowOk = true;
                    for (int x = startX; x <= maxX; x++) {
                        final long nextKey = pack(x, y, maxZ + 1);
                        if (consumed.contains(nextKey) || layerCells.get(nextKey) != type) {
                            rowOk = false;
                            break;
                        }
                    }
                    if (!rowOk) {
                        break;
                    }
                    maxZ++;
                }

                final NavArea area = new NavArea(nextId++, startX, maxX, startZ, maxZ, y, "");
                if (type == CellType.CROUCH) {
                    area.flags().add("CROUCH");
                }
                areas.add(area);
                for (int x = startX; x <= maxX; x++) {
                    for (int z = startZ; z <= maxZ; z++) {
                        final long k = pack(x, y, z);
                        consumed.add(k);
                        cellToArea.put(k, area.id());
                    }
                }
            }
        }

        // Build directed connections between neighboring areas.
        final Map<Integer, NavArea> areaMap = new HashMap<>(areas.size());
        for (final NavArea area : areas) {
            areaMap.put(area.id(), area);
        }

        for (final NavArea area : areas) {
            final Map<Integer, List<double[]>> portalsByTarget = new HashMap<>();
            final Map<Integer, NavLinkType> linkTypes = new HashMap<>();

            for (int x = area.minX(); x <= area.maxX(); x++) {
                for (int z = area.minZ(); z <= area.maxZ(); z++) {
                    if (x > area.minX() && x < area.maxX() && z > area.minZ() && z < area.maxZ()) {
                        continue; // Interior cell cannot touch another area horizontally.
                    }
                    for (final int[] dir : dirs) {
                        final int nx = x + dir[0];
                        final int nz = z + dir[1];
                        for (final int dy : dyOffsets) {
                            final int ny = area.y() + dy;
                            final Integer targetId = cellToArea.get(pack(nx, ny, nz));
                            if (targetId == null || targetId == area.id()) {
                                continue;
                            }
                            final NavArea target = areaMap.get(targetId);
                            final NavLinkType linkType;
                            if (target.flags().contains("CROUCH")) {
                                linkType = NavLinkType.CROUCH;
                            } else if (dy == 1) {
                                linkType = NavLinkType.JUMP;
                            } else if (dy < 0) {
                                linkType = NavLinkType.DROP;
                            } else {
                                linkType = NavLinkType.WALK;
                            }
                            final double px = (x + nx + 1) * 0.5d;
                            final double pz = (z + nz + 1) * 0.5d;
                            portalsByTarget.computeIfAbsent(targetId, ignored -> new ArrayList<>())
                                    .add(new double[]{px, ny, pz});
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

        return new NavMesh(arenaName, areas);
    }

    private static int findGroundY(
            final int x,
            final int startY,
            final int z,
            final WalkabilitySampler sampler
    ) {
        for (int dy = 0; dy <= 3; dy++) {
            if (sampler.sample(x, startY - dy, z) != CellType.BLOCKED) {
                return startY - dy;
            }
            if (dy > 0 && sampler.sample(x, startY + dy, z) != CellType.BLOCKED) {
                return startY + dy;
            }
        }
        return Integer.MIN_VALUE;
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
