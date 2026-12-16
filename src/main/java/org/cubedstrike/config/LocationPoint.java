// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.util.List;

/**
 * A position in an arena dimension. Coordinates are kept as doubles because
 * the arena configuration explicitly permits fractional spawn positions.
 */
public record LocationPoint(double x, double y, double z) {

    public LocationPoint {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("Location coordinates must be finite");
        }
    }

    public static LocationPoint fromToml(final Object value, final String field) {
        if (!(value instanceof List<?> values) || values.size() != 3) {
            throw new IllegalArgumentException(field + " must be an [x, y, z] array");
        }
        return new LocationPoint(asDouble(values.get(0), field),
                asDouble(values.get(1), field), asDouble(values.get(2), field));
    }

    public double horizontalDistanceSquared(final LocationPoint other) {
        final double dx = this.x - other.x;
        final double dz = this.z - other.z;
        return dx * dx + dz * dz;
    }

    private static double asDouble(final Object value, final String field) {
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(field + " contains a non-numeric coordinate");
        }
        return number.doubleValue();
    }
}
