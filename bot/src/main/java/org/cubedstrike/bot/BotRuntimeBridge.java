// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotActionResult;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.bot.command.BotCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated runtime bridge loaded via reflection only after {@code org.cubedstrike.api.PlatformSpecializedRegistry}
 * is confirmed present on the classpath.
 */
public final class BotRuntimeBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(BotRuntimeBridge.class);
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static BotManager manager;
    private static volatile MinecraftServer activeServer;

    private BotRuntimeBridge() {
    }

    public static void initialize(final Path configDir) {
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        manager = new BotManager(configDir);
        PlatformSpecializedRegistry.setBotNavBakeService(BotRuntimeBridge::bakeArenaNav);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onServerTick);
        NeoForge.EVENT_BUS.addListener(BotRuntimeBridge::onServerStopping);
        LOGGER.info("CubedStrike Bot runtime bridge initialized (navDir={}).",
                configDir.resolve("nav"));
    }

    private static void onServerAboutToStart(final ServerAboutToStartEvent event) {
        activeServer = event.getServer();
    }

    private static CompletableFuture<BotActionResult> bakeArenaNav(final String arenaName) {
        final MinecraftServer server = activeServer;
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        if (manager == null || server == null || bridge == null) {
            return CompletableFuture.completedFuture(
                    BotActionResult.fail("Bot 烘焙服务未就绪。"));
        }
        final Optional<ArenaBotSnapshot> snapOpt = bridge.arenaSnapshot(arenaName);
        if (snapOpt.isEmpty()) {
            return CompletableFuture.completedFuture(
                    BotActionResult.fail("竞技场不存在: " + arenaName));
        }
        final Optional<ServerLevel> levelOpt = manager.resolveArenaLevel(server, snapOpt.get());
        if (levelOpt.isEmpty()) {
            return CompletableFuture.completedFuture(
                    BotActionResult.fail("竞技场世界未加载: " + snapOpt.get().worldKey()));
        }
        final long startMs = System.currentTimeMillis();
        return manager.navMeshes().bakeAsync(levelOpt.get(), snapOpt.get())
                .handle((mesh, error) -> {
                    if (error != null) {
                        final Throwable cause = error.getCause() != null ? error.getCause() : error;
                        return BotActionResult.fail("导航网格烘焙失败: " + cause.getMessage());
                    }
                    final long elapsed = System.currentTimeMillis() - startMs;
                    return BotActionResult.ok("导航网格烘焙完成: " + arenaName + " ("
                            + mesh.areaCount() + " 个区域, 耗时 " + elapsed + " ms)");
                });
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
        activeServer = server;
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        manager.onServerTick(server, bridge);
    }

    private static void onServerStopping(final ServerStoppingEvent event) {
        PlatformSpecializedRegistry.setBotNavBakeService(null);
        activeServer = null;
        if (manager == null) {
            return;
        }
        final BotHostBridge bridge = PlatformSpecializedRegistry.botHostBridge().orElse(null);
        manager.shutdownAll(event.getServer(), bridge);
        manager.navMeshes().shutdown();
        LOGGER.info("Cleaned up all CubedStrike bots on server stopping.");
    }
}
