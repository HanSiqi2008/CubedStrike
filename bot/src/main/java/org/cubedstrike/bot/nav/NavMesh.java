// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Baked and editable navigation mesh for a single CubedStrike arena.
 */
public final class NavMesh {
    public static final int FORMAT_VERSION = 2;
    private List<TacticalPoint> points = List.of();

    private java.util.Set<Integer> chokeAreas = java.util.Set.of();

    public boolean choke(NavArea area) {
        return area.flags().contains("CHOKE_POINT") || chokeAreas.contains(area.id());
    }

    public TacticalPoint anchor(int colorId) {
        return colorId < 0 && -colorId <= points.size() ? points.get(-colorId - 1) : null;
    }

    public List<TacticalPoint> points() {
        return points;
    }

    public void replacePoints(List<TacticalPoint> values) {
        points = values.stream().filter(p -> p != null && p.fits(area(p.areaId()))).toList();
        chokeAreas = points.stream().filter(p -> p.type().equals("CHOKE_POINT"))
                .map(TacticalPoint::areaId).collect(java.util.stream.Collectors.toSet());
        clusterCache = null;
    }

    /** Reattach authored annotations by position, never by a recycled area id. */
    public void inheritAnnotations(NavMesh old) {
        final var geometry = java.util.Set.of("STAIR", "CROUCH", "DOOR", "BOMB_SITE", "CT_SPAWN", "T_SPAWN");
        for (NavArea source : old.areas()) {
            NavArea dest = findNearestArea(source.centerX(), source.y(), source.centerZ());
            if (dest == null || !dest.contains(source.centerX(), source.y(), source.centerZ())
                    || Math.abs(dest.y() - source.y()) > 0.35) {
                continue;
            }
            for (String flag : source.flags()) {
                if (!geometry.contains(flag)) {
                    dest.flags().add(flag);
                }
            }
            if (dest.placeName().isEmpty() && !source.placeName().matches("SITE_[A-Z]")) {
                dest.setPlaceName(source.placeName());
            }
        }
        final List<TacticalPoint> manual = new ArrayList<>();
        for (TacticalPoint p : old.points()) {
            if (p.generated()) continue;
            NavArea dest = findNearestArea(p.x(), p.y(), p.z());
            if (p.fits(dest)) manual.add(p.on(dest));
        }
        invalidateIndexes();
        replacePoints(manual);
    }

    private static final int GRID_SHIFT = 3; // 8x8 block buckets for spatial hash index

    private final String arenaName;
    private final Map<Integer, NavArea> areas = new LinkedHashMap<>();
    private int nextAreaId = 1;
    private Map<Long, List<NavArea>> spatialGrid;
    private Map<String, List<NavArea>> flagIndex;
    private Map<String, List<FlagCluster>> clusterCache;

    public void invalidateIndexes() {
        this.spatialGrid = null;
        this.flagIndex = null;
        this.clusterCache = null;
    }

    private static long bucketKey(final int bx, final int bz) {
        return (((long) bx) << 32) | (bz & 0xFFFFFFFFL);
    }

    private Map<Long, List<NavArea>> spatialGrid() {
        if (this.spatialGrid != null) {
            return this.spatialGrid;
        }
        final Map<Long, List<NavArea>> grid = new java.util.HashMap<>();
        for (final NavArea area : this.areas.values()) {
            final int minBx = area.minX() >> GRID_SHIFT;
            final int maxBx = area.maxX() >> GRID_SHIFT;
            final int minBz = area.minZ() >> GRID_SHIFT;
            final int maxBz = area.maxZ() >> GRID_SHIFT;
            for (int bx = minBx; bx <= maxBx; bx++) {
                for (int bz = minBz; bz <= maxBz; bz++) {
                    grid.computeIfAbsent(bucketKey(bx, bz), ignored -> new ArrayList<>(4)).add(area);
                }
            }
        }
        this.spatialGrid = grid;
        return grid;
    }

    private Map<String, List<NavArea>> flagIndex() {
        if (this.flagIndex != null) {
            return this.flagIndex;
        }
        final Map<String, List<NavArea>> idx = new java.util.HashMap<>();
        for (final NavArea area : this.areas.values()) {
            for (final String f : area.flags()) {
                idx.computeIfAbsent(f, ignored -> new ArrayList<>()).add(area);
            }
        }
        this.flagIndex = idx;
        return idx;
    }

