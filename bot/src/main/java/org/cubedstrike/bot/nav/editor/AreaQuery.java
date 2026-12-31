// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import java.util.List;
import java.util.Locale;
import java.util.ArrayList;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.TacticalPoint;

/** Read-only query of the exact navigation surface under the crosshair. */
record AreaQuery(NavArea area, double distance) {
    static AreaQuery cast(NavMesh mesh, double x, double y, double z, double dx, double dy, double dz) {
        NavArea hit = mesh.raycastArea(x, y, z, dx, dy, dz, 32);
        return hit == null ? null : new AreaQuery(hit, (hit.y() + 0.06 - y) / dy);
    }

    private static boolean utility(TacticalPoint p) {
        return switch (p.type()) {
            case "SMOKE_SPOT", "FLASH_SPOT", "HE_SPOT", "MOLOTOV_SPOT" -> true;
            default -> false;
        };
    }

    // Display 0 and displays 1..N also form the chat transcript in the same order.
    List<String> panels(NavMesh mesh) {
        var rows = new ArrayList<String>();
        var incoming = mesh.inboundAreaIds(area.id());
        var points = mesh.points().stream().filter(p -> p.areaId() == area.id()).toList();
        String name = area.placeName().isBlank() ? "未命名" : area.placeName();
        String flags = area.flags().isEmpty() ? "无" : String.join(", ", area.flags());
        StringBuilder info = new StringBuilder(String.format(Locale.ROOT,
                "§bArea #%d  §f%s  §7%s\n§fX %d..%d   Z %d..%d   Y %.2f\n§e标签 §f%s\n"
                + "§a入 %d §f%s   §a出 %d   §d战术点 %d",
                area.id(), name, mesh.arenaName(), area.minX(), area.maxX(), area.minZ(), area.maxZ(),
                area.y(), flags, incoming.size(), incoming, area.connections().size(), points.size()));
        for (var c : area.connections()) {
            info.append(String.format(Locale.ROOT, "\n§7→ §f#%d %s (%.2f, %.2f, %.2f)",
                    c.targetAreaId(), c.type(), c.portalX(), c.portalY(), c.portalZ()));
        }
        // Impact anchors belong to the destination. Reverse links are informational only.
        for (var target : mesh.points()) {
            if (utility(target) && target.watchAreas().contains(area.id())) {
                info.append(String.format(Locale.ROOT, "\n§b投掷目标 §f%s → #%d (%.2f, %.2f, %.2f)",
                        target.type(), target.areaId(), target.x(), target.y(), target.z()));
            }
        }
        rows.add(info.toString());
        for (TacticalPoint p : points) {
            rows.add(String.format(Locale.ROOT,
                    "§d[%d] %s\n§f%s %s %s\n%s%.2f, %.2f, %.2f\n朝向 %.1f° / %.1f°"
                    + "\n§e评分 %.2f  掩护 %.2f\n§f视距 %.1f  撤退 %s\n§b%s\n§f%s",
                    rows.size(), p.type(), p.generated() ? "自动" : "手动", p.team(), p.crouch() ? "蹲" : "站",
                    utility(p) ? "投掷目标 #" + p.areaId() + "\n" : "",
                    p.x(), p.y(), p.z(), p.yaw(), p.pitch(), p.score(), p.cover(), p.sightRange(),
                    p.escapeArea() < 0 ? "无" : "#" + p.escapeArea(),
                    utility(p) ? "投掷来源" : "观察区域", p.watchAreas()));
        }
        return List.copyOf(rows);
    }

    String describe(NavMesh mesh) {
        return String.join("\n§8────────────────────────§r\n", panels(mesh));
    }

    // Offsets and scales are relative to camera distance. TextDisplay grows upwards
    // from its base and uses 0.025 world units per font pixel at unit scale.
    enum Frame { FOCUSED, SELECTED, QUERIED, NEIGHBOR }

    static Frame frame(int id, int focus, boolean selected, int query) {
        if (id == focus) return Frame.FOCUSED;
        if (selected) return Frame.SELECTED;
        return id == query ? Frame.QUERIED : Frame.NEIGHBOR;
    }

    record Panel(double right, double up, double scale, int width) {}

    static Panel layout(int index, int count, String text) {
        if (index == 0) {
            double scale = Math.min(0.085, 2.1 / (text.lines().count() + 2));
            return new Panel(0, 0.012, scale, 320);
        }
        int cards = count - 1;
        // 144 font pixels + 8 pixels of gutter. Allow extra lines for long watch lists.
        double spacing = Math.min(0.304, 1.95 / cards);
        double scale = spacing / 3.8;
        return new Panel((index - (cards + 1) / 2.0) * spacing, -0.012 - 2.7 * scale, scale, 144);
    }
}
