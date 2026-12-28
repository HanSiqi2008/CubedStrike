// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A walkable axis-aligned rectangular ground patch at height {@code y}.
 */
public final class NavArea {
    private final int id;
    private int minX;
    private int maxX;
    private int minZ;
    private int maxZ;
    private double y;
    private String placeName;
    private final Set<String> flags = new LinkedHashSet<>();
    private final List<NavConnection> connections = new ArrayList<>();

    public NavArea(
            final int id,
            final int minX,
            final int maxX,
            final int minZ,
            final int maxZ,
            final double y,
            final String placeName
    ) {
        this.id = id;
        this.minX = Math.min(minX, maxX);
        this.maxX = Math.max(minX, maxX);
        this.minZ = Math.min(minZ, maxZ);
        this.maxZ = Math.max(minZ, maxZ);
        this.y = y;
        this.placeName = placeName == null ? "" : placeName;
    }

    public int id() {
        return this.id;
    }

    public int minX() {
        return this.minX;
    }

    public int maxX() {
        return this.maxX;
    }

    public int minZ() {
        return this.minZ;
    }

    public int maxZ() {
        return this.maxZ;
    }

    public double y() {
        return this.y;
    }

    public void resize(final int minX, final int maxX, final int minZ, final int maxZ, final double y) {
        this.minX = Math.min(minX, maxX);
        this.maxX = Math.max(minX, maxX);
        this.minZ = Math.min(minZ, maxZ);
        this.maxZ = Math.max(minZ, maxZ);
        this.y = y;
    }

    public String placeName() {
        return this.placeName;
    }

    public void setPlaceName(final String placeName) {
        this.placeName = placeName == null ? "" : placeName;
    }

    public Set<String> flags() {
        return this.flags;
    }

    public List<NavConnection> connections() {
        return this.connections;
    }

    public Optional<NavConnection> connectionTo(final int targetAreaId) {
        for (final NavConnection conn : this.connections) {
            if (conn.targetAreaId() == targetAreaId) {
                return Optional.of(conn);
            }
        }
        return Optional.empty();
    }

    public void putConnection(final NavConnection connection) {
        this.connections.removeIf(c -> c.targetAreaId() == connection.targetAreaId());
        this.connections.add(connection);
    }

    public boolean removeConnectionTo(final int targetAreaId) {
        return this.connections.removeIf(c -> c.targetAreaId() == targetAreaId);
    }

    public double centerX() {
        return (this.minX + this.maxX + 1) * 0.5d;
    }

    public double centerY() {
        return this.y;
    }

    public double centerZ() {
        return (this.minZ + this.maxZ + 1) * 0.5d;
    }

    public boolean contains(final double x, final double y, final double z) {
        return x >= this.minX && x <= (this.maxX + 1.0d)
                && z >= this.minZ && z <= (this.maxZ + 1.0d)
                && Math.abs(y - this.y) <= 1.5d;
    }

    public double distanceSquaredTo(final double x, final double y, final double z) {
        final double cx = Math.max(this.minX, Math.min(x, this.maxX + 1.0d));
        final double cz = Math.max(this.minZ, Math.min(z, this.maxZ + 1.0d));
        final double dx = x - cx;
        final double dy = y - this.y;
        final double dz = z - cz;
        return dx * dx + dy * dy + dz * dz;
    }
}
