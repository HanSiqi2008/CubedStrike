// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotActionResult;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.bot.BotManager;
import org.cubedstrike.bot.ai.BotDifficulty;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Brigadier {@code /csbot} administrative command suite.
 */
public final class BotCommand {

    private BotCommand() {
    }

    public static void register(
            final CommandDispatcher<CommandSourceStack> dispatcher,
            final BotManager manager,
            final Supplier<BotHostBridge> bridgeSupplier
    ) {
        dispatcher.register(Commands.literal("csbot")
                .requires(source -> source.hasPermission(3))
                .then(Commands.literal("add")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena"),
                                        "auto", BotDifficulty.NORMAL, 1))
                                .then(Commands.argument("team", StringArgumentType.word())
                                        .executes(ctx -> addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "arena"),
                                                StringArgumentType.getString(ctx, "team"),
                                                BotDifficulty.NORMAL, 1))
                                        .then(Commands.argument("difficulty", StringArgumentType.word())
                                                .executes(ctx -> addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        StringArgumentType.getString(ctx, "arena"),
                                                        StringArgumentType.getString(ctx, "team"),
                                                        BotDifficulty.parseOrDefault(
                                                                StringArgumentType.getString(ctx, "difficulty"),
                                                                BotDifficulty.NORMAL), 1))
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 10))
                                                        .executes(ctx -> addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                StringArgumentType.getString(ctx, "arena"),
                                                                StringArgumentType.getString(ctx, "team"),
                                                                BotDifficulty.parseOrDefault(
                                                                        StringArgumentType.getString(ctx, "difficulty"),
                                                                        BotDifficulty.NORMAL),
                                                                IntegerArgumentType.getInteger(ctx, "count"))))))))
                .then(Commands.literal("kick")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> kickArena(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena")))
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .executes(ctx -> kickTarget(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "arena"),
                                                StringArgumentType.getString(ctx, "target"))))))
                .then(Commands.literal("difficulty")
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .then(Commands.argument("level", StringArgumentType.word())
                                        .executes(ctx -> setDifficulty(ctx.getSource(), manager,
                                                StringArgumentType.getString(ctx, "arena"),
                                                StringArgumentType.getString(ctx, "level"))))))
                .then(Commands.literal("list")
                        .executes(ctx -> listBots(ctx.getSource(), manager)))
                .then(Commands.literal("debug")
                        .then(Commands.argument("botName", StringArgumentType.word())
                                .executes(ctx -> debugBot(ctx.getSource(), manager,
                                        StringArgumentType.getString(ctx, "botName")))))
                .then(Commands.literal("reload")
                        .executes(ctx -> {
                            manager.navMeshes().reloadAll();
                            ctx.getSource().sendSuccess(
                                    () -> Component.literal("[CSBot] 已重载导航网格缓存。"), false);
                            return 1;
                        }))
                .then(Commands.literal("nav")
                        .then(Commands.literal("bake")
                                .then(Commands.argument("arena", StringArgumentType.word())
                                        .executes(ctx -> bakeNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "arena")))))
                        .then(Commands.literal("show")
                                .executes(ctx -> toggleNavShow(ctx.getSource(), manager)))
                        .then(Commands.literal("place")
                                .then(Commands.argument("arena", StringArgumentType.word())
                                        .then(Commands.argument("name", StringArgumentType.word())
                                                .executes(ctx -> setNavPlace(ctx.getSource(), manager,
                                                        StringArgumentType.getString(ctx, "arena"),
                                                        StringArgumentType.getString(ctx, "name"))))))
                        .then(Commands.literal("save")
                                .then(Commands.argument("arena", StringArgumentType.word())
                                        .executes(ctx -> saveNav(ctx.getSource(), manager,
                                                StringArgumentType.getString(ctx, "arena")))))));
    }

    private static int addBots(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String arena,
            final String team,
            final BotDifficulty difficulty,
            final int count
    ) {
        if (bridge == null) {
            source.sendFailure(Component.literal("[CSBot] CubedStrike 主插件桥接未就绪。"));
            return 0;
        }
        final MinecraftServer server = source.getServer();
        final String pref = "auto".equalsIgnoreCase(team) ? null : team;
        int ok = 0;
        for (int i = 0; i < count; i++) {
            final BotActionResult res = manager.spawnBotInArena(server, bridge, arena, pref, difficulty);
            if (res.success()) {
                ok++;
            } else {
                source.sendFailure(Component.literal("[CSBot] 添加失败: " + res.message()));
                break;
            }
        }
        final int added = ok;
        if (added > 0) {
            source.sendSuccess(() -> Component.literal(
                    "[CSBot] 已向竞技场 '" + arena + "' 添加 " + added + " 名 Bot [" + difficulty + "]。"), false);
        }
        return added;
    }

    private static int kickArena(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String arena
    ) {
        final int kicked = manager.kickAllInArena(source.getServer(), bridge, arena);
        source.sendSuccess(() -> Component.literal(
                "[CSBot] 已从竞技场 '" + arena + "' 移除 " + kicked + " 名 Bot。"), false);
        return kicked;
    }

    private static int kickTarget(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String arena,
            final String target
    ) {
        if ("all".equalsIgnoreCase(target)) {
            return kickArena(source, manager, bridge, arena);
        }
        final Optional<BotManager.ManagedBot> opt = manager.findByName(target);
        if (opt.isEmpty()) {
            source.sendFailure(Component.literal("[CSBot] 未找到 Bot: " + target));
            return 0;
        }
        manager.removeBot(source.getServer(), bridge, opt.get().player().getUUID());
        source.sendSuccess(() -> Component.literal("[CSBot] 已移除 Bot: " + target), false);
        return 1;
    }

    private static int setDifficulty(
            final CommandSourceStack source,
            final BotManager manager,
            final String arena,
            final String level
    ) {
        final BotDifficulty diff = BotDifficulty.parseOrDefault(level, null);
        if (diff == null) {
            source.sendFailure(Component.literal("[CSBot] 无效难度，可选: easy / normal / hard / expert"));
            return 0;
        }
        final int count = manager.setArenaDifficulty(arena, diff);
        source.sendSuccess(() -> Component.literal(
                "[CSBot] 已将 '" + arena + "' 中 " + count + " 名 Bot 难度设为 " + diff), false);
        return count;
    }

    private static int listBots(final CommandSourceStack source, final BotManager manager) {
        if (manager.bots().isEmpty()) {
            source.sendSuccess(() -> Component.literal("[CSBot] 当前无在线 Bot。"), false);
            return 0;
        }
        final StringBuilder sb = new StringBuilder("[CSBot] 在线 Bot (")
                .append(manager.bots().size()).append("):");
        for (final BotManager.ManagedBot entry : manager.bots()) {
            sb.append("\n - ").append(entry.player().getGameProfile().getName())
                    .append(" @").append(entry.arenaName())
                    .append(" [").append(entry.brain().difficulty()).append(", ")
                    .append(entry.brain().state()).append("]");
        }
        source.sendSuccess(() -> Component.literal(sb.toString()), false);
        return manager.bots().size();
    }

    private static int debugBot(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName
    ) {
        final Optional<BotManager.ManagedBot> opt = manager.findByName(botName);
        if (opt.isEmpty()) {
            source.sendFailure(Component.literal("[CSBot] 未找到 Bot: " + botName));
            return 0;
        }
        final BotManager.ManagedBot entry = opt.get();
        source.sendSuccess(() -> Component.literal(
                "[CSBot] " + botName + ": " + entry.brain().debugSummary()), false);
        return 1;
    }

    private static int bakeNav(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String arena
    ) {
        if (bridge == null) {
            source.sendFailure(Component.literal("[CSBot] CubedStrike 主插件桥接未就绪。"));
            return 0;
        }
        final Optional<ArenaBotSnapshot> snapOpt = bridge.arenaSnapshot(arena);
        if (snapOpt.isEmpty()) {
            source.sendFailure(Component.literal("[CSBot] 竞技场不存在: " + arena));
            return 0;
        }
        final Optional<ServerLevel> levelOpt = manager.resolveArenaLevel(source.getServer(), snapOpt.get());
        if (levelOpt.isEmpty()) {
            source.sendFailure(Component.literal(
                    "[CSBot] 竞技场世界未加载: " + snapOpt.get().worldKey()));
            return 0;
        }
        final long startMs = System.currentTimeMillis();
        source.sendSuccess(() -> Component.literal(
                "[CSBot] 已完成地形采样，正在后台线程烘焙导航网格: " + arena + " ..."), false);
        manager.navMeshes().bakeAsync(levelOpt.get(), snapOpt.get()).whenComplete((mesh, error) ->
                source.getServer().execute(() -> {
                    if (error != null) {
                        final Throwable cause = error.getCause() != null ? error.getCause() : error;
                        source.sendFailure(Component.literal(
                                "[CSBot] 导航网格烘焙失败: " + cause.getMessage()));
                    } else {
                        final long elapsed = System.currentTimeMillis() - startMs;
                        source.sendSuccess(() -> Component.literal(
                                "[CSBot] 导航网格烘焙完成: " + arena + " (" + mesh.areaCount()
                                        + " 个区域, 耗时 " + elapsed + " ms)"), false);
                    }
                }));
        return 1;
    }

    private static int toggleNavShow(final CommandSourceStack source, final BotManager manager) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("[CSBot] 该命令只能由玩家执行。"));
            return 0;
        }
        final boolean on = manager.toggleNavDebug(player.getUUID());
        source.sendSuccess(() -> Component.literal(
                "[CSBot] 导航网格粒子可视化已" + (on ? "开启" : "关闭") + "。"), false);
        return 1;
    }

    private static int setNavPlace(
            final CommandSourceStack source,
            final BotManager manager,
            final String arena,
            final String placeName
    ) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("[CSBot] 该命令只能由玩家执行。"));
            return 0;
        }
        final Optional<NavMesh> meshOpt = manager.navMeshes().get(arena);
        if (meshOpt.isEmpty()) {
            source.sendFailure(Component.literal("[CSBot] 竞技场尚未烘焙导航网格: " + arena));
            return 0;
        }
        final NavArea area = meshOpt.get().findNearestArea(
                player.getX(), player.getY(), player.getZ());
        if (area == null) {
            source.sendFailure(Component.literal("[CSBot] 附近无可用 NavArea。"));
            return 0;
        }
        area.setPlaceName(placeName);
        source.sendSuccess(() -> Component.literal(
                "[CSBot] 已将区域 #" + area.id() + " 地名设为 '" + placeName + "'（执行 /csbot nav save 保存）。"),
                false);
        return 1;
    }

    private static int saveNav(
            final CommandSourceStack source,
            final BotManager manager,
            final String arena
    ) {
        try {
            manager.navMeshes().save(arena);
            source.sendSuccess(() -> Component.literal("[CSBot] 已保存导航网格: " + arena), false);
            return 1;
        } catch (final IOException error) {
            source.sendFailure(Component.literal("[CSBot] 保存失败: " + error.getMessage()));
            return 0;
        }
    }
}
