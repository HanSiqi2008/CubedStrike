// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.bot.command.BotCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated runtime bridge loaded via reflection only after {@code org.cubedstrike.api.PlatformSpecializedRegistry}
 * is confirmed present on the classpath.
 */
public final class BotRuntimeBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(BotRuntimeBridge.class);
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static BotManager manager;

    private BotRuntimeBridge() {
    }

    public static void initialize(final Path configDir) {
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        manager = new BotManager(configDir);
        CubedStrikeBotMod.querySwing = player -> {
            if (!manager.navEditors().isQueryTool(player.getMainHandItem())) return;
            var bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
            if (bridge != null && hasNavToolPermission(player, bridge)) {
                manager.navEditors().attackQuery(player, bridge);
            }
        };
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onAttackEntity);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onServerTick);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onServerStopping);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onRightClickItem);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onLeftClickBlock);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onPlayerLogin);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onPlayerLogout);
        LOGGER.info("CubedStrike Bot runtime bridge initialized (navDir={}).",
                configDir.resolve("nav"));
    }

    private static void onRegisterCommands(final RegisterCommandsEvent event) {
        if (manager != null) {
            BotCommand.register(
                    event.getDispatcher(),
                    manager,
                    () -> PlatformSpecializedRegistry.botHostBridge().orElse(null));
        }
    }

    private static void onServerTick(final ServerTickEvent.Post event) {
        if (manager == null) {
            return;
        }
        final MinecraftServer server = event.getServer();
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        manager.onServerTick(server, bridge);
    }

    private static void onServerStopping(final ServerStoppingEvent event) {
        if (manager == null) {
            return;
        }
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        manager.shutdownAll(event.getServer(), bridge);
        LOGGER.info("Cleaned up all CubedStrike bots on server stopping.");
    }

    private static boolean hasNavToolPermission(final ServerPlayer player, final BotHostBridge bridge) {
        if (bridge != null) {
            return bridge.hasPermission(player.getUUID(), BotCommand.PERM_MANAGEMENT);
        }
        return player.hasPermissions(3);
    }

    private static void onRightClickItem(final PlayerInteractEvent.RightClickItem event) {
        if (manager == null || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        if (!(event.getEntity() instanceof ServerPlayer player) || !hasNavToolPermission(player, bridge)) {
            return;
        }
        if (manager.navEditors().isNavTool(event.getItemStack())) {
            event.setCancellationResult(InteractionResult.CONSUME);
            event.setCanceled(true);
            manager.navEditors().onPlayerRightClickTool(player, bridge);
        } else if (manager.navEditors().isSplitTool(event.getItemStack())) {
            event.setCancellationResult(InteractionResult.CONSUME);
            event.setCanceled(true);
            manager.navEditors().onPlayerRightClickSplitTool(player, bridge);
        } else if (manager.navEditors().isQueryTool(event.getItemStack())) {
            event.setCancellationResult(InteractionResult.CONSUME);
            event.setCanceled(true);
            manager.navEditors().onQuery(player, bridge);
        }
    }

    private static void onRightClickBlock(final PlayerInteractEvent.RightClickBlock event) {
        if (manager == null || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        if (!(event.getEntity() instanceof ServerPlayer player) || !hasNavToolPermission(player, bridge)) {
            return;
        }
        if (manager.navEditors().isNavTool(event.getItemStack())) {
            event.setCancellationResult(InteractionResult.CONSUME);
            event.setCanceled(true);
            manager.navEditors().onPlayerRightClickTool(player, bridge);
        } else if (manager.navEditors().isSplitTool(event.getItemStack())) {
            event.setCancellationResult(InteractionResult.CONSUME);
            event.setCanceled(true);
            manager.navEditors().onPlayerRightClickSplitTool(player, bridge);
        } else if (manager.navEditors().isQueryTool(event.getItemStack())) {
            event.setCancellationResult(InteractionResult.CONSUME);
            event.setCanceled(true);
            manager.navEditors().onQuery(player, bridge);
        }
    }

    private static void onLeftClickBlock(final PlayerInteractEvent.LeftClickBlock event) {
        if (manager == null || event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        if (!(event.getEntity() instanceof ServerPlayer player) || !hasNavToolPermission(player, bridge)) {
            return;
        }
        if (manager.navEditors().isNavTool(event.getItemStack())) {
            event.setCanceled(true);
            manager.navEditors().onPlayerLeftClickTool(player);
        } else if (manager.navEditors().isSplitTool(event.getItemStack())) {
            event.setCanceled(true);
            manager.navEditors().onPlayerLeftClickSplitTool(player, bridge);
        } else if (manager.navEditors().isQueryTool(event.getItemStack())) {
            // The swing handles selection for both blocks and air.
            event.setCanceled(true);
        }
    }

    private static void onAttackEntity(net.neoforged.neoforge.event.entity.player.AttackEntityEvent event) {
        if (manager != null && event.getEntity() instanceof ServerPlayer player
                && manager.navEditors().isQueryTool(player.getMainHandItem())
                && hasNavToolPermission(player, PlatformSpecializedRegistry.botHostBridge().orElse(null))) {
            event.setCanceled(true);
        }
    }

    private static void onPlayerLogin(final PlayerEvent.PlayerLoggedInEvent event) {
        if (manager == null || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        if (bridge == null) {
            return;
        }
        if (bridge.hasPermission(player.getUUID(), BotCommand.PERM_BOT_MANAGE)
                || bridge.hasPermission(player.getUUID(), BotCommand.PERM_MANAGEMENT)
                || bridge.hasPermission(player.getUUID(), BotCommand.PERM_BRAINLINK)) {
            player.server.getCommands().sendCommands(player);
        }
    }

    private static void onPlayerLogout(final PlayerEvent.PlayerLoggedOutEvent event) {
        if (manager != null && event.getEntity() instanceof ServerPlayer player) {
            manager.navEditors().onPlayerLogout(player.getUUID());
        }
    }
}
