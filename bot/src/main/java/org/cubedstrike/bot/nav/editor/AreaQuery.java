// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.TacticalPoint;

/** Read-only query of the exact navigation surface under the crosshair. */
record AreaQuery(NavArea area, double distance) {
    static AreaQuery cast(NavMesh mesh, double x, double y, double z, double dx, double dy, double dz) {
        NavArea hit = mesh.raycastArea(x, y, z, dx, dy, dz, 32);
        return hit == null ? null : new AreaQuery(hit, (hit.y() + 0.06 - y) / dy);
    }

    private static String compact(String text, int max) {
        return text.length() > max ? text.substring(0, max - 1) + "…" : text;
    }

    String describe(NavMesh mesh, boolean full) {
        List<Integer> incoming = mesh.inboundAreaIds(area.id());
        List<TacticalPoint> points = mesh.points().stream().filter(p -> p.areaId() == area.id()).toList();
        String name = area.placeName().isBlank() ? "未命名" : area.placeName();
        String flags = area.flags().isEmpty() ? "无" : String.join(", ", area.flags());
        String types = points.stream().map(TacticalPoint::type).distinct().collect(Collectors.joining(", "));
        String header = String.format(Locale.ROOT,
                "§bArea #%d §f%s\n§7X %d..%d   Z %d..%d   Y %.2f\n§e标签 §f%s\n§a连接 §f入 %d  出 %d\n§d战术点 %d §f%s",
                area.id(), full ? name : compact(name, 18), area.minX(), area.maxX(), area.minZ(), area.maxZ(),
                area.y(), full ? flags : compact(flags, 30), incoming.size(), area.connections().size(),
                points.size(), full ? types : compact(types, 30));
        if (!full) return header + "\n§7右键查看详情";
        StringBuilder out = new StringBuilder(header).append("\n§7入边 §f").append(incoming);
        for (var c : area.connections()) {
            out.append(String.format(Locale.ROOT, "\n§7→ §f#%d %s (%.2f, %.2f, %.2f)",
                    c.targetAreaId(), c.type(), c.portalX(), c.portalY(), c.portalZ()));
        }
        for (var p : points) {
            out.append(String.format(Locale.ROOT,
                    "\n§d%s §f%s %s %s (%.2f, %.2f, %.2f)  朝向 %.1f° / %.1f°"
                    + "\n§7评分 %.2f  掩护 %.2f  视距 %.1f  撤退 %s  %s %s",
                    p.type(), p.generated() ? "自动" : "手动", p.team(), p.crouch() ? "蹲" : "站",
                    p.x(), p.y(), p.z(), p.yaw(), p.pitch(), p.score(), p.cover(), p.sightRange(),
                    p.escapeArea() < 0 ? "无" : "#" + p.escapeArea(),
                    p.type().matches("(SMOKE|FLASH|HE|MOLOTOV)_SPOT") ? "投掷来源" : "观察区域", p.watchAreas()));
        }
        return out.toString();
    }
}
