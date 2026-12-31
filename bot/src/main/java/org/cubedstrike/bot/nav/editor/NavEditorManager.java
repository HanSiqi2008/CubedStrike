// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import org.cubedstrike.bot.command.BotMessages;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.phys.Vec3;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshManager;

import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates interactive NavMesh editing sessions, the optional selection tool item,
 * and per-tick client-only Display Entity + particle rendering.
 */
public final class NavEditorManager {
    private static final String TOOL_TAG = "CubedStrikeNavTool";
    private static final String SPLIT_TOOL_TAG = "CubedStrikeNavSplitTool";
    private static final String QUERY_TOOL_TAG = "CubedStrikeNavQueryTool";

    private enum ToolLabel {
        SELECT("SelectTool", "右键  选中或取消选中区域", "Shift + 右键  切换单选与多选", "左键  清空选区"),
        SPLIT("SplitTool", "左键  沿预览线拆分", "右键  在同一区域选两点框选拆分", "Shift + 右键  清空顶点"),
        INSPECT("InspectTool", "瞄准  查看区域详情", "首次左键  选中战术点", "再次左键  传送并选择下一点",
                "右键区域  将区域详情发到聊天框", "右键空处  在已选区域继续巡点");

        final Component title;
        final ItemLore lore;

        ToolLabel(String name, String... hints) {
            title = upright(name);
            lore = new ItemLore(List.of(hints).stream()
                    .map(hint -> upright("§e" + hint.replace("  ", "  §7"))).toList());
        }

        private static Component upright(String text) {
            return BotMessages.message(text).copy().withStyle(style -> style.withItalic(false));
        }

        void apply(ItemStack stack) {
            stack.set(DataComponents.CUSTOM_NAME, title);
            stack.set(DataComponents.LORE, lore);
        }
    }

    public record SplitAim(
            NavArea area,
            int cellX,
            int cellZ,
            boolean canAxisSplit,
            boolean splitAlongX,
            int splitCoord
    ) {
    }

    private final NavMeshManager navMeshes;
    private final Map<UUID, NavEditorSession> sessions = new ConcurrentHashMap<>();
    private int tickCounter;

    public NavEditorManager(final NavMeshManager navMeshes) {
        this.navMeshes = navMeshes;
    }

    public NavEditorSession session(final UUID playerId) {
        return this.sessions.computeIfAbsent(playerId, ignored -> new NavEditorSession());
    }

    public boolean isNavTool(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        final CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().getBoolean(TOOL_TAG);
    }

    public boolean isSplitTool(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        final CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().getBoolean(SPLIT_TOOL_TAG);
    }

    public boolean isQueryTool(ItemStack stack) {
        if (stack == null || !stack.is(Items.MACE)) return false;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().getBoolean(QUERY_TOOL_TAG);
    }

    public ItemStack createQueryTool() {
        ItemStack stack = new ItemStack(Items.MACE);
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(QUERY_TOOL_TAG, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        ToolLabel.INSPECT.apply(stack);
        return stack;
    }

    private static AreaQuery query(ServerPlayer player, NavMesh mesh) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getLookAngle();
        return AreaQuery.cast(mesh, eye.x, eye.y, eye.z, dir.x, dir.y, dir.z);
    }

    public void attackQuery(ServerPlayer player, BotHostBridge bridge) {
        var session = session(player.getUUID());
        if (player.tickCount - session.lastRightClickTick() < 2
                || player.tickCount - session.lastLeftClickTick() < 2) return;
        session.setLastLeftClickTick(player.tickCount);
        var mesh = resolveArenaAtPlayer(player, bridge).flatMap(navMeshes::get).orElse(null);
        if (mesh == null) {
            session.querySelection = null;
            player.displayClientMessage(BotMessages.message("§e当前世界没有导航网格"), true);
            return;
        }
        // Capture the requested area before teleport changes the camera.
        visitPoint(player, session, mesh, query(player, mesh));
    }

