// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.phys.Vec3;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshManager;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates interactive NavMesh editing sessions, the optional selection tool item,
 * and per-tick client-only Display Entity + particle rendering.
 */
public final class NavEditorManager {
    private static final String TOOL_TAG = "CubedStrikeNavTool";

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

    public ItemStack createNavTool() {
        final ItemStack stack = new ItemStack(Items.BLAZE_ROD);
        final CompoundTag tag = new CompoundTag();
        tag.putBoolean(TOOL_TAG, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME,
                Component.literal("§eNav 选择工具 §7(右键选区 / Shift+右键切换多选 / 左键清空)"));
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
        if (player.isShiftKeyDown()) {
            final boolean multi = session.toggleMultiSelectMode();
            player.displayClientMessage(Component.literal(
                    "[CSBot] 选择模式已切换为: " + (multi ? "§a多选" : "§e单选")
                            + " §7(已选 " + session.selectedAreaIds().size() + " 个)"), true);
            session.bumpRevision();
            return;
        }

        final Optional<String> arenaOpt = this.resolveArenaAtPlayer(player, bridge);
        if (arenaOpt.isEmpty()) {
            player.displayClientMessage(Component.literal("§c[CSBot] 当前维度不是竞技场。"), true);
            return;
        }
        final Optional<NavMesh> meshOpt = this.navMeshes.get(arenaOpt.get());
        if (meshOpt.isEmpty()) {
            player.displayClientMessage(Component.literal(
                    "§c[CSBot] 竞技场 '" + arenaOpt.get() + "' 尚未加载/烘焙导航网格。"), true);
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
            player.displayClientMessage(Component.literal("§c[CSBot] 附近无可选 Area。"), true);
            return;
        }
        final boolean added = session.selectInteractive(target.id());
        session.setCurrentArena(arenaOpt.get());
        session.bumpRevision();
        player.displayClientMessage(Component.literal(
                "[CSBot] " + (added ? "§a已选中" : "§e已取消选中")
                        + " Area #" + target.id()
                        + " §7(已选: " + session.selectedAreaIds() + ")"), true);
    }

    public void onPlayerLeftClickTool(final ServerPlayer player) {
        final NavEditorSession session = this.session(player.getUUID());
        session.clearSelection();
        session.bumpRevision();
        player.displayClientMessage(Component.literal("§e[CSBot] 已清空选区。"), true);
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
        if (this.sessions.isEmpty() || bridge == null) {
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
            if (!session.showEnabled() && !session.debugEnabled() && !session.memoryEnabled()) {
                continue;
            }
            final ServerPlayer viewer = server.getPlayerList().getPlayer(entry.getKey());
            if (viewer == null) {
                this.sessions.remove(entry.getKey());
                continue;
            }
            final Optional<String> arenaOpt = this.resolveArenaAtPlayer(viewer, bridge);
            if (arenaOpt.isEmpty()) {
                NavPacketRenderer.clear(viewer, session);
                NavPacketRenderer.clearDebug(viewer, session);
                NavPacketRenderer.clearMemory(viewer, session);
                session.setCurrentArena("");
                continue;
            }
            final String arenaName = arenaOpt.get();
            if (!arenaName.equals(session.currentArena())) {
                NavPacketRenderer.clear(viewer, session);
                NavPacketRenderer.clearDebug(viewer, session);
                NavPacketRenderer.clearMemory(viewer, session);
                session.setCurrentArena(arenaName);
            }
            if (session.showEnabled()) {
                final Optional<NavMesh> meshOpt = this.navMeshes.get(arenaName);
                if (meshOpt.isEmpty()) {
                    NavPacketRenderer.clear(viewer, session);
                } else {
                    final NavMesh mesh = meshOpt.get();
                    session.pruneMissingAreas(id -> mesh.area(id) != null);
                    NavPacketRenderer.renderTick(viewer, mesh, session, emitParticles);
                }
            }
            if (session.debugEnabled() && refreshDebug) {
                final ArenaBotSnapshot snapshot = bridge.arenaSnapshot(arenaName).orElse(null);
                NavPacketRenderer.renderBotDebugTick(viewer, arenaName, snapshot, bots, session);
            }
            if (session.memoryEnabled() && refreshMemory) {
                final Optional<NavMesh> meshOpt = this.navMeshes.get(arenaName);
                if (meshOpt.isEmpty()) {
                    NavPacketRenderer.clearMemory(viewer, session);
                } else {
                    final ArenaBotSnapshot snapshot = bridge.arenaSnapshot(arenaName).orElse(null);
                    NavPacketRenderer.renderMemoryTick(
                            viewer, arenaName, snapshot, meshOpt.get(), bots, session);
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
        }
        this.sessions.clear();
    }
}