    /**
     * O(1) indexed lookup of all {@link NavArea}s carrying {@code flag}.
     */
    public List<NavArea> areasWithFlag(final String flag) {
        if (flag == null || flag.isBlank()) {
            return List.of();
        }
        return this.flagIndex().getOrDefault(flag, List.of());
    }

    public NavMesh(final String arenaName, final List<NavArea> areas) {
        this.arenaName = arenaName;
        int maxId = 0;
        for (final NavArea area : areas) {
            this.areas.put(area.id(), area);
            if (area.id() > maxId) {
                maxId = area.id();
            }
        }
        this.nextAreaId = maxId + 1;
    }

    public String arenaName() {
        return this.arenaName;
    }

    public int areaCount() {
        return this.areas.size();
    }

    public Collection<NavArea> areas() {
        return Collections.unmodifiableCollection(this.areas.values());
    }

    public NavArea area(final int id) {
        return this.areas.get(id);
    }

    public NavArea createArea(
            final int minX,
            final int maxX,
            final int minZ,
            final int maxZ,
            final double y,
            final String placeName
    ) {
        final NavArea area = new NavArea(this.nextAreaId++, minX, maxX, minZ, maxZ, y, placeName);
        this.areas.put(area.id(), area);
        this.invalidateIndexes();
        return area;
    }

    /**
     * Deletes the area and cascades removal of all inbound connections pointing to it.
     */
    public boolean deleteArea(final int id) {
        if (this.areas.remove(id) == null) {
            return false;
        }
        for (final NavArea other : this.areas.values()) {
            other.removeConnectionTo(id);
        }
        this.invalidateIndexes();
        return true;
    }

    /**
     * Iteratively merges adjacent {@link NavArea} rectangles that share an exact boundary edge,
     * identical height, place name, and flags, while keeping merged side lengths within
     * {@code maxSide}. Returns the number of merges performed.
     */
    public int optimize(final int maxSide) {
        final int limit = Math.max(2, maxSide);
        int totalMerges = 0;
        boolean mergedAny;
        do {
            mergedAny = false;
            final List<NavArea> snapshot = new ArrayList<>(this.areas.values());
            outer:
            for (int i = 0; i < snapshot.size(); i++) {
                final NavArea a = snapshot.get(i);
                if (!this.areas.containsKey(a.id())) {
                    continue;
                }
                for (int j = i + 1; j < snapshot.size(); j++) {
                    final NavArea b = snapshot.get(j);
                    if (!this.areas.containsKey(b.id())) {
                        continue;
                    }
                    if (!canMerge(a, b, limit)) {
                        continue;
                    }
                    this.mergeInto(a, b);
                    totalMerges++;
                    mergedAny = true;
                    break outer;
                }
            }
        } while (mergedAny);
        return totalMerges;
    }

    private static boolean canMerge(final NavArea a, final NavArea b, final int maxSide) {
        if (Math.abs(a.y() - b.y()) > 0.01d) {
            return false;
        }
        if (!a.placeName().equals(b.placeName()) || !a.flags().equals(b.flags())) {
            return false;
        }
        final boolean sameX = a.minX() == b.minX() && a.maxX() == b.maxX();
        final boolean adjZ = (a.maxZ() + 1 == b.minZ()) || (b.maxZ() + 1 == a.minZ());
        if (sameX && adjZ) {
            final int mergedZ = Math.max(a.maxZ(), b.maxZ()) - Math.min(a.minZ(), b.minZ()) + 1;
            return mergedZ <= maxSide;
        }
        final boolean sameZ = a.minZ() == b.minZ() && a.maxZ() == b.maxZ();
        final boolean adjX = (a.maxX() + 1 == b.minX()) || (b.maxX() + 1 == a.minX());
        if (sameZ && adjX) {
            final int mergedX = Math.max(a.maxX(), b.maxX()) - Math.min(a.minX(), b.minX()) + 1;
            return mergedX <= maxSide;
        }
        return false;
    }