    private void visitPoint(ServerPlayer player, NavEditorSession session, NavMesh mesh, AreaQuery hit) {
        var previous = session.querySelection;
        if (previous != null && !previous.valid(mesh)) previous = null;
        if (hit == null && previous == null) {
            session.querySelection = null;
            session.queryRevision = -1;
            player.displayClientMessage(BotMessages.message("§e请先左键选中区域内的战术点"), true);
            return;
        }
        if (previous != null) {
            var p = previous.point();
            player.teleportTo(player.serverLevel(), p.x(), p.y(), p.z(), p.yaw(), p.pitch());
            if (player.distanceToSqr(p.x(), p.y(), p.z()) > 0.01) {
                player.sendSystemMessage(BotMessages.message("[CSBot] §c传送失败"));
                return;
            }
            player.resetFallDistance();
            session.markerPoint = p;
            session.markerWorld = player.serverLevel().dimension();
            session.markerStart = this.tickCounter;
            NavPacketRenderer.tickMarker(player, session, this.tickCounter);
            player.sendSystemMessage(BotMessages.message("[CSBot] §b已传送 " + previous.label() + "\n"
                    + new AreaQuery(previous.area(), 0).panels(mesh).get(previous.index()+1)));
        }
        // After teleport the player may be looking horizontally, missing every nav plane.
        var target = hit != null ? hit.area() : previous.area();
        session.querySelection = PointCursor.select(mesh, target, previous);
        session.queryRevision = -1;
        String message = session.querySelection == null ? "§eArea #" + target.id() + " 没有战术点"
                : "§a下次传送至 " + session.querySelection.label();
        player.displayClientMessage(BotMessages.message(message), true);
    }

    public void onQuery(ServerPlayer player, BotHostBridge bridge) {
        NavEditorSession session = session(player.getUUID());
        if (player.tickCount - session.lastRightClickTick() < 2) return;
        session.setLastRightClickTick(player.tickCount);
        var arena = resolveArenaAtPlayer(player, bridge);
        var mesh = arena.flatMap(navMeshes::get);
        if (mesh.isEmpty()) {
            player.sendSystemMessage(BotMessages.message(arena.isEmpty()
                    ? "§c[CSBot] 当前维度不是竞技场" : "§c[CSBot] 当前竞技场没有导航网格"));
            return;
        }
        var hit = query(player, mesh.get());
        if (hit != null) {
            player.sendSystemMessage(BotMessages.message("[CSBot] " + hit.describe(mesh.get())));
        } else {
            visitPoint(player, session, mesh.get(), null);
        }
    }

