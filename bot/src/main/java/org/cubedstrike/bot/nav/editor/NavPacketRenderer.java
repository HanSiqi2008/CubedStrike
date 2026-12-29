// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavConnection;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Renders interactive NavMesh wireframes, area info, and connection info using
 * packet-only client-side Display Entities (BlockDisplay / TextDisplay) and particles.
 *
 * <p>No entities are ever added to {@link ServerLevel}; they are visible strictly to the
 * single editing admin and have zero impact on gameplay, physics, or world saves.</p>
 */
public final class NavPacketRenderer {
    // High virtual ID range that never collides with real server entity IDs.
    private static final AtomicInteger VIRTUAL_ENTITY_IDS = new AtomicInteger(1_900_000_000);

    private static final DustParticleOptions DUST_WALK =
            new DustParticleOptions(new Vector3f(0.15f, 0.95f, 0.35f), 0.9f);
    private static final DustParticleOptions DUST_JUMP =
            new DustParticleOptions(new Vector3f(1.0f, 0.85f, 0.1f), 0.9f);
    private static final DustParticleOptions DUST_DROP =
            new DustParticleOptions(new Vector3f(0.2f, 0.7f, 1.0f), 0.9f);
    private static final DustParticleOptions DUST_CROUCH =
            new DustParticleOptions(new Vector3f(0.8f, 0.3f, 1.0f), 0.9f);
    private static final DustParticleOptions DUST_LADDER =
            new DustParticleOptions(new Vector3f(0.95f, 0.95f, 0.95f), 0.9f);

    private NavPacketRenderer() {
    }

