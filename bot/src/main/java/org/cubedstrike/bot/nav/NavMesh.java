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
    public static final int FORMAT_VERSION = 1;

    private final String arenaName;
    private final Map<Integer, NavArea> areas = new LinkedHashMap<>();
    private int nextAreaId = 1;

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

    public NavArea findNearestArea(final double x, final double y, final double z) {
        NavArea best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (final NavArea area : this.areas.values()) {
            if (area.contains(x, y, z)) {
                return area;
            }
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
}