    public ItemStack createNavTool() {
        final ItemStack stack = new ItemStack(Items.GOLDEN_SWORD);
        final CompoundTag tag = new CompoundTag();
        tag.putBoolean(TOOL_TAG, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        ToolLabel.SELECT.apply(stack);
        return stack;
    }

    public ItemStack createSplitTool() {
        final ItemStack stack = new ItemStack(Items.GOLDEN_AXE);
        final CompoundTag tag = new CompoundTag();
        tag.putBoolean(SPLIT_TOOL_TAG, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        ToolLabel.SPLIT.apply(stack);
        return stack;
    }

    /**
     * Resolves the arena corresponding to the player's current dimension (works for both
     * enabled arenas and disabled arenas currently in {@code /cs setuparena} edit mode).
     */
    public Optional<String> resolveArenaAtPlayer(
            final ServerPlayer player,
            final BotHostBridge bridge
    ) {
        if (player == null || bridge == null) {
            return Optional.empty();
        }
        final String dimKey = player.serverLevel().dimension().location().toString();
        for (final String arenaName : bridge.listAllArenas()) {
            final Optional<ArenaBotSnapshot> snap = bridge.arenaSnapshot(arenaName);
            if (snap.isPresent() && dimKey.equals(snap.get().worldKey())) {
                return Optional.of(arenaName);
            }
        }
        return Optional.empty();
    }

    public boolean setShow(
            final ServerPlayer player,
            final boolean enabled
    ) {
        final NavEditorSession session = this.session(player.getUUID());
        session.setShowEnabled(enabled);
        if (!enabled) {
            NavPacketRenderer.clear(player, session);
        } else {
            session.bumpRevision();
        }
        return enabled;
    }

    public boolean setDebug(
            final ServerPlayer player,
            final boolean enabled
    ) {
        final NavEditorSession session = this.session(player.getUUID());
        session.setDebugEnabled(enabled);
        if (!enabled) {
            NavPacketRenderer.clearDebug(player, session);
        }
        return enabled;
    }

    public boolean setMemory(
            final ServerPlayer player,
            final boolean enabled,
            final String team
    ) {
        final NavEditorSession session = this.session(player.getUUID());
        session.setMemoryEnabled(enabled);
        if (team != null && !team.isBlank()) {
            session.setMemoryTeam(team.toUpperCase(java.util.Locale.ROOT));
        }
        if (!enabled) {
            NavPacketRenderer.clearMemory(player, session);
        }
        return enabled;
    }

    public void notifyMeshChanged(final String arenaName) {
        this.navMeshes.get(arenaName).ifPresent(NavMesh::invalidateIndexes);
        for (final NavEditorSession session : this.sessions.values()) {
            if (arenaName.equals(session.currentArena())) {
                session.bumpRevision();
            }
        }
    }

    public void onPlayerRightClickTool(
            final ServerPlayer player,
            final BotHostBridge bridge
    ) {
        final NavEditorSession session = this.session(player.getUUID());
        // Deduplicate RightClickBlock + RightClickItem pairs fired from a single right-click.
        if (player.tickCount - session.lastRightClickTick() < 2) {
            return;
        }
        session.setLastRightClickTick(player.tickCount);
        if (player.isShiftKeyDown()) {
            final boolean multi = session.toggleMultiSelectMode();
            player.displayClientMessage(BotMessages.message(
                    "[CSBot] 选择模式已切换为: " + (multi ? "§a多选" : "§e单选")
                            + " §7已选 " + session.selectedAreaIds().size() + " 个"), true);
            session.bumpRevision();
            return;
        }

        final Optional<String> arenaOpt = this.resolveArenaAtPlayer(player, bridge);
        if (arenaOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 当前维度不是竞技场"), true);
            return;
        }
        final Optional<NavMesh> meshOpt = this.navMeshes.get(arenaOpt.get());
        if (meshOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message(
                    "§c[CSBot] 竞技场 '" + arenaOpt.get() + "' 尚未加载/烘焙导航网格"), true);
            return;
        }
        final NavMesh mesh = meshOpt.get();
        final Vec3 eye = player.getEyePosition();
        final Vec3 look = player.getLookAngle();
        NavArea target = mesh.raycastArea(eye.x, eye.y, eye.z, look.x, look.y, look.z, 32.0d);
        if (target == null) {
            target = mesh.findNearestAreaForEditor(
                    player.getX(), player.getY(), player.getZ(),
                    eye.y, look.x, look.y, look.z);
        }
        if (target == null) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 附近无可选 Area"), true);
            return;
        }
        final boolean added = session.selectInteractive(target.id());
        session.setCurrentArena(arenaOpt.get());
        session.bumpRevision();
        player.displayClientMessage(BotMessages.message(
                "[CSBot] " + (added ? "§a已选中" : "§e已取消选中")
                        + " Area #" + target.id()
                        + " §7已选 " + session.selectedAreaIds().size()), true);
    }

    public void onPlayerLeftClickTool(final ServerPlayer player) {
        final NavEditorSession session = this.session(player.getUUID());
        session.clearSelection();
        session.bumpRevision();
        player.displayClientMessage(BotMessages.message("§e[CSBot] 已清空选区"), true);
    }

