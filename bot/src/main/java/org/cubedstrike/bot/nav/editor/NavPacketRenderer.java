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
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.BotManager;
import org.cubedstrike.bot.ai.BotBrain;
import org.cubedstrike.bot.nav.FunnelSmoother;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavConnection;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.joml.Quaternionf;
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
    private static final java.lang.reflect.Field SYNCHED_ITEMS_BY_ID_FIELD = resolveSynchedItemsField();

    private static java.lang.reflect.Field resolveSynchedItemsField() {
        try {
            final java.lang.reflect.Field f = SynchedEntityData.class.getDeclaredField("itemsById");
            f.setAccessible(true);
            return f;
        } catch (final Throwable ignored) {
            return null;
        }
    }

    private static List<SynchedEntityData.DataValue<?>> packAllEntityData(final SynchedEntityData data) {
        if (SYNCHED_ITEMS_BY_ID_FIELD != null) {
            try {
                final SynchedEntityData.DataItem<?>[] items =
                        (SynchedEntityData.DataItem<?>[]) SYNCHED_ITEMS_BY_ID_FIELD.get(data);
                if (items != null && items.length > 0) {
                    final List<SynchedEntityData.DataValue<?>> all = new ArrayList<>(items.length);
                    for (final SynchedEntityData.DataItem<?> item : items) {
                        if (item != null) {
                            all.add(item.value());
                        }
                    }
                    return all;
                }
            } catch (final Throwable ignored) {
            }
        }
        final List<SynchedEntityData.DataValue<?>> fallback = data.getNonDefaultValues();
        return fallback == null ? List.of() : fallback;
    }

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
        final List<Integer> blockIds = session.spawnedEntityIds();
        final List<Integer> textIds = session.showTextIds();
        if (blockIds.isEmpty() && textIds.isEmpty()) {
            return;
        }
        final int[] ids = new int[blockIds.size() + textIds.size()];
        int k = 0;
        for (final int id : blockIds) {
            ids[k++] = id;
        }
        for (final int id : textIds) {
            ids[k++] = id;
        }
        blockIds.clear();
        textIds.clear();
        session.setLastRenderSignature("");
        if (viewer != null && viewer.connection != null) {
            viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }
    public static void clearDebug(final ServerPlayer viewer, final NavEditorSession session) {
        final List<Integer> segIds = session.debugSegmentIds();
        final List<Integer> cubeIds = session.debugCubeIds();
        final List<Integer> textIds = session.debugTextIds();
        if (segIds.isEmpty() && cubeIds.isEmpty() && textIds.isEmpty()) {
            return;
        }
        final int[] ids = new int[segIds.size() + cubeIds.size() + textIds.size()];
        int k = 0;
        for (final int id : segIds) {
            ids[k++] = id;
        }
        for (final int id : cubeIds) {
            ids[k++] = id;
        }
        for (final int id : textIds) {
            ids[k++] = id;
        }
        segIds.clear();
        cubeIds.clear();
        textIds.clear();
        if (viewer != null && viewer.connection != null) {
            viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }

    public static void clearMemory(final ServerPlayer viewer, final NavEditorSession session) {
        final List<Integer> plateIds = session.memoryPlateIds();
        final List<Integer> textIds = session.memoryTextIds();
        if (plateIds.isEmpty() && textIds.isEmpty()) {
            return;
        }
        final int[] ids = new int[plateIds.size() + textIds.size()];
        int k = 0;
        for (final int id : plateIds) {
            ids[k++] = id;
        }
        for (final int id : textIds) {
            ids[k++] = id;
        }
        plateIds.clear();
        textIds.clear();
        if (viewer != null && viewer.connection != null) {
            viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }

    static void clearMarker(ServerPlayer viewer, NavEditorSession session) {
        if (viewer != null && viewer.connection != null) trimPool(viewer, session.markerIds, 0);
        session.markerIds.clear();
        session.markerWorld = null;
        session.markerPoint = null;
    }

    static void tickMarker(ServerPlayer viewer, NavEditorSession session, int tick) {
        var p = session.markerPoint;
        if (p == null) return;
        int age = tick - session.markerStart;
        if (age >= 100 || !viewer.serverLevel().dimension().equals(session.markerWorld)) {
            clearMarker(viewer, session);
            return;
        }
        if (age % 5 != 0) return;
        boolean alternate = (age / 5) % 2 != 0;
        // Both shapes use the same pool. Keep the facing bar below eye level.
        int[] cursors = {0, 0};
        upsertCube(viewer, viewer.serverLevel(), p.x(), p.y()+0.18, p.z(), 0.36f,
                alternate ? "minecraft:lime_concrete" : "minecraft:cyan_concrete",
                alternate ? 0x88FF22 : 0x00FFFF, session.markerIds, cursors);
        cursors[0] = cursors[1];
        var dir = Vec3.directionFromRotation(p.pitch(), p.yaw());
        upsertSegment(viewer, viewer.serverLevel(), p.x(), p.y()+0.18, p.z(),
                p.x()+dir.x*2.0, p.y()+0.18+dir.y*2.0, p.z()+dir.z*2.0, 0.085f,
                alternate ? "minecraft:orange_concrete" : "minecraft:yellow_concrete",
                alternate ? 0xFF8800 : 0xFFFF22, session.markerIds, cursors);
    }

    static void clearQuery(ServerPlayer viewer, NavEditorSession session) {
        if (viewer != null && viewer.connection != null) {
            trimPool(viewer, session.queryIds, 0);
        }
        session.queryIds.clear();
        if (!session.showEnabled() && session.queryArea != -1) clear(viewer, session);
        session.queryArea = -1;
        session.queryPanels = List.of();
        session.queryPosition = null;
        session.queryUp = null;
    }

    static void renderQuery(ServerPlayer viewer, NavEditorSession session, NavMesh mesh, AreaQuery hit) {
        boolean changed = session.queryPanels.isEmpty() || session.queryArea != hit.area().id()
                || session.queryRevision != session.editRevision();
        if (changed) {
            session.queryArea = hit.area().id();
            session.queryRevision = session.editRevision();
            session.queryPanels = hit.panels(mesh);
            var cursor = session.querySelection;
            if (cursor != null && cursor.valid(mesh) && cursor.area() == hit.area()) {
                int card = cursor.index() + 1;
                var marked = new ArrayList<>(session.queryPanels);
                marked.set(card, "§a▶ " + marked.get(card));
                session.queryPanels = marked;
            }
        }
        final double distance = 4.0;
        Vec3 forward = viewer.getLookAngle();
        Vec3 center = viewer.getEyePosition().add(forward.scale(distance));
        Vec3 up = viewer.getUpVector(1.0f);
        Vec3 right = forward.cross(up).normalize();
        if (!changed && session.queryPosition.distanceToSqr(center) < 0.001
                && session.queryUp.distanceToSqr(up) < 0.0001) return;
        session.queryPosition = center;
        session.queryUp = up;
        int[] cursors = new int[3];
        int count = session.queryPanels.size();
        for (int i = 0; i < count; i++) {
            String text = session.queryPanels.get(i);
            var layout = AreaQuery.layout(i, count, text);
            Vec3 pos = center.add(up.scale(distance * layout.up())).add(right.scale(distance * layout.right()));
            upsertStyledTextDisplay(viewer, viewer.serverLevel(), pos.x, pos.y, pos.z, text,
                    ChatFormatting.WHITE, (float) (layout.scale() * distance), true,
                    session.queryIds, cursors, layout.width());
        }
        trimPool(viewer, session.queryIds, count);
    }

    public static void clearSplitPreview(final ServerPlayer viewer, final NavEditorSession session) {
        final List<Integer> ids = session.splitPreviewIds();
        if (ids.isEmpty()) {
            return;
        }
        final int[] arr = ids.stream().mapToInt(Integer::intValue).toArray();
        ids.clear();
        if (viewer != null && viewer.connection != null) {
            viewer.connection.send(new ClientboundRemoveEntitiesPacket(arr));
        }
    }

    /**
     * Renders live temporary preview visuals while the admin holds the Split Tool:
     * - A glowing red axial cut line across the aimed area (tracks view & position).
     * - If corner 1 of a box-split is set, a glowing cyan preview box from corner 1 to the
     *   current aimed cell (when still within the same area) or around corner 1 itself.
     */
    public static void renderSplitPreviewTick(
            final ServerPlayer viewer,
            final NavMesh mesh,
            final NavEditorSession session,
            final NavEditorManager.SplitAim aim
    ) {
        if (viewer == null || viewer.connection == null || mesh == null) {
            return;
        }
        final ServerLevel level = viewer.serverLevel();
        final List<Integer> pool = session.splitPreviewIds();
        final int[] cursors = new int[]{0};

        // 1. Axial cut line preview on the aimed area.
        if (aim != null && aim.canAxisSplit()) {
            final NavArea area = aim.area();
            final double y = area.y() + 0.08d;
            final float thick = 0.08f;
            if (aim.splitAlongX()) {
                final float lenZ = (float) (area.maxZ() - area.minZ() + 1);
                upsertBar(viewer, level,
                        aim.splitCoord() - thick * 0.5d, y, area.minZ(),
                        thick, thick, lenZ,
                        "minecraft:red_concrete", 0xFF3333, true, pool, cursors);
            } else {
                final float lenX = (float) (area.maxX() - area.minX() + 1);
                upsertBar(viewer, level,
                        area.minX(), y, aim.splitCoord() - thick * 0.5d,
                        lenX, thick, thick,
                        "minecraft:red_concrete", 0xFF3333, true, pool, cursors);
            }
        }

        // 2. Box-split corner 1 / sub-rectangle preview.
        if (session.hasSplitCorner1()) {
            final NavArea base = mesh.area(session.splitTargetAreaId());
            if (base != null) {
                final int x1 = session.splitCorner1X();
                final int z1 = session.splitCorner1Z();
                final int x2 = (aim != null && aim.area().id() == base.id()) ? aim.cellX() : x1;
                final int z2 = (aim != null && aim.area().id() == base.id()) ? aim.cellZ() : z1;
                final double minX = Math.min(x1, x2);
                final double maxX = Math.max(x1, x2) + 1.0d;
                final double minZ = Math.min(z1, z2);
                final double maxZ = Math.max(z1, z2) + 1.0d;
                final double y = base.y() + 0.10d;
                final float t = 0.07f;
                final float lenX = (float) (maxX - minX);
                final float lenZ = (float) (maxZ - minZ);
                upsertBar(viewer, level, minX, y, minZ, lenX, t, t,
                        "minecraft:light_blue_concrete", 0x33DDFF, true, pool, cursors);
                upsertBar(viewer, level, minX, y, maxZ - t, lenX, t, t,
                        "minecraft:light_blue_concrete", 0x33DDFF, true, pool, cursors);
                upsertBar(viewer, level, minX, y, minZ, t, t, lenZ,
                        "minecraft:light_blue_concrete", 0x33DDFF, true, pool, cursors);
                upsertBar(viewer, level, maxX - t, y, minZ, t, t, lenZ,
                        "minecraft:light_blue_concrete", 0x33DDFF, true, pool, cursors);
            }
        }

        trimPool(viewer, pool, cursors[0]);
    }

    /**
     * Renders live team visibility memory (NavAreas colored green/yellow/red by how recently
     * cleared by the team), shared team intel callouts, and recent per-bot auditory cues.
     */
    public static void renderMemoryTick(
            final ServerPlayer viewer,
            final String arenaName,
            final ArenaBotSnapshot snapshot,
            final NavMesh mesh,
            final java.util.Collection<BotManager.ManagedBot> bots,
            final NavEditorSession session
    ) {
        if (viewer == null || viewer.connection == null || mesh == null) {
            return;
        }
        final ServerLevel level = viewer.serverLevel();
        String team = session.memoryTeam();
        if ("AUTO".equalsIgnoreCase(team)) {
            team = "CT";
            if (snapshot != null) {
                for (final BotPlayerSnapshot p : snapshot.players()) {
                    if (p.uuid().equals(viewer.getUUID()) && ("CT".equals(p.team()) || "T".equals(p.team()))) {
                        team = p.team();
                        break;
                    }
                }
            }
        }
        final String resolvedTeam = team.toUpperCase(java.util.Locale.ROOT);
        final Map<Integer, Long> clearedMap = BotBrain.teamClearedAreasSnapshot(arenaName, resolvedTeam);
        final long gameTick = level.getGameTime();

        final List<Integer> platePool = session.memoryPlateIds();
        final List<Integer> textPool = session.memoryTextIds();
        final int[] cursors = new int[]{0, 0}; // [0]=plateCursor, [1]=textCursor

        // 1. Render nearest <= 90 NavAreas within 36 blocks colored by team clearance freshness.
        final List<NavArea> nearby = new ArrayList<>();
        for (final NavArea area : mesh.areas()) {
            final double dx = area.centerX() - viewer.getX();
            final double dz = area.centerZ() - viewer.getZ();
            if (dx * dx + dz * dz <= 36.0d * 36.0d && Math.abs(area.y() - viewer.getY()) <= 14.0d) {
                nearby.add(area);
            }
        }
        nearby.sort((a, b) -> Double.compare(
                Math.pow(a.centerX() - viewer.getX(), 2) + Math.pow(a.centerZ() - viewer.getZ(), 2),
                Math.pow(b.centerX() - viewer.getX(), 2) + Math.pow(b.centerZ() - viewer.getZ(), 2)));
        final int maxAreas = Math.min(90, nearby.size());
        for (int i = 0; i < maxAreas; i++) {
            final NavArea area = nearby.get(i);
            final Long lastCleared = clearedMap.get(area.id());
            final long age = lastCleared == null ? Long.MAX_VALUE : Math.max(0L, gameTick - lastCleared);
            final String blockId;
            final int glowColor;
            if (age < 100L) {
                blockId = "minecraft:lime_stained_glass";
                glowColor = 0x55FF55;
            } else if (age < 200L) {
                blockId = "minecraft:yellow_stained_glass";
                glowColor = 0xFFFF55;
            } else {
                blockId = "minecraft:red_stained_glass";
                glowColor = 0xFF4444;
            }
            final float sx = Math.max(0.8f, (area.maxX() - area.minX() + 1) - 0.08f);
            final float sz = Math.max(0.8f, (area.maxZ() - area.minZ() + 1) - 0.08f);
            upsertMemoryPlate(
                    viewer, level,
                    area.minX() + 0.04d, area.y() + 0.03d, area.minZ() + 0.04d,
                    sx, 0.04f, sz,
                    blockId, glowColor, platePool, cursors);
        }

        // 2. Shared team intel callout marker.
        final BotBrain.TeamIntelSnapshot intel = BotBrain.teamIntelSnapshot(arenaName, resolvedTeam);
        if (intel != null) {
            final BotPosition p = intel.pos();
            upsertMemoryPlate(
                    viewer, level,
                    p.x() - 0.22d, p.y() + 0.25d, p.z() - 0.22d,
                    0.44f, 0.44f, 0.44f,
                    "minecraft:magenta_concrete", 0xFF55FF, platePool, cursors);
            final String label = String.format(java.util.Locale.ROOT,
                    "[%s] %s\n(%.1fs前)",
                    resolvedTeam,
                    intel.teammateDied() ? "☠ 队友阵亡报点" : "★ 队内共享敌情",
                    intel.ageMs() / 1000.0d);
            upsertMemoryText(viewer, level, p.x(), p.y() + 1.15d, p.z(),
                    label, ChatFormatting.LIGHT_PURPLE, textPool, cursors);
        }

        // 3. Recent per-bot auditory cues for bots on this team.
        if (bots != null) {
            for (final BotManager.ManagedBot entry : bots) {
                if (!arenaName.equalsIgnoreCase(entry.arenaName())
                        || entry.player().isRemoved()
                        || entry.player().serverLevel() != level
                        || entry.brain().state() == BotBrain.State.DEAD) {
                    continue;
                }
                String botTeam = "";
                if (snapshot != null) {
                    for (final BotPlayerSnapshot p : snapshot.players()) {
                        if (p.uuid().equals(entry.player().getUUID())) {
                            botTeam = p.team();
                            break;
                        }
                    }
                }
                if (!resolvedTeam.equals(botTeam)) {
                    continue;
                }
                final BotBrain.AudioCueSnapshot cue = entry.brain().recentAudioCueSnapshot();
                if (cue == null) {
                    continue;
                }
                final BotPosition cp = cue.pos();
                final boolean urgent = "PLANT_OR_DEFUSE".equals(cue.kind()) || "RELOAD".equals(cue.kind());
                upsertMemoryPlate(
                        viewer, level,
                        cp.x() - 0.18d, cp.y() + 0.35d, cp.z() - 0.18d,
                        0.36f, 0.36f, 0.36f,
                        urgent ? "minecraft:gold_block" : "minecraft:cyan_concrete",
                        urgent ? 0xFFCC00 : 0x33FFFF,
                        platePool, cursors);
                final String cueLabel = String.format(java.util.Locale.ROOT,
                        "♪ [%s] %s\n(%.1fs前)",
                        cue.kind(), entry.player().getGameProfile().getName(), cue.ageTicks() * 0.05d);
                upsertMemoryText(viewer, level, cp.x(), cp.y() + 1.15d, cp.z(),
                        cueLabel, urgent ? ChatFormatting.GOLD : ChatFormatting.AQUA, textPool, cursors);
            }
        }

        trimPool(viewer, platePool, cursors[0]);
        trimPool(viewer, textPool, cursors[1]);
    }

    private static void upsertMemoryPlate(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double x, final double y, final double z,
            final float sx, final float sy, final float sz,
            final String blockId,
            final int glowColor,
            final List<Integer> pool,
            final int[] cursors
    ) {
        final int idx = cursors[0]++;
        final boolean reuse = idx < pool.size();
        final int entityId = reuse ? pool.get(idx) : nextVirtualId();
        if (!reuse) {
            pool.add(entityId);
        }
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

        sendUpsertDisplayPackets(viewer, display, reuse);
    }

    private static void upsertMemoryText(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double x, final double y, final double z,
            final String text,
            final ChatFormatting color,
            final List<Integer> pool,
            final int[] cursors
    ) {
        final int idx = cursors[1]++;
        final boolean reuse = idx < pool.size();
        final int entityId = reuse ? pool.get(idx) : nextVirtualId();
        if (!reuse) {
            pool.add(entityId);
        }
        final Display.TextDisplay display = new Display.TextDisplay(EntityType.TEXT_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(x, y, z);

        final CompoundTag tag = new CompoundTag();
        tag.putString("text", Component.Serializer.toJson(
                Component.literal(text).withStyle(color),
                level.registryAccess()));
        tag.putString("billboard", "center");
        tag.putString("alignment", "center");
        tag.putBoolean("see_through", true);
        tag.putBoolean("shadow", false);
        tag.putBoolean("default_background", false);
        tag.putByte("text_opacity", (byte) -1);
        tag.putInt("background", 0x90000000);
        tag.putInt("line_width", 260);
        tag.putFloat("view_range", 2.5f);
        tag.put("transformation", buildScaleTransformation(0.52f, 0.52f, 0.52f));
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(x, y, z);

        sendUpsertDisplayPackets(viewer, display, reuse);
    }

    /**
     * Renders live per-bot pathfinding debug view (overhead TextDisplay + BlockDisplay path segments
     * + goal BlockDisplay marker and TextDisplay) strictly to the viewing admin via packets.
     *
     * <p>Reuses pooled virtual entity IDs in-place via teleport + entity data updates instead of
     * destroying and recreating entities every refresh, eliminating client-side flicker.</p>
     */
    public static void renderBotDebugTick(
            final ServerPlayer viewer,
            final String arenaName,
            final ArenaBotSnapshot snapshot,
            final java.util.Collection<BotManager.ManagedBot> bots,
            final NavEditorSession session
    ) {
        if (viewer == null || viewer.connection == null) {
            return;
        }
        if (bots == null || bots.isEmpty()) {
            clearDebug(viewer, session);
            return;
        }
        final ServerLevel level = viewer.serverLevel();
        final List<Integer> segPool = session.debugSegmentIds();
        final List<Integer> cubePool = session.debugCubeIds();
        final List<Integer> textPool = session.debugTextIds();
        final int[] cursors = new int[]{0, 0, 0}; // [0]=segCursor, [1]=cubeCursor, [2]=textCursor

        for (final BotManager.ManagedBot entry : bots) {
            if (!arenaName.equalsIgnoreCase(entry.arenaName())) {
                continue;
            }
            final var bot = entry.player();
            if (bot.isRemoved() || bot.serverLevel() != level) {
                continue;
            }
            final BotBrain brain = entry.brain();
            if (brain.state() == BotBrain.State.DEAD) {
                continue;
            }
            final String botName = bot.getGameProfile().getName();
            String team = "?";
            if (snapshot != null) {
                for (final BotPlayerSnapshot p : snapshot.players()) {
                    if (p.uuid().equals(bot.getUUID())) {
                        team = p.team();
                        break;
                    }
                }
            }
            final boolean isCt = "CT".equals(team);
            final boolean isT = "T".equals(team);
            final ChatFormatting teamColor = isCt ? ChatFormatting.AQUA
                    : (isT ? ChatFormatting.GOLD : ChatFormatting.WHITE);
            final String pathBlock = isCt ? "minecraft:light_blue_concrete"
                    : (isT ? "minecraft:orange_concrete" : "minecraft:white_concrete");
            final int glowColor = isCt ? 0x55CCFF : (isT ? 0xFF9933 : 0xFFFFFF);

            final BotPosition goal = brain.currentGoal();
            final List<FunnelSmoother.SmoothWaypoint> path = brain.currentPath();
            final int pathIdx = Math.max(0, Math.min(brain.pathIndex(), path.size()));

            // 1. Overhead TextDisplay above the bot's head.
            final StringBuilder head = new StringBuilder();
            head.append("[").append(team).append("] ").append(botName)
                    .append(" (").append(brain.difficulty().name())
                    .append("/").append(brain.personality().displayName()).append(")");
            head.append("\n").append(brain.state().name())
                    .append(" | step ").append(pathIdx).append("/").append(path.size())
                    .append(" | stuck=").append(bot.stuckTicks());
            if (goal != null) {
                final double dist = Math.sqrt(
                        Math.pow(goal.x() - bot.getX(), 2)
                                + Math.pow(goal.y() - bot.getY(), 2)
                                + Math.pow(goal.z() - bot.getZ(), 2));
                head.append(String.format(java.util.Locale.ROOT,
                        "\nGoal: (%.1f, %.1f, %.1f) [%.1fm]",
                        goal.x(), goal.y(), goal.z(), dist));
            } else {
                head.append("\nGoal: none");
            }
            final String spotKey = brain.reservedSpotKey();
            if (spotKey != null && !spotKey.isEmpty()) {
                final String[] parts = spotKey.split("\\|");
                if (parts.length >= 4) {
                    head.append("\nSpot: ").append(parts[2]).append(" #").append(parts[3]);
                }
            }
            if (brain.stuckEscapeTarget() != null) {
                head.append("\n[ESCAPING]");
            }
            if (brain.isTradeSwinging()) {
                head.append("\n[TRADE SWING]");
            } else if (brain.isFollowingBuddy()) {
                head.append("\n[BUDDY]");
            }
            final BotBrain.ThrowDebugSnapshot throwSnap = brain.throwDebugSnapshot();
            if (throwSnap != null) {
                if (throwSnap.released()) {
                    head.append("\n[THROWN] ").append(throwSnap.throwableId())
                            .append(" (").append(throwSnap.intent()).append(")");
                } else {
                    final int pct = Math.min(100, (int) Math.round(
                            (throwSnap.usingTicks() * 100.0d) / Math.max(1, throwSnap.prepareTicks())));
                    head.append(String.format(java.util.Locale.ROOT,
                            "\n[THROW] %s (%s)%s\nProg: %d/%dt (%d%%) %s p=%.1f",
                            throwSnap.throwableId(), throwSnap.intent(),
                            throwSnap.prepareTicks() > 17 ? " [COOK]" : "",
                            throwSnap.usingTicks(), throwSnap.prepareTicks(), pct,
                            throwSnap.aligned() ? "AIM-OK" : "AIMING",
                            throwSnap.solvedPitch()));
                }
            }
            upsertStyledTextDisplay(
                    viewer, level,
                    bot.getX(), bot.getY() + 2.45d, bot.getZ(),
                    head.toString(), teamColor, 0.55f, true, textPool, cursors
            );

            // 2. BlockDisplay polyline along remaining planned path waypoints.
            double prevX = bot.getX();
            double prevY = bot.getY() + 0.18d;
            double prevZ = bot.getZ();
            int segmentsEmitted = 0;

            if (brain.stuckEscapeTarget() != null) {
                final BotPosition esc = brain.stuckEscapeTarget();
                upsertSegment(viewer, level,
                        prevX, prevY, prevZ,
                        esc.x(), esc.y() + 0.18d, esc.z(),
                        0.07f, "minecraft:red_concrete", 0xFF3333, segPool, cursors);
            }

            for (int i = pathIdx; i < path.size() && segmentsEmitted < 24; i++) {
                final FunnelSmoother.SmoothWaypoint wp = path.get(i);
                final double nx = wp.x();
                final double ny = wp.y() + 0.18d;
                final double nz = wp.z();
                final String segBlock = segmentBlockFor(wp.linkType(), pathBlock);
                final int segGlow = segmentGlowFor(wp.linkType(), glowColor);
                upsertSegment(viewer, level, prevX, prevY, prevZ, nx, ny, nz,
                        0.06f, segBlock, segGlow, segPool, cursors);
                if (i < path.size() - 1) {
                    upsertCube(viewer, level, nx, ny, nz, 0.14f, segBlock, segGlow, cubePool, cursors);
                }
                prevX = nx;
                prevY = ny;
                prevZ = nz;
                segmentsEmitted++;
            }

            // 3. Goal BlockDisplay marker + goal TextDisplay.
            final BotPosition markerPos = goal != null
                    ? goal
                    : (!path.isEmpty()
                    ? new BotPosition(path.get(path.size() - 1).x(),
                    path.get(path.size() - 1).y(),
                    path.get(path.size() - 1).z())
                    : null);
            if (markerPos != null) {
                if (segmentsEmitted == 0) {
                    upsertSegment(viewer, level,
                            prevX, prevY, prevZ,
                            markerPos.x(), markerPos.y() + 0.18d, markerPos.z(),
                            0.06f, pathBlock, glowColor, segPool, cursors);
                }
                upsertCube(viewer, level,
                        markerPos.x(), markerPos.y() + 0.20d, markerPos.z(),
                        0.28f, pathBlock, glowColor, cubePool, cursors);
                final String goalText = String.format(java.util.Locale.ROOT,
                        "◎ %s\n(%.1f, %.1f, %.1f) [%s]",
                        botName, markerPos.x(), markerPos.y(), markerPos.z(), brain.state().name());
                upsertStyledTextDisplay(
                        viewer, level,
                        markerPos.x(), markerPos.y() + 0.85d, markerPos.z(),
                        goalText, teamColor, 0.50f, true, textPool, cursors
                );
            }

            // 4. Throwable debug view: predicted parabolic trajectory (lime), predicted landing
            //    point (lime cube + label), and original target intent marker (magenta).
            if (throwSnap != null) {
                final List<double[]> trail = throwSnap.trajectory();
                for (int i = 0; i + 1 < trail.size() && i < 36; i++) {
                    final double[] a = trail.get(i);
                    final double[] b = trail.get(i + 1);
                    upsertSegment(viewer, level,
                            a[0], a[1], a[2],
                            b[0], b[1], b[2],
                            0.055f, "minecraft:lime_concrete", 0x55FF55, segPool, cursors);
                }
                final List<double[]> actualTrail = throwSnap.actualTrajectory();
                for (int i = 0; i + 1 < actualTrail.size() && i < 40; i++) {
                    final double[] a = actualTrail.get(i);
                    final double[] b = actualTrail.get(i + 1);
                    upsertSegment(viewer, level,
                            a[0], a[1], a[2],
                            b[0], b[1], b[2],
                            0.045f, "minecraft:orange_concrete", 0xFF8800, segPool, cursors);
                }
                final BotPosition land = throwSnap.predictedLanding();
                final BotPosition target = throwSnap.targetPos();
                if (land != null) {
                    upsertCube(viewer, level,
                            land.x(), land.y() + 0.12d, land.z(),
                            0.24f, "minecraft:lime_concrete", 0x55FF55, cubePool, cursors);
                    final double miss = target == null ? 0.0d : Math.sqrt(
                            Math.pow(land.x() - target.x(), 2)
                                    + Math.pow(land.y() - target.y(), 2)
                                    + Math.pow(land.z() - target.z(), 2));
                    final String statusTag = throwSnap.released()
                            ? "已松手"
                            : String.format(java.util.Locale.ROOT, "拉环 %d/%dt",
                            throwSnap.usingTicks(), throwSnap.prepareTicks());
                    final String landText = String.format(java.util.Locale.ROOT,
                            "✦ 预测落点 [%s]\n%s | %s\n%s (偏=%.1fm)",
                            botName, throwSnap.throwableId(), throwSnap.intent(), statusTag, miss);
                    upsertStyledTextDisplay(
                            viewer, level,
                            land.x(), land.y() + 0.90d, land.z(),
                            landText, ChatFormatting.GREEN, 0.48f, true, textPool, cursors
                    );
                }
                if (target != null) {
                    upsertCube(viewer, level,
                            target.x(), target.y() + 0.12d, target.z(),
                            0.22f, "minecraft:magenta_concrete", 0xFF55FF, cubePool, cursors);
                    final String targetText = String.format(java.util.Locale.ROOT,
                            "◎ 投掷目标 [%s]\n%s (%.1f, %.1f, %.1f)",
                            botName, throwSnap.intent(), target.x(), target.y(), target.z());
                    upsertStyledTextDisplay(
                            viewer, level,
                            target.x(), target.y() + 0.55d, target.z(),
                            targetText, ChatFormatting.LIGHT_PURPLE, 0.44f, true, textPool, cursors
                    );
                }
            }
        }

        // Remove only surplus pooled entities if the active count shrank.
        trimPool(viewer, segPool, cursors[0]);
        trimPool(viewer, cubePool, cursors[1]);
        trimPool(viewer, textPool, cursors[2]);
    }

    private static void trimPool(
            final ServerPlayer viewer,
            final List<Integer> pool,
            final int usedCount
    ) {
        if (pool.size() <= usedCount) {
            return;
        }
        final int surplus = pool.size() - usedCount;
        final int[] removeIds = new int[surplus];
        for (int i = 0; i < surplus; i++) {
            removeIds[i] = pool.remove(pool.size() - 1);
        }
        viewer.connection.send(new ClientboundRemoveEntitiesPacket(removeIds));
    }

    private static String segmentBlockFor(final NavLinkType type, final String defaultWalkBlock) {
        return switch (type) {
            case WALK -> defaultWalkBlock;
            case JUMP -> "minecraft:yellow_concrete";
            case DROP -> "minecraft:cyan_concrete";
            case CROUCH -> "minecraft:purple_concrete";
            case LADDER -> "minecraft:white_concrete";
        };
    }

    private static int segmentGlowFor(final NavLinkType type, final int defaultWalkGlow) {
        return switch (type) {
            case WALK -> defaultWalkGlow;
            case JUMP -> 0xFFFF55;
            case DROP -> 0x55FFFF;
            case CROUCH -> 0xCC55FF;
            case LADDER -> 0xFFFFFF;
        };
    }

    private static void upsertSegment(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2,
            final float thickness,
            final String blockId,
            final int glowColor,
            final List<Integer> pool,
            final int[] cursors
    ) {
        final double dx = x2 - x1;
        final double dy = y2 - y1;
        final double dz = z2 - z1;
        final double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 0.05d) {
            return;
        }
        final Vector3f dir = new Vector3f((float) (dx / len), (float) (dy / len), (float) (dz / len));
        final Quaternionf rot = new Quaternionf().rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), dir);
        // Avoid exact identity quaternion (0,0,0,1) so SynchedEntityData#getNonDefaultValues()
        // always emits left_rotation when reusing a previously rotated segment entity.
        if (Math.abs(rot.w) > 0.99999f) {
            rot.rotateY(0.0005f);
        }
        final Vector3f offset = new Vector3f(-thickness * 0.5f, -thickness * 0.5f, 0.0f).rotate(rot);

        final int idx = cursors[0]++;
        final boolean reuse = idx < pool.size();
        final int entityId = reuse ? pool.get(idx) : nextVirtualId();
        if (!reuse) {
            pool.add(entityId);
        }
        final Display.BlockDisplay display = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(x1, y1, z1);

        final CompoundTag tag = new CompoundTag();
        final CompoundTag blockState = new CompoundTag();
        blockState.putString("Name", blockId);
        tag.put("block_state", blockState);
        final CompoundTag t = new CompoundTag();
        t.put("translation", floatList(offset.x, offset.y, offset.z));
        t.put("left_rotation", floatList(rot.x, rot.y, rot.z, rot.w));
        t.put("scale", floatList(thickness, thickness, (float) len));
        t.put("right_rotation", floatList(0.0f, 0.0f, 0.0f, 1.0f));
        tag.put("transformation", t);
        tag.putBoolean("Glowing", true);
        tag.putInt("glow_color_override", glowColor);
        tag.putFloat("view_range", 2.5f);
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(x1, y1, z1);

        sendUpsertDisplayPackets(viewer, display, reuse);
    }

    private static void upsertCube(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double cx, final double cy, final double cz,
            final float size,
            final String blockId,
            final int glowColor,
            final List<Integer> pool,
            final int[] cursors
    ) {
        final float half = size * 0.5f;
        final int idx = cursors[1]++;
        final boolean reuse = idx < pool.size();
        final int entityId = reuse ? pool.get(idx) : nextVirtualId();
        if (!reuse) {
            pool.add(entityId);
        }
        final Display.BlockDisplay display = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(cx - half, cy - half, cz - half);

        final CompoundTag tag = new CompoundTag();
        final CompoundTag blockState = new CompoundTag();
        blockState.putString("Name", blockId);
        tag.put("block_state", blockState);
        tag.put("transformation", buildScaleTransformation(size, size, size));
        tag.putBoolean("Glowing", true);
        tag.putInt("glow_color_override", glowColor);
        tag.putFloat("view_range", 2.5f);
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(cx - half, cy - half, cz - half);

        sendUpsertDisplayPackets(viewer, display, reuse);
    }

    private static void upsertStyledTextDisplay(ServerPlayer viewer, ServerLevel level,
            double x, double y, double z, String text, ChatFormatting color, float scale,
            boolean seeThrough, List<Integer> pool, int[] cursors) {
        upsertStyledTextDisplay(viewer, level, x, y, z, text, color, scale, seeThrough, pool, cursors, 280);
    }

    private static void upsertStyledTextDisplay(ServerPlayer viewer, ServerLevel level,
            double x, double y, double z, String text, ChatFormatting color, float scale,
            boolean seeThrough, List<Integer> pool, int[] cursors, int width) {
        final int idx = cursors[2]++;
        final boolean reuse = idx < pool.size();
        final int entityId = reuse ? pool.get(idx) : nextVirtualId();
        if (!reuse) {
            pool.add(entityId);
        }
        final Display.TextDisplay display = new Display.TextDisplay(EntityType.TEXT_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(x, y, z);

        final CompoundTag tag = new CompoundTag();
        tag.putString("text", Component.Serializer.toJson(
                Component.literal(text).withStyle(color),
                level.registryAccess()));
        tag.putString("billboard", "center");
        tag.putString("alignment", "center");
        tag.putBoolean("see_through", seeThrough);
        tag.putBoolean("shadow", false);
        tag.putBoolean("default_background", false);
        tag.putByte("text_opacity", (byte) -1);
        tag.putInt("background", width == 280 ? 0x90000000 : 0xF5101822);
        tag.putInt("line_width", width);
        tag.putFloat("view_range", 2.5f);
        tag.put("transformation", buildScaleTransformation(scale, scale, scale));
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(x, y, z);

        sendUpsertDisplayPackets(viewer, display, reuse);
    }

    private static void sendUpsertDisplayPackets(
            final ServerPlayer viewer,
            final Display entity,
            final boolean reuse
    ) {
        if (!reuse) {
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
        } else {
            viewer.connection.send(new ClientboundTeleportEntityPacket(entity));
        }
        final List<SynchedEntityData.DataValue<?>> values = reuse
                ? packAllEntityData(entity.getEntityData())
                : entity.getEntityData().getNonDefaultValues();
        if (values != null && !values.isEmpty()) {
            viewer.connection.send(new ClientboundSetEntityDataPacket(entity.getId(), values));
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
        final NavArea focus = !session.showEnabled() ? null : mesh.findNearestAreaForEditor(
                viewer.getX(), viewer.getY(), viewer.getZ(),
                viewer.getEyeY(), look.x, look.y, look.z);
        final var selected = session.showEnabled() ? session.selectedAreaIds() : java.util.Set.<Integer>of();
        final int focusId = focus == null ? -1 : focus.id();
        session.setFocusedAreaId(focusId);

        final int maxDepth = session.showMaxDepth();
        final int glowMaxDepth = session.glowMaxDepth();
        final boolean showConnections = session.showConnections();
        final String signature = mesh.arenaName()
                + "|" + focusId
                + "|d=" + maxDepth
                + "|g=" + glowMaxDepth
                + "|c=" + showConnections
                + "|" + selected + "|query=" + session.queryArea
                + "|" + session.multiSelectMode()
                + "|" + session.editRevision();

        final Map<Integer, Integer> visibleDepths = focus == null
                ? Map.of()
                : collectBfsAreas(mesh, focus.id(), maxDepth, 160);

        if (!signature.equals(session.lastRenderSignature())) {
            session.setLastRenderSignature(signature);
            final ServerLevel level = viewer.serverLevel();
            final List<Integer> blockPool = session.spawnedEntityIds();
            final List<Integer> textPool = session.showTextIds();
            final int[] cursors = new int[]{0, 0}; // [0]=blockCursor, [1]=textCursor

            // Draw each visible area exactly once, including selected/query-only areas outside BFS.
            final Map<Integer, Integer> frames = new LinkedHashMap<>(visibleDepths);
            for (int id : selected) frames.putIfAbsent(id, -1);
            if (session.queryArea != -1) frames.putIfAbsent(session.queryArea, -1);
            final Map<Integer, Integer> counts = new java.util.HashMap<>();
            for (var point : mesh.points()) counts.merge(point.areaId(), 1, Integer::sum);
            for (final Map.Entry<Integer, Integer> entry : frames.entrySet()) {
                final int areaId = entry.getKey();
                final int depth = entry.getValue();
                final NavArea area = mesh.area(areaId);
                if (area == null) {
                    continue;
                }
                var frame = AreaQuery.frame(areaId, focusId, selected.contains(areaId), session.queryArea);
                boolean highlight = frame == AreaQuery.Frame.SELECTED || frame == AreaQuery.Frame.QUERIED;
                String wireBlock = highlight ? "minecraft:lime_concrete" : wireBlockForDepth(depth);
                int glowColor = highlight ? 0x55FF55 : glowColorForDepth(depth);
                boolean glowing = highlight || depth <= glowMaxDepth;
                float thickness = depth == 0 ? 0.06f : highlight ? 0.05f : 0.045f;
                upsertWireframe(viewer, level, area, wireBlock, glowColor, glowing, thickness, blockPool, cursors);
                ChatFormatting areaColor = highlight ? ChatFormatting.GREEN : textColorForDepth(depth);
                upsertAreaCornerMarkers(viewer, level, area, counts.getOrDefault(areaId, 0),
                        areaColor, glowing, textPool, cursors);
                if (depth < 0) continue;

                final int xSize = area.maxX() - area.minX() + 1;
                final int zSize = area.maxZ() - area.minZ() + 1;

                if (depth == 0) {
                    final String yStr = Math.abs(area.y() - Math.rint(area.y())) < 1e-4d
                            ? String.valueOf((int) Math.rint(area.y()))
                            : String.format(java.util.Locale.ROOT, "%.2f", area.y());
                    final net.minecraft.network.chat.MutableComponent infoComp = Component.empty()
                            .append(Component.literal("#" + area.id())
                                    .withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD));
                    if (!area.placeName().isEmpty()) {
                        infoComp.append(Component.literal(" [" + area.placeName() + "]")
                                .withStyle(ChatFormatting.AQUA));
                    }
                    infoComp.append(Component.literal(
                            "\n[" + area.minX() + ".." + area.maxX()
                                    + ", y=" + yStr
                                    + ", " + area.minZ() + ".." + area.maxZ() + "] (" + xSize + "x" + zSize + ")")
                            .withStyle(ChatFormatting.GRAY));
                    infoComp.append(Component.literal("\nflags: ").withStyle(ChatFormatting.GRAY))
                            .append(Component.literal(area.flags().isEmpty()
                                            ? "-" : String.join(",", area.flags()))
                                    .withStyle(area.flags().isEmpty() ? ChatFormatting.WHITE : ChatFormatting.GOLD))
                            .append(Component.literal(" | conns: ").withStyle(ChatFormatting.GRAY))
                            .append(Component.literal(String.valueOf(area.connections().size()))
                                    .withStyle(ChatFormatting.AQUA));

                    upsertShowText(
                            viewer, level,
                            area.centerX(), area.y() + 1.35d, area.centerZ(),
                            infoComp, "center", null, 0.65f, false,
                            textPool, cursors
                    );
                } else {
                    final net.minecraft.network.chat.MutableComponent labelComp = Component.empty()
                            .append(Component.literal("#" + area.id()).withStyle(areaColor, ChatFormatting.BOLD));
                    if (!area.placeName().isEmpty()) {
                        labelComp.append(Component.literal(" [" + area.placeName() + "]")
                                .withStyle(ChatFormatting.WHITE));
                    }
                    labelComp.append(Component.literal(" (d" + depth + ")").withStyle(ChatFormatting.GRAY))
                            .append(Component.literal("\n" + xSize + "x" + zSize).withStyle(ChatFormatting.GRAY));
                    // Vertical billboard: stays upright (+Y up) while facing the player horizontally.
                    upsertShowText(
                            viewer, level,
                            area.centerX(), area.y() + 0.45d, area.centerZ(),
                            labelComp, "vertical", null, 0.58f, false,
                            textPool, cursors
                    );
                }

                // Connection labels: fixed face-up rotated along connection direction;
                // focused area direct connections use see_through=true, others stay false.
                if (showConnections && (depth == 0 || depth < maxDepth)) {
                    for (final NavConnection conn : area.connections()) {
                        final int targetId = conn.targetAreaId();
                        if (depth > 0 && (targetId == focusId || area.id() > targetId)) {
                            continue;
                        }
                        final NavArea target = mesh.area(targetId);
                        final boolean twoWay = target != null
                                && target.connectionTo(area.id()).isPresent();
                        final String arrow = twoWay ? "↔" : "→";
                        final ChatFormatting linkColor = linkTypeColor(conn.type());
                        final net.minecraft.network.chat.MutableComponent connComp = Component.empty()
                                .append(Component.literal(arrow + " ").withStyle(linkColor, ChatFormatting.BOLD))
                                .append(Component.literal("#" + targetId).withStyle(ChatFormatting.YELLOW))
                                .append(Component.literal(" [" + conn.type().name() + "]").withStyle(linkColor));

                        final double dirX = target != null
                                ? (target.centerX() - area.centerX())
                                : (conn.portalX() - area.centerX());
                        final double dirZ = target != null
                                ? (target.centerZ() - area.centerZ())
                                : (conn.portalZ() - area.centerZ());
                        final Quaternionf rot = buildFlatUpRotation(dirX, dirZ);
                        upsertShowText(
                                viewer, level,
                                conn.portalX(), conn.portalY() + 0.20d, conn.portalZ(),
                                connComp, "fixed", rot, 0.55f, depth == 0,
                                textPool, cursors
                        );
                    }
                }
            }

            // Selection order is independent of the frame's display priority.
            int order = 1;
            for (final int selId : selected) {
                final NavArea sel = mesh.area(selId);
                if (sel == null) {
                    order++;
                    continue;
                }
                final net.minecraft.network.chat.MutableComponent selComp = Component.empty()
                        .append(Component.literal("[" + order + "] ").withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD))
                        .append(Component.literal("#" + sel.id()).withStyle(ChatFormatting.YELLOW));
                upsertShowText(
                        viewer, level,
                        sel.centerX(), sel.y() + 0.65d, sel.centerZ(),
                        selComp, "vertical", null, 0.65f, true,
                        textPool, cursors
                );
                order++;
            }

            trimPool(viewer, blockPool, cursors[0]);
            trimPool(viewer, textPool, cursors[1]);
        }

        // 3. Emit colored connection particles for the focused area (and recursive layers up to maxDepth).
        if (emitParticles && showConnections && !visibleDepths.isEmpty()) {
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

    private static void upsertWireframe(
            final ServerPlayer viewer,
            final ServerLevel level,
            final NavArea area,
            final String blockId,
            final int glowColor,
            final boolean glowing,
            final float thickness,
            final List<Integer> blockPool,
            final int[] cursors
    ) {
        final double minX = area.minX();
        final double maxX = area.maxX() + 1.0d;
        final double minZ = area.minZ();
        final double maxZ = area.maxZ() + 1.0d;
        final double y = area.y() + 0.04d;
        final float lenX = (float) (maxX - minX);
        final float lenZ = (float) (maxZ - minZ);

        // North & South edges (along X)
        upsertBar(viewer, level, minX, y, minZ, lenX, thickness, thickness, blockId, glowColor, glowing, blockPool, cursors);
        upsertBar(viewer, level, minX, y, maxZ - thickness, lenX, thickness, thickness, blockId, glowColor, glowing, blockPool, cursors);
        // West & East edges (along Z)
        upsertBar(viewer, level, minX, y, minZ, thickness, thickness, lenZ, blockId, glowColor, glowing, blockPool, cursors);
        upsertBar(viewer, level, maxX - thickness, y, minZ, thickness, thickness, lenZ, blockId, glowColor, glowing, blockPool, cursors);
    }

    private static void upsertBar(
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
            final boolean glowing,
            final List<Integer> blockPool,
            final int[] cursors
    ) {
        final int idx = cursors[0]++;
        final boolean reuse = idx < blockPool.size();
        final int entityId = reuse ? blockPool.get(idx) : nextVirtualId();
        if (!reuse) {
            blockPool.add(entityId);
        }
        final Display.BlockDisplay display = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(x, y, z);

        final CompoundTag tag = new CompoundTag();
        final CompoundTag blockState = new CompoundTag();
        blockState.putString("Name", blockId);
        tag.put("block_state", blockState);
        tag.put("transformation", buildScaleTransformation(sx, sy, sz));
        tag.putBoolean("Glowing", glowing);
        if (glowing) {
            tag.putInt("glow_color_override", glowColor);
        }
        tag.putFloat("view_range", 2.0f);
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(x, y, z);

        sendUpsertDisplayPackets(viewer, display, reuse);
    }

    private static void upsertAreaCornerMarkers(
            final ServerPlayer viewer,
            final ServerLevel level,
            final NavArea area,
            final int pointCount,
            final ChatFormatting idColor,
            final boolean seeThrough,
            final List<Integer> textPool,
            final int[] cursors
    ) {
        final int xSize = area.maxX() - area.minX() + 1;
        final int zSize = area.maxZ() - area.minZ() + 1;
        final float minDim = Math.min(xSize, zSize);
        final Quaternionf flatUp = buildFlatUpRotation(1.0d, 0.0d);

        // TextDisplay pivot is at the horizontal center of the bottom line; after R_x(-90deg),
        // the text grows NORTH (-Z) from its anchor Z.
        // SE corner: anchor near the south edge so the single line sits flush inside the SE corner.
        final String idStr = "#" + area.id();
        final float idScale = Math.min(xSize * 0.90f / (idStr.length() * 0.175f),
                Math.max(0.65f, Math.min(3.0f, minDim * 0.45f)));
        final double idHalfW = Math.min(xSize * 0.45d, 0.12d + idStr.length() * 0.07d * idScale);
        final double seX = area.maxX() + 1.0d - idHalfW;
        final double seZ = area.maxZ() + 1.0d - 0.10d;
        upsertShowText(
                viewer, level,
                seX, area.y() + 0.06d, seZ,
                Component.literal(idStr).withStyle(idColor, ChatFormatting.BOLD),
                "fixed", "right", flatUp, idScale, seeThrough,
                textPool, cursors
        );

        // NE corner: keep the tactical count independent of the SE id and NW flags.
        if (pointCount > 0) {
            final String countText = pointCount + "x";
            final float countScale = Math.max(0.45f, Math.min(1.8f, minDim * 0.28f));
            final double countHalfW = 0.10d + countText.length() * 0.075d * countScale;
            upsertShowText(
                    viewer, level,
                    area.maxX() + 1.0d - countHalfW, area.y() + 0.06d, area.minZ() + 0.10d + 0.25d * countScale,
                    Component.literal(countText).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD),
                    "fixed", "right", flatUp, countScale, seeThrough,
                    textPool, cursors
            );
        }

        // NW corner: offset anchor southward by exact line-stack height so the top line sits flush
        // inside the north edge (minZ + 0.10) without drifting south or spilling north.
        if (!area.flags().isEmpty()) {
            final float flagScale = Math.max(0.45f, Math.min(1.8f, minDim * 0.28f));
            final int lineCount = area.flags().size();
            int maxChars = 1;
            for (final String f : area.flags()) {
                if (f.length() > maxChars) {
                    maxChars = f.length();
                }
            }
            final double flagHalfW = Math.min(xSize * 0.45d, 0.12d + maxChars * 0.065d * flagScale);
            final double totalHeightZ = lineCount * 0.25d * flagScale;
            final double nwX = area.minX() + flagHalfW;
            final double nwZ = Math.min(area.maxZ() + 0.90d, area.minZ() + 0.10d + totalHeightZ);
            final String flagText = String.join("\n", area.flags());
            upsertShowText(
                    viewer, level,
                    nwX, area.y() + 0.06d, nwZ,
                    Component.literal(flagText).withStyle(ChatFormatting.GOLD),
                    "fixed", "left", flatUp, flagScale, seeThrough,
                    textPool, cursors
            );
        }
    }

    private static Quaternionf buildFlatUpRotation(final double dirX, final double dirZ) {
        final float yawRad = (dirX * dirX + dirZ * dirZ) > 1e-4d
                ? (float) Math.atan2(-dirZ, dirX)
                : 0.0f;
        return new Quaternionf().rotationY(yawRad).rotateX((float) (-Math.PI / 2.0d));
    }

    private static ChatFormatting textColorForDepth(final int depth) {
        return switch (depth) {
            case 0 -> ChatFormatting.GREEN;
            case 1 -> ChatFormatting.AQUA;
            case 2 -> ChatFormatting.YELLOW;
            case 3 -> ChatFormatting.GOLD;
            default -> ChatFormatting.LIGHT_PURPLE;
        };
    }

    private static ChatFormatting linkTypeColor(final NavLinkType type) {
        return switch (type) {
            case WALK -> ChatFormatting.GREEN;
            case JUMP -> ChatFormatting.GOLD;
            case DROP -> ChatFormatting.AQUA;
            case CROUCH -> ChatFormatting.LIGHT_PURPLE;
            case LADDER -> ChatFormatting.WHITE;
        };
    }

    private static void upsertShowText(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double x,
            final double y,
            final double z,
            final Component text,
            final String billboard,
            final Quaternionf leftRotation,
            final float scale,
            final boolean seeThrough,
            final List<Integer> textPool,
            final int[] cursors
    ) {
        upsertShowText(viewer, level, x, y, z, text, billboard, "center",
                leftRotation, scale, seeThrough, textPool, cursors);
    }

    private static void upsertShowText(
            final ServerPlayer viewer,
            final ServerLevel level,
            final double x,
            final double y,
            final double z,
            final Component text,
            final String billboard,
            final String alignment,
            final Quaternionf leftRotation,
            final float scale,
            final boolean seeThrough,
            final List<Integer> textPool,
            final int[] cursors
    ) {
        final int idx = cursors[1]++;
        final boolean reuse = idx < textPool.size();
        final int entityId = reuse ? textPool.get(idx) : nextVirtualId();
        if (!reuse) {
            textPool.add(entityId);
        }
        final Display.TextDisplay display = new Display.TextDisplay(EntityType.TEXT_DISPLAY, level);
        display.setId(entityId);
        display.setUUID(UUID.randomUUID());
        display.setPos(x, y, z);

        final CompoundTag tag = new CompoundTag();
        tag.putString("text", Component.Serializer.toJson(text, level.registryAccess()));
        tag.putString("billboard", billboard);
        tag.putString("alignment", alignment);
        tag.putBoolean("see_through", seeThrough);
        tag.putBoolean("shadow", false);
        tag.putBoolean("default_background", false);
        tag.putByte("text_opacity", (byte) -1);
        tag.putInt("background", 0x80000000);
        tag.putInt("line_width", 260);
        tag.putFloat("view_range", 2.0f);
        final CompoundTag transform = new CompoundTag();
        transform.put("translation", floatList(0.0f, 0.0f, 0.0f));
        if (leftRotation != null) {
            transform.put("left_rotation", floatList(
                    leftRotation.x, leftRotation.y, leftRotation.z, leftRotation.w));
        } else {
            transform.put("left_rotation", floatList(0.0f, 0.0f, 0.0f, 1.0f));
        }
        transform.put("scale", floatList(scale, scale, scale));
        transform.put("right_rotation", floatList(0.0f, 0.0f, 0.0f, 1.0f));
        tag.put("transformation", transform);
        final CompoundTag brightness = new CompoundTag();
        brightness.putInt("block", 15);
        brightness.putInt("sky", 15);
        tag.put("brightness", brightness);
        display.load(tag);
        display.setPos(x, y, z);

        sendUpsertDisplayPackets(viewer, display, reuse);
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