    private void mergeInto(final NavArea keep, final NavArea absorbed) {
        keep.resize(
                Math.min(keep.minX(), absorbed.minX()),
                Math.max(keep.maxX(), absorbed.maxX()),
                Math.min(keep.minZ(), absorbed.minZ()),
                Math.max(keep.maxZ(), absorbed.maxZ()),
                keep.y()
        );
        keep.removeConnectionTo(absorbed.id());
        for (final NavConnection conn : absorbed.connections()) {
            if (conn.targetAreaId() != keep.id() && keep.connectionTo(conn.targetAreaId()).isEmpty()) {
                keep.putConnection(conn);
            }
        }
        this.areas.remove(absorbed.id());
        for (final NavArea other : this.areas.values()) {
            if (other.id() == keep.id()) {
                continue;
            }
            final Optional<NavConnection> toAbsorbed = other.connectionTo(absorbed.id());
            if (toAbsorbed.isPresent()) {
                other.removeConnectionTo(absorbed.id());
                if (other.connectionTo(keep.id()).isEmpty()) {
                    final NavConnection old = toAbsorbed.get();
                    other.putConnection(new NavConnection(
                            keep.id(), old.type(), old.portalX(), old.portalY(), old.portalZ()));
                }
            }
        }
    }

    public boolean addOrUpdateConnection(
            final int fromId,
            final int toId,
            final NavLinkType type,
            final boolean twoWay
    ) {
        if (fromId == toId || type == null) {
            return false;
        }
        final NavArea from = this.areas.get(fromId);
        final NavArea to = this.areas.get(toId);
        if (from == null || to == null) {
            return false;
        }
        final double[] portal = computePortal(from, to);
        from.putConnection(new NavConnection(toId, type, portal[0], portal[1], portal[2]));
        if (twoWay) {
            final double[] revPortal = computePortal(to, from);
            to.putConnection(new NavConnection(fromId, type, revPortal[0], revPortal[1], revPortal[2]));
        }
        return true;
    }

    public boolean updateConnectionType(final int fromId, final int toId, final NavLinkType type) {
        final NavArea from = this.areas.get(fromId);
        if (from == null || type == null) {
            return false;
        }
        final Optional<NavConnection> existing = from.connectionTo(toId);
        if (existing.isEmpty()) {
            return false;
        }
        final NavConnection c = existing.get();
        from.putConnection(new NavConnection(toId, type, c.portalX(), c.portalY(), c.portalZ()));
        return true;
    }

    public boolean updateConnectionPortal(
            final int fromId,
            final int toId,
            final double px,
            final double py,
            final double pz
    ) {
        final NavArea from = this.areas.get(fromId);
        if (from == null) {
            return false;
        }
        final Optional<NavConnection> existing = from.connectionTo(toId);
        if (existing.isEmpty()) {
            return false;
        }
        from.putConnection(new NavConnection(toId, existing.get().type(), px, py, pz));
        return true;
    }

    public boolean removeConnection(final int fromId, final int toId, final boolean twoWay) {
        boolean removed = false;
        final NavArea from = this.areas.get(fromId);
        if (from != null) {
            removed |= from.removeConnectionTo(toId);
        }
        if (twoWay) {
            final NavArea to = this.areas.get(toId);
            if (to != null) {
                removed |= to.removeConnectionTo(fromId);
            }
        }
        return removed;
    }

    public List<Integer> inboundAreaIds(final int targetId) {
        final List<Integer> result = new ArrayList<>();
        for (final NavArea area : this.areas.values()) {
            if (area.connectionTo(targetId).isPresent()) {
                result.add(area.id());
            }
        }
        return result;
    }

    /**
     * Editor-friendly nearest-area lookup:
     * 1. Minimum horizontal (XZ) distance to the area rectangle (0 if horizontally inside).
     * 2. Tie-breaker when multiple areas share the same horizontal distance: smallest |area.y - py|.
     * 3. Tie-breaker when both horizontal and Y distances tie: closest to the viewer's look ray.
     */
    public NavArea findNearestAreaForEditor(
            final double px,
            final double py,
            final double pz,
            final double eyeY,
            final double lookX,
            final double lookY,
            final double lookZ
    ) {
        NavArea best = null;
        double bestHorizSq = Double.MAX_VALUE;
        double bestDy = Double.MAX_VALUE;
        double bestLookDot = -Double.MAX_VALUE;

        for (final NavArea area : this.areas.values()) {
            final double clampedX = Math.max(area.minX(), Math.min(px, area.maxX() + 1.0d));
            final double clampedZ = Math.max(area.minZ(), Math.min(pz, area.maxZ() + 1.0d));
            final double dx = px - clampedX;
            final double dz = pz - clampedZ;
            final double horizSq = dx * dx + dz * dz;
            final double dy = Math.abs(area.y() - py);

            final double vx = area.centerX() - px;
            final double vy = area.y() - eyeY;
            final double vz = area.centerZ() - pz;
            final double vLen = Math.sqrt(vx * vx + vy * vy + vz * vz);
            final double lookDot = vLen > 1e-5d
                    ? (vx * lookX + vy * lookY + vz * lookZ) / vLen
                    : 1.0d;

            final boolean better;
            if (horizSq < bestHorizSq - 1e-4d) {
                better = true;
            } else if (Math.abs(horizSq - bestHorizSq) <= 1e-4d) {
                if (dy < bestDy - 1e-4d) {
                    better = true;
                } else if (Math.abs(dy - bestDy) <= 1e-4d) {
                    better = lookDot > bestLookDot;
                } else {
                    better = false;
                }
            } else {
                better = false;
            }

            if (better) {
                best = area;
                bestHorizSq = horizSq;
                bestDy = dy;
                bestLookDot = lookDot;
            }
        }
        return best;
    }