    public SplitAim computeSplitAim(final ServerPlayer player, final NavMesh mesh) {
        if (player == null || mesh == null) {
            return null;
        }
        final Vec3 eye = player.getEyePosition();
        final Vec3 look = player.getLookAngle();
        NavArea area = mesh.raycastArea(eye.x, eye.y, eye.z, look.x, look.y, look.z, 32.0d);
        if (area == null) {
            area = mesh.findNearestAreaForEditor(
                    player.getX(), player.getY(), player.getZ(),
                    eye.y, look.x, look.y, look.z);
        }
        if (area == null) {
            return null;
        }
        double hitX = player.getX();
        double hitZ = player.getZ();
        if (Math.abs(look.y) > 1e-3d) {
            final double t = (area.y() - eye.y) / look.y;
            if (t > 0.0d && t <= 48.0d) {
                hitX = eye.x + look.x * t;
                hitZ = eye.z + look.z * t;
            }
        }
        final double clampedX = Mth.clamp(hitX, area.minX(), area.maxX() + 1.0d);
        final double clampedZ = Mth.clamp(hitZ, area.minZ(), area.maxZ() + 1.0d);
        final int cellX = Mth.clamp((int) Math.floor(clampedX), area.minX(), area.maxX());
        final int cellZ = Mth.clamp((int) Math.floor(clampedZ), area.minZ(), area.maxZ());

        final boolean canSplitX = area.minX() < area.maxX();
        final boolean canSplitZ = area.minZ() < area.maxZ();
        boolean preferX = Math.abs(look.z) > Math.abs(look.x);
        final boolean canAxisSplit;
        final boolean splitAlongX;
        final int splitCoord;
        if (preferX && canSplitX) {
            canAxisSplit = true;
            splitAlongX = true;
            splitCoord = Mth.clamp((int) Math.round(clampedX), area.minX() + 1, area.maxX());
        } else if (!preferX && canSplitZ) {
            canAxisSplit = true;
            splitAlongX = false;
            splitCoord = Mth.clamp((int) Math.round(clampedZ), area.minZ() + 1, area.maxZ());
        } else if (canSplitX) {
            canAxisSplit = true;
            splitAlongX = true;
            splitCoord = Mth.clamp((int) Math.round(clampedX), area.minX() + 1, area.maxX());
        } else if (canSplitZ) {
            canAxisSplit = true;
            splitAlongX = false;
            splitCoord = Mth.clamp((int) Math.round(clampedZ), area.minZ() + 1, area.maxZ());
        } else {
            canAxisSplit = false;
            splitAlongX = true;
            splitCoord = area.minX();
        }
        return new SplitAim(area, cellX, cellZ, canAxisSplit, splitAlongX, splitCoord);
    }