    public static void clear(final ServerPlayer viewer, final NavEditorSession session) {
        if (session.spawnedEntityIds().isEmpty()) {
            return;
        }
        final int[] ids = session.spawnedEntityIds().stream().mapToInt(Integer::intValue).toArray();
        session.spawnedEntityIds().clear();
        session.setLastRenderSignature("");
        if (viewer != null && viewer.connection != null) {
            viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }

    /**
     * Refreshes virtual Display Entities when focus/selection/revision changes, and emits
     * connection particles for the currently focused (nearest) area.
     */
    public static void renderTick(
            final ServerPlayer viewer,
            final NavMesh mesh,
            final NavEditorSession session,
            final boolean emitParticles
    ) {
        if (viewer == null || viewer.connection == null || mesh == null) {
            return;
        }
        final net.minecraft.world.phys.Vec3 look = viewer.getLookAngle();
        final NavArea focus = mesh.findNearestAreaForEditor(
                viewer.getX(), viewer.getY(), viewer.getZ(),
                viewer.getEyeY(), look.x, look.y, look.z);
        final int focusId = focus == null ? -1 : focus.id();
        session.setFocusedAreaId(focusId);

        final int maxDepth = session.showMaxDepth();
        final String signature = mesh.arenaName()
                + "|" + focusId
                + "|d=" + maxDepth
                + "|" + session.selectedAreaIds()
                + "|" + session.multiSelectMode()
                + "|" + session.editRevision();

        final Map<Integer, Integer> visibleDepths = focus == null
                ? Map.of()
                : collectBfsAreas(mesh, focus.id(), maxDepth, 64);

        if (!signature.equals(session.lastRenderSignature())) {
            clear(viewer, session);
            session.setLastRenderSignature(signature);
            final ServerLevel level = viewer.serverLevel();
            final List<Integer> spawned = new ArrayList<>();

            // 1. Render focused area (depth 0) + recursive neighbor areas up to maxDepth.
            for (final Map.Entry<Integer, Integer> entry : visibleDepths.entrySet()) {
                final int areaId = entry.getKey();
                final int depth = entry.getValue();
                final NavArea area = mesh.area(areaId);
                if (area == null) {
                    continue;
                }
                final boolean alsoSelected = session.selectedAreaIds().contains(areaId);
                final String wireBlock = alsoSelected ? "minecraft:lime_concrete" : wireBlockForDepth(depth);
                final int glowColor = alsoSelected ? 0x55FF55 : glowColorForDepth(depth);
                final float thickness = depth == 0 ? 0.06f : 0.045f;
                spawnWireframe(viewer, level, area, wireBlock, glowColor, thickness, spawned);

                if (depth == 0) {
                    final String flagsText = area.flags().isEmpty()
                            ? "-" : String.join(",", area.flags());
                    final String placeText = area.placeName().isEmpty()
                            ? "" : " [" + area.placeName() + "]";
                    final String yStr = Math.abs(area.y() - Math.rint(area.y())) < 1e-4d
                            ? String.valueOf((int) Math.rint(area.y()))
                            : String.format(java.util.Locale.ROOT, "%.2f", area.y());
                    final String areaInfo = "#" + area.id() + placeText
                            + "\n[" + area.minX() + ".." + area.maxX()
                            + ", y=" + yStr
                            + ", " + area.minZ() + ".." + area.maxZ() + "]"
                            + "\nflags: " + flagsText + " | conns: " + area.connections().size();
                    spawnTextDisplay(
                            viewer, level,
                            area.centerX(), area.y() + 1.35d, area.centerZ(),
                            areaInfo,
                            spawned
                    );

                    // Connection info labels on each outgoing portal of the focused area.
                    for (final NavConnection conn : area.connections()) {
                        final NavArea target = mesh.area(conn.targetAreaId());
                        final boolean twoWay = target != null
                                && target.connectionTo(area.id()).isPresent();
                        final String arrow = twoWay ? "↔" : "→";
                        final String connLabel = arrow + " #" + conn.targetAreaId()
                                + " [" + conn.type().name() + "]";
                        spawnTextDisplay(
                                viewer, level,
                                conn.portalX(), conn.portalY() + 0.65d, conn.portalZ(),
                                connLabel,
                                spawned
                        );
                    }
                } else {
                    final String placeText = area.placeName().isEmpty()
                            ? "" : " [" + area.placeName() + "]";
                    spawnTextDisplay(
                            viewer, level,
                            area.centerX(), area.y() + 0.95d, area.centerZ(),
                            "#" + area.id() + placeText + " (d" + depth + ")",
                            spawned
                    );
                }
            }

            // 2. Render selected areas (multi-select) with lime wireframe and order badge [1], [2]...
            int order = 1;
            for (final int selId : session.selectedAreaIds()) {
                final NavArea sel = mesh.area(selId);
                if (sel == null) {
                    order++;
                    continue;
                }
                if (!visibleDepths.containsKey(selId)) {
                    spawnWireframe(viewer, level, sel, "minecraft:lime_concrete", 0x55FF55, 0.05f, spawned);
                }
                spawnTextDisplay(
                        viewer, level,
                        sel.centerX(), sel.y() + 0.65d, sel.centerZ(),
                        "[" + order + "] #" + sel.id(),
                        spawned
                );
                order++;
            }

            session.spawnedEntityIds().addAll(spawned);
        }

        // 3. Emit colored connection particles for the focused area (and recursive layers up to maxDepth).
        if (emitParticles && !visibleDepths.isEmpty()) {
            final ServerLevel level = viewer.serverLevel();
            int linesEmitted = 0;
            for (final Map.Entry<Integer, Integer> entry : visibleDepths.entrySet()) {
                final int depth = entry.getValue();
                if (depth > 0 && depth >= maxDepth) {
                    continue;
                }
                final NavArea area = mesh.area(entry.getKey());
                if (area == null) {
                    continue;
                }
                final double sx = area.centerX();
                final double sy = area.y() + 0.25d;
                final double sz = area.centerZ();
                for (final NavConnection conn : area.connections()) {
                    if (linesEmitted++ > 48) {
                        return;
                    }
                    final DustParticleOptions dust = dustFor(conn.type());
                    emitLine(viewer, level, dust, sx, sy, sz,
                            conn.portalX(), conn.portalY() + 0.25d, conn.portalZ());
                    final NavArea target = mesh.area(conn.targetAreaId());
                    if (target != null) {
                        emitLine(viewer, level, dust,
                                conn.portalX(), conn.portalY() + 0.25d, conn.portalZ(),
                                target.centerX(), target.y() + 0.25d, target.centerZ());
                    }
                }
            }
        }
    }

    private static Map<Integer, Integer> collectBfsAreas(
            final NavMesh mesh,
            final int startId,
            final int maxDepth,
            final int maxCount
    ) {
        final Map<Integer, Integer> depths = new LinkedHashMap<>();
        final Queue<Integer> queue = new ArrayDeque<>();
        depths.put(startId, 0);
        queue.add(startId);
        while (!queue.isEmpty() && depths.size() < maxCount) {
            final int curId = queue.poll();
            final int curDepth = depths.get(curId);
            if (curDepth >= maxDepth) {
                continue;
            }
            final NavArea cur = mesh.area(curId);
            if (cur == null) {
                continue;
            }
            for (final NavConnection conn : cur.connections()) {
                final int nextId = conn.targetAreaId();
                if (!depths.containsKey(nextId) && mesh.area(nextId) != null) {
                    depths.put(nextId, curDepth + 1);
                    if (depths.size() >= maxCount) {
                        break;
                    }
                    queue.add(nextId);
                }
            }
        }
        return depths;
    }

    private static String wireBlockForDepth(final int depth) {
        return switch (depth) {
            case 0 -> "minecraft:yellow_concrete";
            case 1 -> "minecraft:cyan_concrete";
            case 2 -> "minecraft:light_blue_concrete";
            case 3 -> "minecraft:blue_concrete";
            default -> "minecraft:purple_concrete";
        };
    }

    private static int glowColorForDepth(final int depth) {
        return switch (depth) {
            case 0 -> 0xFFFF55;
            case 1 -> 0x55FFFF;
            case 2 -> 0x5599FF;
            case 3 -> 0x3366FF;
            default -> 0xAA55FF;
        };
    }

    private static void spawnWireframe(
            final ServerPlayer viewer,
            final ServerLevel level,
            final NavArea area,
            final String blockId,
            final int glowColor,
            final float thickness,
            final List<Integer> spawned
    ) {
        final double minX = area.minX();
        final double maxX = area.maxX() + 1.0d;
        final double minZ = area.minZ();
        final double maxZ = area.maxZ() + 1.0d;
        final double y = area.y() + 0.04d;
        final float lenX = (float) (maxX - minX);
        final float lenZ = (float) (maxZ - minZ);

        // North & South edges (along X)
        spawnBar(viewer, level, minX, y, minZ, lenX, thickness, thickness, blockId, glowColor, spawned);
        spawnBar(viewer, level, minX, y, maxZ - thickness, lenX, thickness, thickness, blockId, glowColor, spawned);
        // West & East edges (along Z)
        spawnBar(viewer, level, minX, y, minZ, thickness, thickness, lenZ, blockId, glowColor, spawned);
        spawnBar(viewer, level, maxX - thickness, y, minZ, thickness, thickness, lenZ, blockId, glowColor, spawned);
    }

    private static void spawnBar(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double x,
            final double y,
            final double z,
            final float sx,
            final float sy,
            final float sz,
            final String blockId,
            final int glowColor,
            final List<Integer> spawned
    ) {
        final int entityId = nextVirtualId();
        final Display.BlockDisplay display = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(x, y, z);

        final CompoundTag tag = new CompoundTag();
        final CompoundTag blockState = new CompoundTag();
        blockState.putString("Name", blockId);
        tag.put("block_state", blockState);
        tag.put("transformation", buildScaleTransformation(sx, sy, sz));
        tag.putBoolean("Glowing", true);
        tag.putInt("glow_color_override", glowColor);
        tag.putFloat("view_range", 2.0f);
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(x, y, z);

        sendDisplayPackets(viewer, display);
        spawned.add(entityId);
    }

    private static void spawnTextDisplay(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double x,
            final double y,
            final double z,
            final String text,
            final List<Integer> spawned
    ) {
        final int entityId = nextVirtualId();
        final Display.TextDisplay display = new Display.TextDisplay(EntityType.TEXT_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(x, y, z);

        final CompoundTag tag = new CompoundTag();
        tag.putString("text", Component.Serializer.toJson(
                Component.literal(text).withStyle(ChatFormatting.WHITE),
                level.registryAccess()));
        tag.putString("billboard", "center");
        tag.putString("alignment", "center");
        tag.putBoolean("see_through", false);
        tag.putBoolean("shadow", false);
        tag.putBoolean("default_background", false);
        tag.putByte("text_opacity", (byte) -1);
        tag.putInt("background", 0x80000000);
        tag.putInt("line_width", 260);
        tag.putFloat("view_range", 1.5f);
        tag.put("transformation", buildScaleTransformation(0.65f, 0.65f, 0.65f));
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(x, y, z);

        sendDisplayPackets(viewer, display);
        spawned.add(entityId);
    }

    private static void sendDisplayPackets(final ServerPlayer viewer, final Display entity) {
        viewer.connection.send(new ClientboundAddEntityPacket(
                entity.getId(),
                entity.getUUID(),
                entity.getX(),
                entity.getY(),
                entity.getZ(),
                0.0f,
                0.0f,
                entity.getType(),
                0,
                Vec3.ZERO,
                0.0d
        ));
        final List<SynchedEntityData.DataValue<?>> values =
                entity.getEntityData().getNonDefaultValues();
        if (values != null && !values.isEmpty()) {
            viewer.connection.send(new ClientboundSetEntityDataPacket(entity.getId(), values));
        }
    }

    private static CompoundTag buildScaleTransformation(
            final float sx,
            final float sy,
            final float sz
    ) {
        final CompoundTag t = new CompoundTag();
        t.put("translation", floatList(0.0f, 0.0f, 0.0f));
        t.put("left_rotation", floatList(0.0f, 0.0f, 0.0f, 1.0f));
        t.put("scale", floatList(sx, sy, sz));
        t.put("right_rotation", floatList(0.0f, 0.0f, 0.0f, 1.0f));
        return t;
    }

    private static ListTag floatList(final float... values) {
        final ListTag list = new ListTag();
        for (final float v : values) {
            list.add(FloatTag.valueOf(v));
        }
        return list;
    }

    private static void emitLine(
            final ServerPlayer viewer,
            final ServerLevel level,
            final DustParticleOptions dust,
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2
    ) {
        final double dx = x2 - x1;
        final double dy = y2 - y1;
        final double dz = z2 - z1;
        final double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        final int steps = Math.max(2, Math.min(20, (int) Math.ceil(len * 2.0d)));
        for (int i = 0; i <= steps; i++) {
            final double t = (double) i / steps;
            level.sendParticles(
                    viewer, dust, true,
                    x1 + dx * t, y1 + dy * t, z1 + dz * t,
                    1, 0.0d, 0.0d, 0.0d, 0.0d
            );
        }
    }

    private static DustParticleOptions dustFor(final NavLinkType type) {
        return switch (type) {
            case WALK -> DUST_WALK;
            case JUMP -> DUST_JUMP;
            case DROP -> DUST_DROP;
            case CROUCH -> DUST_CROUCH;
            case LADDER -> DUST_LADDER;
        };
    }

    private static int nextVirtualId() {
        final int id = VIRTUAL_ENTITY_IDS.incrementAndGet();
        if (id > 2_100_000_000) {
            VIRTUAL_ENTITY_IDS.set(1_900_000_000);
        }
        return id;
    }
}
