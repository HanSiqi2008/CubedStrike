// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import com.google.gson.Gson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JSON serializer/deserializer for {@link NavMesh} files ({@code config/cs-sponge/nav/<arena>.nav.json}).
 */
public final class NavMeshCodec {
    private static final Gson GSON = new Gson();
    private static final DateTimeFormatter BACKUP_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private NavMeshCodec() {
    }

    public static Optional<Path> backupIfExists(
            final Path existingFile,
            final Path backupDirectory,
            final String arenaName
    ) throws IOException {
        if (!Files.isRegularFile(existingFile)) {
            return Optional.empty();
        }
        Files.createDirectories(backupDirectory);
        final String stamp = LocalDateTime.now().format(BACKUP_TS);
        final Path backupFile = Files.createTempFile(backupDirectory, arenaName + "-" + stamp + "-", ".nav.json");
        Files.copy(existingFile, backupFile, StandardCopyOption.REPLACE_EXISTING);
        return Optional.of(backupFile);
    }

    public static void save(final NavMesh mesh, final Path file) throws IOException {
        Files.createDirectories(file.getParent());
        final SerializedMesh dto = new SerializedMesh();
        dto.version = NavMesh.FORMAT_VERSION;
        dto.arena = mesh.arenaName();
        dto.points = mesh.points();
        dto.areas = new ArrayList<>(mesh.areaCount());
        for (final NavArea area : mesh.areas()) {
            final SerializedArea a = new SerializedArea();
            a.id = area.id();
            a.minX = area.minX();
            a.maxX = area.maxX();
            a.minZ = area.minZ();
            a.maxZ = area.maxZ();
            a.y = area.y();
            a.place = area.placeName();
            a.flags = new ArrayList<>(area.flags());
            a.connections = new ArrayList<>(area.connections().size());
            for (final NavConnection conn : area.connections()) {
                final SerializedConn c = new SerializedConn();
                c.to = conn.targetAreaId();
                c.type = conn.type().name();
                c.portal = new double[]{conn.portalX(), conn.portalY(), conn.portalZ()};
                a.connections.add(c);
            }
            dto.areas.add(a);
        }
        final Path tmp = Files.createTempFile(file.getParent(), "nav-", ".tmp");
        try {
            Files.writeString(tmp, GSON.toJson(dto), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static NavMesh load(final Path file) throws IOException {
        final String raw = Files.readString(file, StandardCharsets.UTF_8);
        final SerializedMesh dto = GSON.fromJson(raw, SerializedMesh.class);
        if (dto == null || dto.areas == null) {
            throw new IOException("Invalid NavMesh JSON: " + file);
        }
        final List<NavArea> areas = new ArrayList<>(dto.areas.size());
        for (final SerializedArea a : dto.areas) {
            final NavArea area = new NavArea(a.id, a.minX, a.maxX, a.minZ, a.maxZ, a.y, a.place);
            if (a.flags != null) {
                area.flags().addAll(a.flags);
            }
            if (a.connections != null) {
                for (final SerializedConn c : a.connections) {
                    if (c.portal == null || c.portal.length < 3) {
                        continue;
                    }
                    final NavLinkType type;
                    try {
                        type = NavLinkType.valueOf(c.type);
                    } catch (final IllegalArgumentException ignored) {
                        continue;
                    }
                    area.connections().add(new NavConnection(
                            c.to, type, c.portal[0], c.portal[1], c.portal[2]));
                }
            }
            areas.add(area);
        }
        final NavMesh mesh = new NavMesh(dto.arena == null ? "" : dto.arena, areas);
        if (dto.points != null) mesh.replacePoints(dto.points);
        return mesh;
    }

    private static final class SerializedMesh {
        int version;
        String arena;
        List<SerializedArea> areas;
        List<TacticalPoint> points;
    }

    private static final class SerializedArea {
        int id;
        int minX;
        int maxX;
        int minZ;
        int maxZ;
        double y;
        String place;
        List<String> flags;
        List<SerializedConn> connections;
    }

    private static final class SerializedConn {
        int to;
        String type;
        double[] portal;
    }
}