    public void onPlayerLeftClickSplitTool(
            final ServerPlayer player,
            final BotHostBridge bridge
    ) {
        final NavEditorSession session = this.session(player.getUUID());
        if (player.tickCount - session.lastLeftClickTick() < 2) {
            return;
        }
        session.setLastLeftClickTick(player.tickCount);

        final Optional<String> arenaOpt = this.resolveArenaAtPlayer(player, bridge);
        if (arenaOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 当前维度不是竞技场"), true);
            return;
        }
        final Optional<NavMesh> meshOpt = this.navMeshes.get(arenaOpt.get());
        if (meshOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message(
                    "§c[CSBot] 竞技场 '" + arenaOpt.get() + "' 尚未加载/烘焙导航网格"), true);
            return;
        }
        final NavMesh mesh = meshOpt.get();
        final SplitAim aim = this.computeSplitAim(player, mesh);
        if (aim == null) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 朝向处无 NavArea"), true);
            return;
        }
        if (!aim.canAxisSplit()) {
            player.displayClientMessage(BotMessages.message(
                    "§e[CSBot] Area #" + aim.area().id() + " 为 1x1，无法继续轴向拆分"), true);
            return;
        }
        final int oldId = aim.area().id();
        final Optional<NavMesh.SplitResult> resOpt = mesh.splitAreaAxis(
                oldId, aim.splitAlongX(), aim.splitCoord());
        if (resOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 轴向拆分失败"), true);
            return;
        }
        final NavMesh.SplitResult res = resOpt.get();
        if (session.hasSplitCorner1() && session.splitTargetAreaId() == oldId) {
            session.clearSplitCorner1();
        }
        session.clearSelection();
        session.selectInteractive(res.focus().id());
        session.setCurrentArena(arenaOpt.get());
        this.notifyMeshChanged(mesh.arenaName());
        player.displayClientMessage(BotMessages.message(
                "§a[CSBot] 已沿 " + (aim.splitAlongX() ? "X=" : "Z=") + aim.splitCoord()
                        + " 拆分 #" + oldId + " → #" + res.created().get(0).id()
                        + " / #" + res.created().get(1).id()), true);
    }

    public void onPlayerRightClickSplitTool(
            final ServerPlayer player,
            final BotHostBridge bridge
    ) {
        final NavEditorSession session = this.session(player.getUUID());
        if (player.tickCount - session.lastRightClickTick() < 2) {
            return;
        }
        session.setLastRightClickTick(player.tickCount);

        if (player.isShiftKeyDown()) {
            session.clearSplitCorner1();
            player.displayClientMessage(BotMessages.message("§e[CSBot] 已清空区域拆分顶点"), true);
            return;
        }

        final Optional<String> arenaOpt = this.resolveArenaAtPlayer(player, bridge);
        if (arenaOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 当前维度不是竞技场"), true);
            return;
        }
        final Optional<NavMesh> meshOpt = this.navMeshes.get(arenaOpt.get());
        if (meshOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message(
                    "§c[CSBot] 竞技场 '" + arenaOpt.get() + "' 尚未加载/烘焙导航网格"), true);
            return;
        }
        final NavMesh mesh = meshOpt.get();
        final SplitAim aim = this.computeSplitAim(player, mesh);
        if (aim == null) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 朝向处无 NavArea"), true);
            return;
        }

        if (!session.hasSplitCorner1()) {
            session.setSplitCorner1(aim.area().id(), aim.cellX(), aim.cellZ());
            session.setCurrentArena(arenaOpt.get());
            player.displayClientMessage(BotMessages.message(
                    "§b[CSBot] 已设拆分顶点1 (" + aim.cellX() + ", " + aim.cellZ()
                            + ") [Area #" + aim.area().id() + "]，再次右键选第2顶点"), true);
            return;
        }

        if (aim.area().id() != session.splitTargetAreaId()) {
            player.displayClientMessage(BotMessages.message(
                    "§c[CSBot] 请选择 Area #" + session.splitTargetAreaId()
                            + " 内的第二个顶点"), true);
            return;
        }

        final NavArea target = aim.area();
        final int minX = Math.min(session.splitCorner1X(), aim.cellX());
        final int maxX = Math.max(session.splitCorner1X(), aim.cellX());
        final int minZ = Math.min(session.splitCorner1Z(), aim.cellZ());
        final int maxZ = Math.max(session.splitCorner1Z(), aim.cellZ());
        if (minX <= target.minX() && maxX >= target.maxX()
                && minZ <= target.minZ() && maxZ >= target.maxZ()) {
            session.clearSplitCorner1();
            player.displayClientMessage(BotMessages.message(
                    "§e[CSBot] 选定范围覆盖整个 Area #" + target.id() + "，无需拆分"), true);
            return;
        }

        final int oldId = target.id();
        final Optional<NavMesh.SplitResult> resOpt = mesh.splitAreaBox(oldId, minX, maxX, minZ, maxZ);
        session.clearSplitCorner1();
        if (resOpt.isEmpty()) {
            player.displayClientMessage(BotMessages.message("§c[CSBot] 区域拆分失败"), true);
            return;
        }
        final NavMesh.SplitResult res = resOpt.get();
        session.clearSelection();
        session.selectInteractive(res.focus().id());
        session.setCurrentArena(arenaOpt.get());
        this.notifyMeshChanged(mesh.arenaName());
        final NavArea f = res.focus();
        player.displayClientMessage(BotMessages.message(
                "§a[CSBot] 已从 #" + oldId + " 拆出 #" + f.id()
                        + " [" + f.minX() + ".." + f.maxX() + "]x[" + f.minZ() + ".." + f.maxZ()
                        + "] 共 " + res.created().size() + " 块"), true);
    }

    public void onPlayerLogout(final UUID playerId) {
        this.sessions.remove(playerId);
    }

    public void tick(
            final MinecraftServer server,
            final BotHostBridge bridge,
            final java.util.Collection<org.cubedstrike.bot.BotManager.ManagedBot> bots
    ) {
        this.tickCounter++;
        // A held tool must work even before the first /nav show or click.
        if (bridge == null) {
            sessions.forEach((id, session) -> {
                var viewer = server.getPlayerList().getPlayer(id);
                NavPacketRenderer.clearQuery(viewer, session);
                NavPacketRenderer.clearMarker(viewer, session);
                session.querySelection = null;
            });
            return;
        }
        for (ServerPlayer online : server.getPlayerList().getPlayers()) {
            var held = online.getMainHandItem();
            boolean inspect = isQueryTool(held);
            boolean split = isSplitTool(held);
            var name = held.get(DataComponents.CUSTOM_NAME);
            var lore = held.get(DataComponents.LORE);
            boolean oldInspect = inspect && lore != null && lore.lines().size() == 4
                    && lore.lines().getLast().getString().equals("右键  将区域详情发到聊天框");
            if (name != null && (oldInspect || lore == null && (inspect || split || isNavTool(held)))) {
                var label = inspect ? ToolLabel.INSPECT : split ? ToolLabel.SPLIT : ToolLabel.SELECT;
                String old = name.getString();
                if (old.equals(label.title.getString()) || old.matches("§[be6]Nav (QueryTool|选择工具|拆分工具) .*")) {
                    label.apply(held);
                }
            }
            if (inspect || split) {
                session(online.getUUID());
            }
        }
        if (this.sessions.isEmpty()) {
            return;
        }
        final boolean emitParticles = (this.tickCounter % 5 == 0);
        boolean anyActiveThrow = false;
        if (bots != null) {
            for (final org.cubedstrike.bot.BotManager.ManagedBot b : bots) {
                if (b.brain().throwDebugSnapshot() != null) {
                    anyActiveThrow = true;
                    break;
                }
            }
        }
        // 1-tick refresh whenever any bot is actively preparing/releasing a throwable so
        // throw progress and predicted parabola update smoothly in real time.
        final boolean refreshDebug = anyActiveThrow || (this.tickCounter % 4 == 0);
        final boolean refreshMemory = (this.tickCounter % 5 == 0);

        for (final Map.Entry<UUID, NavEditorSession> entry : this.sessions.entrySet()) {
            final NavEditorSession session = entry.getValue();
            final ServerPlayer viewer = server.getPlayerList().getPlayer(entry.getKey());
            if (viewer == null) {
                this.sessions.remove(entry.getKey());
                continue;
            }
            NavPacketRenderer.tickMarker(viewer, session, this.tickCounter);
            final boolean holdingSplitTool = this.isSplitTool(viewer.getMainHandItem());
            final boolean holdingQuery = isQueryTool(viewer.getMainHandItem())
                    && bridge.hasPermission(viewer.getUUID(), org.cubedstrike.bot.command.BotCommand.PERM_MANAGEMENT);
            if (!holdingQuery) {
                session.querySelection = null;
                if (!session.queryIds.isEmpty()) NavPacketRenderer.clearQuery(viewer, session);
            }
            if (!session.showEnabled() && !session.debugEnabled() && !session.memoryEnabled()
                    && !holdingQuery && !holdingSplitTool && session.splitPreviewIds().isEmpty()) {
                continue;
            }
            final Optional<String> arenaOpt = this.resolveArenaAtPlayer(viewer, bridge);
            if (arenaOpt.isEmpty()) {
                NavPacketRenderer.clear(viewer, session);
                NavPacketRenderer.clearDebug(viewer, session);
                NavPacketRenderer.clearMemory(viewer, session);
                NavPacketRenderer.clearSplitPreview(viewer, session);
                NavPacketRenderer.clearQuery(viewer, session);
                session.setCurrentArena("");
                continue;
            }
            final String arenaName = arenaOpt.get();
            if (!arenaName.equals(session.currentArena())) {
                NavPacketRenderer.clear(viewer, session);
                NavPacketRenderer.clearDebug(viewer, session);
                NavPacketRenderer.clearMemory(viewer, session);
                NavPacketRenderer.clearSplitPreview(viewer, session);
                session.clearSplitCorner1();
                NavPacketRenderer.clearQuery(viewer, session);
                session.setCurrentArena(arenaName);
            }
            final Optional<NavMesh> meshOpt = this.navMeshes.get(arenaName);
            if (holdingQuery) {
                AreaQuery hit = meshOpt.map(mesh -> query(viewer, mesh)).orElse(null);
                if (hit == null) NavPacketRenderer.clearQuery(viewer, session);
                else NavPacketRenderer.renderQuery(viewer, session, meshOpt.orElseThrow(), hit);
            }
            if (session.showEnabled() || session.queryArea != -1) {
                if (meshOpt.isEmpty()) {
                    NavPacketRenderer.clear(viewer, session);
                } else {
                    final NavMesh mesh = meshOpt.get();
                    session.pruneMissingAreas(id -> mesh.area(id) != null);
                    NavPacketRenderer.renderTick(viewer, mesh, session, emitParticles);
                }
            }
            if (holdingSplitTool && meshOpt.isPresent()) {
                final NavMesh mesh = meshOpt.get();
                if (session.hasSplitCorner1() && mesh.area(session.splitTargetAreaId()) == null) {
                    session.clearSplitCorner1();
                }
                final SplitAim aim = this.computeSplitAim(viewer, mesh);
                NavPacketRenderer.renderSplitPreviewTick(viewer, mesh, session, aim);
            } else if (!session.splitPreviewIds().isEmpty()) {
                NavPacketRenderer.clearSplitPreview(viewer, session);
            }
            if (session.debugEnabled() && refreshDebug) {
                final ArenaBotSnapshot snapshot = bridge.arenaSnapshot(arenaName).orElse(null);
                NavPacketRenderer.renderBotDebugTick(viewer, arenaName, snapshot, bots, session);
            }
            if (session.memoryEnabled() && refreshMemory) {
                if (meshOpt.isEmpty()) {
                    NavPacketRenderer.clearMemory(viewer, session);
                } else {
                    NavPacketRenderer.renderMemoryTick(
                            viewer, arenaName,
                            bridge.arenaSnapshot(arenaName).orElse(null),
                            meshOpt.get(), bots, session);
                }
            }
        }
    }

    public void shutdownAll(final MinecraftServer server) {
        for (final Map.Entry<UUID, NavEditorSession> entry : this.sessions.entrySet()) {
            final ServerPlayer viewer = server == null
                    ? null : server.getPlayerList().getPlayer(entry.getKey());
            NavPacketRenderer.clear(viewer, entry.getValue());
            NavPacketRenderer.clearDebug(viewer, entry.getValue());
            NavPacketRenderer.clearMemory(viewer, entry.getValue());
            NavPacketRenderer.clearSplitPreview(viewer, entry.getValue());
            NavPacketRenderer.clearQuery(viewer, entry.getValue());
            NavPacketRenderer.clearMarker(viewer, entry.getValue());
        }
        this.sessions.clear();
    }
}