    public NavArea findNearestArea(final double x, final double y, final double z) {
        if (this.areas.isEmpty()) {
            return null;
        }
        final Map<Long, List<NavArea>> grid = this.spatialGrid();
        final int bx = ((int) Math.floor(x)) >> GRID_SHIFT;
        final int bz = ((int) Math.floor(z)) >> GRID_SHIFT;

        // Fast path: check current 8x8 bucket first for direct containment.
        final List<NavArea> home = grid.get(bucketKey(bx, bz));
        NavArea best = null;
        double bestDistSq = Double.MAX_VALUE;
        if (home != null) {
            for (final NavArea area : home) {
                if (area.contains(x, y, z)) {
                    return area;
                }
                final double d2 = area.distanceSquaredTo(x, y, z);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = area;
                }
            }
        }
        // Check 3x3 surrounding buckets (24x24 block neighborhood).
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                final List<NavArea> bucket = grid.get(bucketKey(bx + dx, bz + dz));
                if (bucket == null) {
                    continue;
                }
                for (final NavArea area : bucket) {
                    if (area.contains(x, y, z)) {
                        return area;
                    }
                    final double d2 = area.distanceSquaredTo(x, y, z);
                    if (d2 < bestDistSq) {
                        bestDistSq = d2;
                        best = area;
                    }
                }
            }
        }
        if (best != null) {
            return best;
        }
        // Fallback full scan if far outside any baked bucket.
        for (final NavArea area : this.areas.values()) {
            final double distSq = area.distanceSquaredTo(x, y, z);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = area;
            }
        }
        return best;
    }

    /**
     * Mathematical ray-plane intersection against all NavArea rectangles for editor selection.
     */
    public NavArea raycastArea(
            final double eyeX,
            final double eyeY,
            final double eyeZ,
            final double dirX,
            final double dirY,
            final double dirZ,
            final double maxDistance
    ) {
        if (Math.abs(dirY) < 1e-5d) {
            return null;
        }
        NavArea best = null;
        double bestT = maxDistance;
        for (final NavArea area : this.areas.values()) {
            final double planeY = area.y() + 0.06d;
            final double t = (planeY - eyeY) / dirY;
            if (t <= 0.1d || t > bestT) {
                continue;
            }
            final double hitX = eyeX + dirX * t;
            final double hitZ = eyeZ + dirZ * t;
            if (hitX >= area.minX() && hitX <= (area.maxX() + 1.0d)
                    && hitZ >= area.minZ() && hitZ <= (area.maxZ() + 1.0d)) {
                bestT = t;
                best = area;
            }
        }
        return best;
    }

    private static double[] computePortal(final NavArea from, final NavArea to) {
        final double overlapMinX = Math.max(from.minX(), to.minX());
        final double overlapMaxX = Math.min(from.maxX() + 1.0d, to.maxX() + 1.0d);
        final double overlapMinZ = Math.max(from.minZ(), to.minZ());
        final double overlapMaxZ = Math.min(from.maxZ() + 1.0d, to.maxZ() + 1.0d);

        final double px = overlapMinX <= overlapMaxX
                ? (overlapMinX + overlapMaxX) * 0.5d
                : (from.centerX() + to.centerX()) * 0.5d;
        final double pz = overlapMinZ <= overlapMaxZ
                ? (overlapMinZ + overlapMaxZ) * 0.5d
                : (from.centerZ() + to.centerZ()) * 0.5d;
        return new double[]{px, to.y(), pz};
    }

    public record SplitResult(List<NavArea> created, NavArea focus) {
    }

    public record FlagCluster(
            int colorId,
            List<NavArea> areas,
            double centerX,
            double centerY,
            double centerZ
    ) {
    }

    /**
     * Groups all non-AVOID areas carrying {@code flag} into connected logical spot clusters
     * via BFS flood-fill coloring (connected by a NavConnection OR horizontally adjacent
     * within 1.5 blocks vertically). Eliminates selection-weight bias when a single logical
     * tactical spot spans multiple small fragmented NavAreas.
     */
    public List<FlagCluster> findFlagClusters(final String flag) {
        if (flag == null || flag.isBlank()) {
            return List.of();
        }
        if (this.clusterCache == null) {
            this.clusterCache = new java.util.HashMap<>();
        }
        final List<FlagCluster> cached = this.clusterCache.get(flag);
        if (cached != null) {
            return cached;
        }
        final List<NavArea> flagAreas = new ArrayList<>(this.areasWithFlag(flag));
        if ("SMOKE_SPOT".equals(flag)) {
            flagAreas.addAll(this.areasWithFlag("SMOKE_POINT"));
        }
        final Map<Integer, NavArea> tagged = new LinkedHashMap<>();
        for (final NavArea area : flagAreas) {
            if (!area.flags().contains("AVOID")) {
                tagged.put(area.id(), area);
            }
        }
        final java.util.Set<Integer> visited = new java.util.HashSet<>(tagged.size());
        final List<FlagCluster> clusters = new ArrayList<>();
        int nextColor = 1;

        for (final NavArea seed : tagged.values()) {
            if (!visited.add(seed.id())) {
                continue;
            }
            final List<NavArea> component = new ArrayList<>();
            final java.util.ArrayDeque<NavArea> queue = new java.util.ArrayDeque<>();
            queue.add(seed);

            while (!queue.isEmpty()) {
                final NavArea cur = queue.poll();
                component.add(cur);
                for (final NavArea cand : tagged.values()) {
                    if (visited.contains(cand.id())) {
                        continue;
                    }
                    final boolean linked = cur.connectionTo(cand.id()).isPresent()
                            || cand.connectionTo(cur.id()).isPresent();
                    final boolean touching = Math.abs(cur.y() - cand.y()) <= 1.5d
                            && areHorizontallyAdjacent(cur, cand);
                    if (linked || touching) {
                        visited.add(cand.id());
                        queue.add(cand);
                    }
                }
            }

            double sumWeight = 0.0d;
            double sumX = 0.0d;
            double sumY = 0.0d;
            double sumZ = 0.0d;
            for (final NavArea a : component) {
                final double w = Math.max(1.0d,
                        (a.maxX() - a.minX() + 1.0d) * (a.maxZ() - a.minZ() + 1.0d));
                sumWeight += w;
                sumX += a.centerX() * w;
                sumY += a.y() * w;
                sumZ += a.centerZ() * w;
            }
            clusters.add(new FlagCluster(
                    nextColor++,
                    List.copyOf(component),
                    sumX / sumWeight,
                    sumY / sumWeight,
                    sumZ / sumWeight
            ));
        }
        // Positive ids belong to authored clusters. Negative ids refer to exact anchors.
        for (int i = 0; i < points.size(); i++) {
            TacticalPoint p = points.get(i);
            NavArea owner = area(p.areaId());
            if (!flag.equals(p.type()) || !p.fits(owner) || owner.flags().contains("AVOID")) continue;
            if (p.generated() && tagged.values().stream().anyMatch(a ->
                    a.distanceSquaredTo(p.x(), p.y(), p.z()) < 9)) continue;
            clusters.add(new FlagCluster(-i-1, List.of(owner), p.x(), p.y(), p.z()));
        }
        final List<FlagCluster> result = List.copyOf(clusters);
        this.clusterCache.put(flag, result);
        return result;
    }

    /**
     * Carves a single 1x1 cell {@code (cellX, cellZ)} out of {@code areaId} into its own
     * non-overlapping {@link NavArea} and partitions the remainder into up to 4 non-overlapping
     * rectangles while preserving/rewiring all internal and external connections.
     */
    public Optional<SplitResult> splitAreaCell(final int areaId, final int cellX, final int cellZ) {
        return this.splitAreaBox(areaId, cellX, cellX, cellZ, cellZ);
    }

    /**
     * Carves a square/rectangular sub-box {@code [subMinX..subMaxX] x [subMinZ..subMaxZ]}
     * (clamped inside {@code areaId}) into its own non-overlapping {@link NavArea} and
     * partitions the remainder into up to 4 non-overlapping rectangles while rewiring all links.
     */
    public Optional<SplitResult> splitAreaBox(
            final int areaId,
            final int rawMinX,
            final int rawMaxX,
            final int rawMinZ,
            final int rawMaxZ
    ) {
        final NavArea old = this.areas.get(areaId);
        if (old == null) {
            return Optional.empty();
        }
        final int subMinX = Math.max(old.minX(), Math.min(rawMinX, rawMaxX));
        final int subMaxX = Math.min(old.maxX(), Math.max(rawMinX, rawMaxX));
        final int subMinZ = Math.max(old.minZ(), Math.min(rawMinZ, rawMaxZ));
        final int subMaxZ = Math.min(old.maxZ(), Math.max(rawMinZ, rawMaxZ));
        if (subMinX > subMaxX || subMinZ > subMaxZ) {
            return Optional.empty();
        }
        if (subMinX == old.minX() && subMaxX == old.maxX()
                && subMinZ == old.minZ() && subMaxZ == old.maxZ()) {
            return Optional.of(new SplitResult(List.of(old), old));
        }
        final List<int[]> rects = new ArrayList<>(5);
        // Index 0 is always the carved focus box.
        rects.add(new int[]{subMinX, subMaxX, subMinZ, subMaxZ});
        if (subMinX > old.minX()) {
            rects.add(new int[]{old.minX(), subMinX - 1, old.minZ(), old.maxZ()});
        }
        if (subMaxX < old.maxX()) {
            rects.add(new int[]{subMaxX + 1, old.maxX(), old.minZ(), old.maxZ()});
        }
        if (subMinZ > old.minZ()) {
            rects.add(new int[]{subMinX, subMaxX, old.minZ(), subMinZ - 1});
        }
        if (subMaxZ < old.maxZ()) {
            rects.add(new int[]{subMinX, subMaxX, subMaxZ + 1, old.maxZ()});
        }
        return Optional.of(this.replaceAreaWithSubRects(old, rects, 0));
    }

    /**
     * Splits {@code areaId} into two non-overlapping rectangles along {@code X = splitCoord}
     * (if {@code splitAlongX}) or {@code Z = splitCoord}, rewiring all connections.
     */
    public Optional<SplitResult> splitAreaAxis(
            final int areaId,
            final boolean splitAlongX,
            final int splitCoord
    ) {
        final NavArea old = this.areas.get(areaId);
        if (old == null) {
            return Optional.empty();
        }
        final List<int[]> rects = new ArrayList<>(2);
        if (splitAlongX) {
            if (splitCoord <= old.minX() || splitCoord > old.maxX()) {
                return Optional.empty();
            }
            rects.add(new int[]{old.minX(), splitCoord - 1, old.minZ(), old.maxZ()});
            rects.add(new int[]{splitCoord, old.maxX(), old.minZ(), old.maxZ()});
        } else {
            if (splitCoord <= old.minZ() || splitCoord > old.maxZ()) {
                return Optional.empty();
            }
            rects.add(new int[]{old.minX(), old.maxX(), old.minZ(), splitCoord - 1});
            rects.add(new int[]{old.minX(), old.maxX(), splitCoord, old.maxZ()});
        }
        return Optional.of(this.replaceAreaWithSubRects(old, rects, 0));
    }

    private SplitResult replaceAreaWithSubRects(
            final NavArea old,
            final List<int[]> rects,
            final int focusIndex
    ) {
        final int oldId = old.id();
        final List<NavConnection> oldOut = new ArrayList<>(old.connections());
        final List<Map.Entry<NavArea, NavConnection>> oldIn = new ArrayList<>();
        for (final NavArea other : this.areas.values()) {
            if (other.id() == oldId) {
                continue;
            }
            other.connectionTo(oldId).ifPresent(conn -> oldIn.add(Map.entry(other, conn)));
        }

        // Remove old area and its inbound references.
        this.areas.remove(oldId);
        for (final Map.Entry<NavArea, NavConnection> in : oldIn) {
            in.getKey().removeConnectionTo(oldId);
        }

        // Create new non-overlapping sub-areas inheriting old metadata.
        final List<NavArea> created = new ArrayList<>(rects.size());
        for (final int[] r : rects) {
            final NavArea sub = new NavArea(
                    this.nextAreaId++, r[0], r[1], r[2], r[3], old.y(), old.placeName());
            sub.flags().addAll(old.flags());
            this.areas.put(sub.id(), sub);
            created.add(sub);
        }

        // 1. Connect all adjacent pairs among the newly created sub-areas with bidirectional WALK.
        for (int i = 0; i < created.size(); i++) {
            final NavArea a = created.get(i);
            for (int j = i + 1; j < created.size(); j++) {
                final NavArea b = created.get(j);
                if (areHorizontallyAdjacent(a, b)) {
                    final double[] pAB = computePortal(a, b);
                    final double[] pBA = computePortal(b, a);
                    a.putConnection(new NavConnection(b.id(), NavLinkType.WALK, pAB[0], pAB[1], pAB[2]));
                    b.putConnection(new NavConnection(a.id(), NavLinkType.WALK, pBA[0], pBA[1], pBA[2]));
                }
            }
        }

        // 2. Rewire outbound connections from old area to matching sub-areas.
        for (final NavConnection conn : oldOut) {
            final NavArea target = this.areas.get(conn.targetAreaId());
            if (target == null) {
                continue;
            }
            final List<NavArea> matches = matchingSubAreas(created, target, conn);
            for (final NavArea sub : matches) {
                if (conn.type() == NavLinkType.LADDER) {
                    sub.putConnection(new NavConnection(
                            target.id(), conn.type(), conn.portalX(), conn.portalY(), conn.portalZ()));
                } else {
                    final double[] p = computePortal(sub, target);
                    sub.putConnection(new NavConnection(target.id(), conn.type(), p[0], p[1], p[2]));
                }
            }
        }

        // 3. Rewire inbound connections from neighbor areas into matching sub-areas.
        for (final Map.Entry<NavArea, NavConnection> entry : oldIn) {
            final NavArea from = entry.getKey();
            final NavConnection conn = entry.getValue();
            final List<NavArea> matches = matchingSubAreas(created, from, conn);
            for (final NavArea sub : matches) {
                if (conn.type() == NavLinkType.LADDER) {
                    from.putConnection(new NavConnection(
                            sub.id(), conn.type(), conn.portalX(), conn.portalY(), conn.portalZ()));
                } else {
                    final double[] p = computePortal(from, sub);
                    from.putConnection(new NavConnection(sub.id(), conn.type(), p[0], p[1], p[2]));
                }
            }
        }

        return new SplitResult(List.copyOf(created), created.get(focusIndex));
    }

    private static List<NavArea> matchingSubAreas(
            final List<NavArea> subs,
            final NavArea neighbor,
            final NavConnection originalConn
    ) {
        final List<NavArea> adjacent = new ArrayList<>();
        for (final NavArea sub : subs) {
            if (areHorizontallyAdjacent(sub, neighbor)) {
                adjacent.add(sub);
            }
        }
        if (!adjacent.isEmpty()) {
            return adjacent;
        }
        // Fallback (e.g. LADDER or non-touching JUMP/DROP): attach to sub-area closest to original portal.
        NavArea best = subs.getFirst();
        double bestDistSq = Double.MAX_VALUE;
        for (final NavArea sub : subs) {
            final double d = sub.distanceSquaredTo(
                    originalConn.portalX(), originalConn.portalY(), originalConn.portalZ());
            if (d < bestDistSq) {
                bestDistSq = d;
                best = sub;
            }
        }
        return List.of(best);
    }

    private static boolean areHorizontallyAdjacent(final NavArea a, final NavArea b) {
        final boolean touchX = (a.maxX() + 1 == b.minX()) || (b.maxX() + 1 == a.minX());
        final boolean overlapZ = Math.max(a.minZ(), b.minZ()) <= Math.min(a.maxZ(), b.maxZ());
        if (touchX && overlapZ) {
            return true;
        }
        final boolean touchZ = (a.maxZ() + 1 == b.minZ()) || (b.maxZ() + 1 == a.minZ());
        final boolean overlapX = Math.max(a.minX(), b.minX()) <= Math.min(a.maxX(), b.maxX());
        return touchZ && overlapX;
    }
}
