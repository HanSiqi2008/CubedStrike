// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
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
import org.cubedstrike.bot.nav.NavConnection;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshManager;
import org.cubedstrike.bot.nav.editor.NavEditorSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Brigadier {@code /csbot} administrative command suite including interactive NavMesh CRUD editor.
 */
public final class BotCommand {

    public static final String PERM_BOT_MANAGE = "csbot.bot_manage";
    public static final String PERM_MANAGEMENT = "csbot.management";
    public static final String PERM_BRAINLINK = "csbot.brainlink";

    private static final List<String> STANDARD_FLAGS = List.of(
            "SNIPER_SPOT", "RAT_SPOT", "HOLD_A", "HOLD_B", "MID_CONTROL",
            "POST_PLANT", "RETAKE_ENTRY",
            "CHOKE_POINT", "AVOID",
            "SMOKE_SPOT", "FLASH_SPOT", "HE_SPOT", "MOLOTOV_SPOT",
            "BOMB_SITE", "CT_SPAWN", "T_SPAWN",
            "CROUCH", "STAIR", "DOOR"
    );

    private BotCommand() {
    }

    public static boolean hasPermission(
            final CommandSourceStack source,
            final Supplier<BotHostBridge> bridgeSupplier,
            final String permissionNode
    ) {
        final ServerPlayer player = source.getPlayer();
        if (player == null) {
            return source.hasPermission(3);
        }
        final BotHostBridge bridge = bridgeSupplier == null ? null : bridgeSupplier.get();
        if (bridge != null) {
            return bridge.hasPermission(player.getUUID(), permissionNode);
        }
        return source.hasPermission(3);
    }

    public static void register(
            final CommandDispatcher<CommandSourceStack> dispatcher,
            final BotManager manager,
            final Supplier<BotHostBridge> bridgeSupplier
    ) {
        dispatcher.register(Commands.literal("csbot")
                .requires(source -> hasPermission(source, bridgeSupplier, PERM_BOT_MANAGE)
                        || hasPermission(source, bridgeSupplier, PERM_MANAGEMENT)
                        || hasPermission(source, bridgeSupplier, PERM_BRAINLINK))
                .then(Commands.literal("add")
                        .requires(source -> hasPermission(source, bridgeSupplier, PERM_BOT_MANAGE))
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena"),
                                        "auto", BotDifficulty.NORMAL, 1))
                                .then(Commands.argument("team", StringArgumentType.word())
                                        .executes(ctx -> addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "arena"),
                                                StringArgumentType.getString(ctx, "team"),
                                                BotDifficulty.NORMAL, 1))
                                        .then(Commands.argument("difficultyOrCount", StringArgumentType.word())
                                                .executes(ctx -> {
                                                    final String arg3 = StringArgumentType.getString(ctx, "difficultyOrCount");
                                                    final String arena = StringArgumentType.getString(ctx, "arena");
                                                    final String team = StringArgumentType.getString(ctx, "team");
                                                    try {
                                                        final int count = Integer.parseInt(arg3);
                                                        if (count >= 1 && count <= 10) {
                                                            return addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                    arena, team, BotDifficulty.NORMAL, count);
                                                        }
                                                        ctx.getSource().sendFailure(BotMessages.error(
                                                                "[CSBot] 数量必须在 1..10 之间"));
                                                        return 0;
                                                    } catch (final NumberFormatException ignored) {
                                                        final BotDifficulty diff = BotDifficulty.parseOrDefault(arg3, null);
                                                        if (diff == null) {
                                                            ctx.getSource().sendFailure(BotMessages.error(
                                                                    "[CSBot] 无效难度 '" + arg3 + "'\n可选难度 simple / normal / hard / professional / god"));
                                                            return 0;
                                                        }
                                                        return addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                arena, team, diff, 1);
                                                    }
                                                })
                                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 10))
                                                        .executes(ctx -> {
                                                            final String diffRaw = StringArgumentType.getString(ctx, "difficultyOrCount");
                                                            final BotDifficulty diff = BotDifficulty.parseOrDefault(diffRaw, null);
                                                            if (diff == null) {
                                                                ctx.getSource().sendFailure(BotMessages.error(
                                                                        "[CSBot] 无效难度 '" + diffRaw + "'\n可选难度 simple / normal / hard / professional / god"));
                                                                return 0;
                                                            }
                                                            return addBots(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                    StringArgumentType.getString(ctx, "arena"),
                                                                    StringArgumentType.getString(ctx, "team"),
                                                                    diff,
                                                                    IntegerArgumentType.getInteger(ctx, "count"));
                                                        }))))) )
                .then(Commands.literal("kick")
                        .requires(source -> hasPermission(source, bridgeSupplier, PERM_BOT_MANAGE))
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> kickArena(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena")))
                                .then(Commands.argument("target", StringArgumentType.word())
                                        .executes(ctx -> kickTarget(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "arena"),
                                                StringArgumentType.getString(ctx, "target"))))))
                .then(Commands.literal("difficulty")
                        .requires(source -> hasPermission(source, bridgeSupplier, PERM_BOT_MANAGE))
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .then(Commands.argument("level", StringArgumentType.word())
                                        .executes(ctx -> setDifficulty(ctx.getSource(), manager,
                                                StringArgumentType.getString(ctx, "arena"),
                                                StringArgumentType.getString(ctx, "level"))))))
                .then(Commands.literal("list")
                        .requires(source -> hasPermission(source, bridgeSupplier, PERM_BOT_MANAGE))
                        .executes(ctx -> listBots(ctx.getSource(), manager)))
                .then(Commands.literal("debug")
                        .requires(source -> hasPermission(source, bridgeSupplier, PERM_MANAGEMENT))
                        .then(Commands.argument("botName", StringArgumentType.word())
                                .executes(ctx -> debugBot(ctx.getSource(), manager,
                                        StringArgumentType.getString(ctx, "botName")))))
                .then(Commands.literal("reload")
                        .requires(source -> hasPermission(source, bridgeSupplier, PERM_MANAGEMENT))
                        .executes(ctx -> {
                            manager.navMeshes().reloadAll();
                            ctx.getSource().sendSuccess(
                                    () -> BotMessages.message("[CSBot] 已重载导航网格缓存"), false);
                            return 1;
                        }))
                .then(buildNavSubtree(manager, bridgeSupplier))
                .then(buildBrainlinkSubtree(manager, bridgeSupplier)));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> buildNavSubtree(
            final BotManager manager,
            final Supplier<BotHostBridge> bridgeSupplier
    ) {
        return Commands.literal("nav")
                .requires(source -> hasPermission(source, bridgeSupplier, PERM_MANAGEMENT))
                // /csbot nav show [on|off|maxdepth <0..7>|glowdepth <0..999>|connections [on|off]]
                .then(Commands.literal("show")
                        .executes(ctx -> toggleNavShow(ctx.getSource(), manager, null))
                        .then(Commands.literal("on")
                                .executes(ctx -> toggleNavShow(ctx.getSource(), manager, Boolean.TRUE)))
                        .then(Commands.literal("off")
                                .executes(ctx -> toggleNavShow(ctx.getSource(), manager, Boolean.FALSE)))
                        .then(Commands.literal("maxdepth")
                                .then(Commands.argument("depth", IntegerArgumentType.integer(0, 7))
                                        .executes(ctx -> setNavShowMaxDepth(ctx.getSource(), manager,
                                                IntegerArgumentType.getInteger(ctx, "depth")))))
                        .then(Commands.literal("glowdepth")
                                .then(Commands.argument("depth", IntegerArgumentType.integer(0, 999))
                                        .executes(ctx -> setNavShowGlowDepth(ctx.getSource(), manager,
                                                IntegerArgumentType.getInteger(ctx, "depth")))))
                        .then(Commands.literal("connections")
                                .executes(ctx -> toggleNavShowConnections(ctx.getSource(), manager, null))
                                .then(Commands.literal("on")
                                        .executes(ctx -> toggleNavShowConnections(ctx.getSource(), manager, Boolean.TRUE)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> toggleNavShowConnections(ctx.getSource(), manager, Boolean.FALSE)))))
                // /csbot nav debug [on|off]
                .then(Commands.literal("debug")
                        .executes(ctx -> toggleNavDebug(ctx.getSource(), manager, null))
                        .then(Commands.literal("on")
                                .executes(ctx -> toggleNavDebug(ctx.getSource(), manager, Boolean.TRUE)))
                        .then(Commands.literal("off")
                                .executes(ctx -> toggleNavDebug(ctx.getSource(), manager, Boolean.FALSE))))
                // /csbot nav memory [on|off|ct|t]
                .then(Commands.literal("memory")
                        .executes(ctx -> toggleNavMemory(ctx.getSource(), manager, null, null))
                        .then(Commands.literal("on")
                                .executes(ctx -> toggleNavMemory(ctx.getSource(), manager, Boolean.TRUE, null)))
                        .then(Commands.literal("off")
                                .executes(ctx -> toggleNavMemory(ctx.getSource(), manager, Boolean.FALSE, null)))
                        .then(Commands.literal("ct")
                                .executes(ctx -> toggleNavMemory(ctx.getSource(), manager, Boolean.TRUE, "CT")))
                        .then(Commands.literal("t")
                                .executes(ctx -> toggleNavMemory(ctx.getSource(), manager, Boolean.TRUE, "T"))))
                // /csbot nav tool [select|split|query]
                .then(Commands.literal("tool")
                        .executes(ctx -> giveNavTool(ctx.getSource(), manager, "all"))
                        .then(Commands.literal("select")
                                .executes(ctx -> giveNavTool(ctx.getSource(), manager, "select")))
                        .then(Commands.literal("split")
                                .executes(ctx -> giveNavTool(ctx.getSource(), manager, "split")))
                        .then(Commands.literal("inspect")
                                .executes(ctx -> giveNavTool(ctx.getSource(), manager, "inspect")))
                        .then(Commands.literal("query")
                                .executes(ctx -> giveNavTool(ctx.getSource(), manager, "inspect"))))
                .then(Commands.literal("analyze")
                        .executes(ctx -> analyzeNav(ctx.getSource(), manager, bridgeSupplier.get(), null, false))
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> analyzeNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena"), false))
                                .then(Commands.literal("preview")
                                        .executes(ctx -> analyzeNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "arena"), true)))))
                // /csbot nav bake [arena]
                .then(Commands.literal("bake")
                        .executes(ctx -> bakeNav(ctx.getSource(), manager, bridgeSupplier.get(), null))
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> bakeNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena")))))
                // /csbot nav floodfill [maxCells]
                .then(Commands.literal("floodfill")
                        .executes(ctx -> floodFillNav(ctx.getSource(), manager, bridgeSupplier.get(), 1500))
                        .then(Commands.argument("maxCells", IntegerArgumentType.integer(16, 10000))
                                .executes(ctx -> floodFillNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                        IntegerArgumentType.getInteger(ctx, "maxCells")))))
                // /csbot nav localbake <mode> [radius]
                .then(Commands.literal("localbake")
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    builder.suggest("HIGH_DROP");
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> localBakeNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "mode"), 16))
                                .then(Commands.argument("radius", IntegerArgumentType.integer(2, 64))
                                        .executes(ctx -> localBakeNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "mode"),
                                                IntegerArgumentType.getInteger(ctx, "radius"))))))
                // /csbot nav save [arena]
                .then(Commands.literal("save")
                        .executes(ctx -> saveNav(ctx.getSource(), manager, bridgeSupplier.get(), null))
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> saveNav(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena")))))
                // /csbot nav reload
                .then(Commands.literal("reload")
                        .executes(ctx -> {
                            manager.navMeshes().reloadAll();
                            ctx.getSource().sendSuccess(
                                    () -> BotMessages.message("[CSBot] 已重载导航网格"), false);
                            return 1;
                        }))
                // /csbot nav optimize
                .then(Commands.literal("optimize")
                        .executes(ctx -> optimizeNav(ctx.getSource(), manager, bridgeSupplier.get())))
                // /csbot nav select ...
                .then(Commands.literal("select")
                        .then(Commands.literal("mode")
                                .then(Commands.literal("single")
                                        .executes(ctx -> setSelectMode(ctx.getSource(), manager, false)))
                                .then(Commands.literal("multi")
                                        .executes(ctx -> setSelectMode(ctx.getSource(), manager, true))))
                        .then(Commands.literal("clear")
                                .executes(ctx -> clearSelection(ctx.getSource(), manager)))
                        .then(Commands.literal("add")
                                .executes(ctx -> modifySelection(ctx.getSource(), manager, bridgeSupplier.get(), true, null))
                                .then(Commands.argument("id", IntegerArgumentType.integer(1))
                                        .executes(ctx -> modifySelection(ctx.getSource(), manager, bridgeSupplier.get(),
                                                true, IntegerArgumentType.getInteger(ctx, "id")))))
                        .then(Commands.literal("remove")
                                .executes(ctx -> modifySelection(ctx.getSource(), manager, bridgeSupplier.get(), false, null))
                                .then(Commands.argument("id", IntegerArgumentType.integer(1))
                                        .executes(ctx -> modifySelection(ctx.getSource(), manager, bridgeSupplier.get(),
                                                false, IntegerArgumentType.getInteger(ctx, "id"))))))
                // /csbot nav area ... (CRUD)
                .then(Commands.literal("area")
                        .then(Commands.literal("pos1")
                                .executes(ctx -> setAreaCorner(ctx.getSource(), manager, true)))
                        .then(Commands.literal("pos2")
                                .executes(ctx -> setAreaCorner(ctx.getSource(), manager, false)))
                        .then(Commands.literal("create")
                                .executes(ctx -> createAreaFromCorners(ctx.getSource(), manager, bridgeSupplier.get()))
                                .then(Commands.argument("minX", IntegerArgumentType.integer())
                                        .then(Commands.argument("minZ", IntegerArgumentType.integer())
                                                .then(Commands.argument("maxX", IntegerArgumentType.integer())
                                                        .then(Commands.argument("maxZ", IntegerArgumentType.integer())
                                                                .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                                                        .executes(ctx -> createAreaExplicit(
                                                                                ctx.getSource(), manager, bridgeSupplier.get(),
                                                                                IntegerArgumentType.getInteger(ctx, "minX"),
                                                                                IntegerArgumentType.getInteger(ctx, "minZ"),
                                                                                IntegerArgumentType.getInteger(ctx, "maxX"),
                                                                                IntegerArgumentType.getInteger(ctx, "maxZ"),
                                                                                DoubleArgumentType.getDouble(ctx, "y")))))))))
                        .then(Commands.literal("info")
                                .executes(ctx -> areaInfo(ctx.getSource(), manager, bridgeSupplier.get(), null))
                                .then(Commands.argument("id", IntegerArgumentType.integer(1))
                                        .executes(ctx -> areaInfo(ctx.getSource(), manager, bridgeSupplier.get(),
                                                IntegerArgumentType.getInteger(ctx, "id")))))
                        .then(Commands.literal("place")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(ctx -> updateAreaPlace(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "name")))))
                        .then(Commands.literal("flag")
                                .then(Commands.literal("add")
                                        .then(Commands.argument("flag", StringArgumentType.word())
                                                .suggests((ctx, builder) -> {
                                                    for (final String f : STANDARD_FLAGS) {
                                                        builder.suggest(f);
                                                    }
                                                    return builder.buildFuture();
                                                })
                                                .executes(ctx -> updateAreaFlag(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        true, StringArgumentType.getString(ctx, "flag")))))
                                .then(Commands.literal("remove")
                                        .then(Commands.argument("flag", StringArgumentType.word())
                                                .suggests((ctx, builder) -> {
                                                    for (final String f : STANDARD_FLAGS) {
                                                        builder.suggest(f);
                                                    }
                                                    return builder.buildFuture();
                                                })
                                                .executes(ctx -> updateAreaFlag(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        false, StringArgumentType.getString(ctx, "flag"))))))
                        .then(Commands.literal("split")
                                .then(Commands.literal("cell")
                                        .executes(ctx -> splitAreaCellAtPlayer(ctx.getSource(), manager, bridgeSupplier.get(), 1))
                                        .then(Commands.argument("size", IntegerArgumentType.integer(1, 16))
                                                .executes(ctx -> splitAreaCellAtPlayer(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        IntegerArgumentType.getInteger(ctx, "size")))))
                                .then(Commands.literal("x")
                                        .then(Commands.argument("coord", IntegerArgumentType.integer())
                                                .executes(ctx -> splitAreaAlongAxis(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        true, IntegerArgumentType.getInteger(ctx, "coord")))))
                                .then(Commands.literal("z")
                                        .then(Commands.argument("coord", IntegerArgumentType.integer())
                                                .executes(ctx -> splitAreaAlongAxis(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        false, IntegerArgumentType.getInteger(ctx, "coord"))))))
                        .then(Commands.literal("resize")
                                .then(Commands.argument("minX", IntegerArgumentType.integer())
                                        .then(Commands.argument("minZ", IntegerArgumentType.integer())
                                                .then(Commands.argument("maxX", IntegerArgumentType.integer())
                                                        .then(Commands.argument("maxZ", IntegerArgumentType.integer())
                                                                .executes(ctx -> resizeArea(
                                                                        ctx.getSource(), manager, bridgeSupplier.get(),
                                                                        IntegerArgumentType.getInteger(ctx, "minX"),
                                                                        IntegerArgumentType.getInteger(ctx, "minZ"),
                                                                        IntegerArgumentType.getInteger(ctx, "maxX"),
                                                                        IntegerArgumentType.getInteger(ctx, "maxZ"),
                                                                        null))
                                                                .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                                                        .executes(ctx -> resizeArea(
                                                                                ctx.getSource(), manager, bridgeSupplier.get(),
                                                                                IntegerArgumentType.getInteger(ctx, "minX"),
                                                                                IntegerArgumentType.getInteger(ctx, "minZ"),
                                                                                IntegerArgumentType.getInteger(ctx, "maxX"),
                                                                                IntegerArgumentType.getInteger(ctx, "maxZ"),
                                                                                DoubleArgumentType.getDouble(ctx, "y")))))))))
                        .then(Commands.literal("delete")
                                .executes(ctx -> deleteAreas(ctx.getSource(), manager, bridgeSupplier.get(), null))
                                .then(Commands.argument("id", IntegerArgumentType.integer(1))
                                        .executes(ctx -> deleteAreas(ctx.getSource(), manager, bridgeSupplier.get(),
                                                IntegerArgumentType.getInteger(ctx, "id"))))))
                // /csbot nav conn ... (CRUD)
                .then(Commands.literal("conn")
                        .then(Commands.literal("list")
                                .executes(ctx -> listConnections(ctx.getSource(), manager, bridgeSupplier.get(), null))
                                .then(Commands.argument("areaId", IntegerArgumentType.integer(1))
                                        .executes(ctx -> listConnections(ctx.getSource(), manager, bridgeSupplier.get(),
                                                IntegerArgumentType.getInteger(ctx, "areaId")))))
                        .then(Commands.literal("add")
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .executes(ctx -> addConnFromSelection(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "type"), false))
                                        .then(Commands.literal("oneway")
                                                .executes(ctx -> addConnFromSelection(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        StringArgumentType.getString(ctx, "type"), false)))
                                        .then(Commands.literal("twoway")
                                                .executes(ctx -> addConnFromSelection(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        StringArgumentType.getString(ctx, "type"), true))))
                                .then(Commands.argument("fromId", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("toId", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("type", StringArgumentType.word())
                                                        .executes(ctx -> addConnExplicit(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                IntegerArgumentType.getInteger(ctx, "fromId"),
                                                                IntegerArgumentType.getInteger(ctx, "toId"),
                                                                StringArgumentType.getString(ctx, "type"), false))
                                                        .then(Commands.literal("oneway")
                                                                .executes(ctx -> addConnExplicit(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                        IntegerArgumentType.getInteger(ctx, "fromId"),
                                                                        IntegerArgumentType.getInteger(ctx, "toId"),
                                                                        StringArgumentType.getString(ctx, "type"), false)))
                                                        .then(Commands.literal("twoway")
                                                                .executes(ctx -> addConnExplicit(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                        IntegerArgumentType.getInteger(ctx, "fromId"),
                                                                        IntegerArgumentType.getInteger(ctx, "toId"),
                                                                        StringArgumentType.getString(ctx, "type"), true)))))))
                        .then(Commands.literal("set")
                                .then(Commands.argument("fromId", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("toId", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("type", StringArgumentType.word())
                                                        .executes(ctx -> updateConnTypeExplicit(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                IntegerArgumentType.getInteger(ctx, "fromId"),
                                                                IntegerArgumentType.getInteger(ctx, "toId"),
                                                                StringArgumentType.getString(ctx, "type")))))))
                        .then(Commands.literal("type")
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .executes(ctx -> updateConnTypeSelection(ctx.getSource(), manager, bridgeSupplier.get(),
                                                StringArgumentType.getString(ctx, "type")))))
                        .then(Commands.literal("portal")
                                .then(Commands.argument("fromId", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("toId", IntegerArgumentType.integer(1))
                                                .executes(ctx -> updateConnPortal(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        IntegerArgumentType.getInteger(ctx, "fromId"),
                                                        IntegerArgumentType.getInteger(ctx, "toId"))))))
                        .then(Commands.literal("remove")
                                .executes(ctx -> removeConnSelection(ctx.getSource(), manager, bridgeSupplier.get(), false))
                                .then(Commands.literal("oneway")
                                        .executes(ctx -> removeConnSelection(ctx.getSource(), manager, bridgeSupplier.get(), false)))
                                .then(Commands.literal("twoway")
                                        .executes(ctx -> removeConnSelection(ctx.getSource(), manager, bridgeSupplier.get(), true)))
                                .then(Commands.argument("fromId", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("toId", IntegerArgumentType.integer(1))
                                                .executes(ctx -> removeConnExplicit(ctx.getSource(), manager, bridgeSupplier.get(),
                                                        IntegerArgumentType.getInteger(ctx, "fromId"),
                                                        IntegerArgumentType.getInteger(ctx, "toId"), false))
                                                .then(Commands.literal("oneway")
                                                        .executes(ctx -> removeConnExplicit(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                IntegerArgumentType.getInteger(ctx, "fromId"),
                                                                IntegerArgumentType.getInteger(ctx, "toId"), false)))
                                                .then(Commands.literal("twoway")
                                                        .executes(ctx -> removeConnExplicit(ctx.getSource(), manager, bridgeSupplier.get(),
                                                                IntegerArgumentType.getInteger(ctx, "fromId"),
                                                                IntegerArgumentType.getInteger(ctx, "toId"), true)))))));
    }

    // =========================================================================
    // Bot lifecycle commands
    // =========================================================================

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
            source.sendFailure(BotMessages.error("[CSBot] CubedStrike 主插件桥接未就绪"));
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
                source.sendFailure(BotMessages.error("[CSBot] 添加失败: " + res.message()));
                break;
            }
        }
        final int added = ok;
        if (added > 0) {
            source.sendSuccess(() -> BotMessages.message(
                    "[CSBot] 已向竞技场 '" + arena + "' 添加 " + added + " 名 Bot [" + difficulty + "]"), false);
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
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已从竞技场 '" + arena + "' 移除 " + kicked + " 名 Bot"), false);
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
            source.sendFailure(BotMessages.error("[CSBot] 未找到 Bot: " + target));
            return 0;
        }
        manager.removeBot(source.getServer(), bridge, opt.get().player().getUUID());
        source.sendSuccess(() -> BotMessages.message("[CSBot] 已移除 Bot: " + target), false);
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
            source.sendFailure(BotMessages.error("[CSBot] 无效难度\n可选难度 simple / normal / hard / professional / god"));
            return 0;
        }
        final int count = manager.setArenaDifficulty(arena, diff);
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已将 '" + arena + "' 中 " + count + " 名 Bot 难度设为 " + diff), false);
        return count;
    }

    private static int listBots(final CommandSourceStack source, final BotManager manager) {
        if (manager.bots().isEmpty()) {
            reply(source, "[CSBot] 当前无在线 Bot");
            return 0;
        }
        final StringBuilder sb = new StringBuilder("[CSBot] 在线 Bot (")
                .append(manager.bots().size()).append("):");
        for (final BotManager.ManagedBot entry : manager.bots()) {
            sb.append("\n - ").append(entry.player().getGameProfile().getName())
                    .append(" @").append(entry.arenaName())
                    .append(" [").append(entry.brain().difficulty()).append(" / ")
                    .append(entry.brain().personality().displayName()).append(", ")
                    .append(entry.brain().state()).append("]");
        }
        reply(source, sb.toString());
        return manager.bots().size();
    }

    private static int debugBot(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName
    ) {
        final Optional<BotManager.ManagedBot> opt = manager.findByName(botName);
        if (opt.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 未找到 Bot: " + botName));
            return 0;
        }
        final BotManager.ManagedBot entry = opt.get();
        reply(source, "[CSBot] " + botName + ": " + entry.brain().debugSummary());
        return 1;
    }

    // =========================================================================
    // Nav show / tool / bake / save
    // =========================================================================

    private static int toggleNavShow(
            final CommandSourceStack source,
            final BotManager manager,
            final Boolean explicit
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        final boolean next = explicit != null ? explicit : !session.showEnabled();
        manager.navEditors().setShow(player, next);
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] Nav 显示已" + (next ? "启用 maxdepth=" + session.showMaxDepth() : "禁用")), false);
        return 1;
    }

    private static int toggleNavDebug(
            final CommandSourceStack source,
            final BotManager manager,
            final Boolean explicit
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        final boolean next = explicit != null ? explicit : !session.debugEnabled();
        manager.navEditors().setDebug(player, next);
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 寻路调试已" + (next ? "启用" : "禁用")), false);
        return 1;
    }

    private static int toggleNavMemory(
            final CommandSourceStack source,
            final BotManager manager,
            final Boolean explicit,
            final String team
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        final boolean next = explicit != null ? explicit : !session.memoryEnabled();
        manager.navEditors().setMemory(player, next, team);
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 视野记忆已" + (next ? "启用 team=" + session.memoryTeam() : "禁用")), false);
        return 1;
    }

    private static int setNavShowMaxDepth(
            final CommandSourceStack source,
            final BotManager manager,
            final int depth
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        final boolean autoOpened = !session.showEnabled();
        if (autoOpened) {
            session.setShowEnabled(true);
        }
        session.setShowMaxDepth(depth);
        session.bumpRevision();
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] Nav 显示" + (autoOpened ? "已启用 " : " ") + "maxdepth=" + session.showMaxDepth()), false);
        return 1;
    }

    private static int setNavShowGlowDepth(
            final CommandSourceStack source,
            final BotManager manager,
            final int depth
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        final boolean autoOpened = !session.showEnabled();
        if (autoOpened) {
            session.setShowEnabled(true);
        }
        session.setGlowMaxDepth(depth);
        session.bumpRevision();
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] Nav 显示" + (autoOpened ? "已启用 " : " ") + "glowdepth=" + session.glowMaxDepth()), false);
        return 1;
    }

    private static int toggleNavShowConnections(
            final CommandSourceStack source,
            final BotManager manager,
            final Boolean explicit
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        final boolean next = explicit != null ? explicit : !session.showConnections();
        session.setShowConnections(next);
        session.bumpRevision();
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] Nav 连接显示已" + (next ? "启用" : "禁用") + ""), false);
        return 1;
    }

    private static int giveNavTool(
            final CommandSourceStack source,
            final BotManager manager,
            final String mode
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        var editor = manager.navEditors();
        var tools = switch (mode) {
            case "select" -> List.of(editor.createNavTool());
            case "split" -> List.of(editor.createSplitTool());
            case "inspect" -> List.of(editor.createQueryTool());
            default -> List.of(editor.createNavTool(), editor.createSplitTool(), editor.createQueryTool());
        };
        int free = 0;
        for (var stack : player.getInventory().items) if (stack.isEmpty()) free++;
        if (free < tools.size()) {
            source.sendFailure(BotMessages.error("[CSBot] 背包需要 " + tools.size() + " 个空位"));
            return 0;
        }
        var lines = new java.util.StringJoiner("\n");
        for (var tool : tools) {
            lines.add("[CSBot] 已发放 " + tool.getHoverName().getString());
            player.getInventory().add(tool);
        }
        reply(source, lines.toString());
        return 1;
    }

    private static int floodFillNav(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int maxCells
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final Optional<String> arenaOpt = manager.navEditors().resolveArenaAtPlayer(player, bridge);
        if (arenaOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 当前维度不是竞技场，无法执行 floodfill"));
            return 0;
        }
        final String arena = arenaOpt.get();
        final int sx = (int) Math.floor(player.getX());
        final double exactY = player.getY();
        final int sy = (int) Math.floor(exactY + 0.05d);
        final int sz = (int) Math.floor(player.getZ());
        final NavMeshManager.FloodFillResult result = manager.navMeshes().floodFillFrom(
                player.serverLevel(), arena, sx, exactY, sz, maxCells);
        if (result.addedAreas().isEmpty()) {
            final String detail = result.diagnostic() == null || result.diagnostic().isEmpty()
                    ? "脚下不可站立或已被现有 NavArea 覆盖"
                    : result.diagnostic();
            source.sendFailure(BotMessages.error(
                    "[CSBot] 未能从 (" + sx + ", " + String.format(Locale.ROOT, "%.2f", exactY) + ", " + sz
                            + ") 填充新 Area：" + detail));
            return 0;
        }
        manager.navEditors().notifyMeshChanged(arena);
        final int firstId = result.addedAreas().getFirst().id();
        final int lastId = result.addedAreas().getLast().id();
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] FloodFill 新增 " + result.addedAreas().size()
                        + " 个区域 #" + firstId + "..#" + lastId
                        + "\n新增边界连接 " + result.bridgedConnections() + " 条\n保存 /csbot nav save"), false);
        return result.addedAreas().size();
    }

    private static int localBakeNav(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String modeRaw,
            final int radius
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final Optional<String> arenaOpt = manager.navEditors().resolveArenaAtPlayer(player, bridge);
        if (arenaOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 当前维度不是竞技场，无法执行 localbake"));
            return 0;
        }
        final String arena = arenaOpt.get();
        final String mode = modeRaw == null ? "" : modeRaw.trim().toUpperCase(Locale.ROOT);
        if ("HIGH_DROP".equals(mode)) {
            final int added = manager.navMeshes().localBakeHighDrop(
                    player.serverLevel(), arena, player.getX(), player.getZ(), radius);
            if (added > 0) {
                manager.navEditors().notifyMeshChanged(arena);
            }
            source.sendSuccess(() -> BotMessages.message(
                    "[CSBot] HIGH_DROP 半径 " + radius + " 格\n新增 "
                            + added + " 条高空 DROP 连接"
                            + (added > 0 ? "\n保存 /csbot nav save" : "")), false);
            return added;
        }
        source.sendFailure(BotMessages.error(
                "[CSBot] 未知 localbake 模式 '" + modeRaw + "'，当前支持: HIGH_DROP"));
        return 0;
    }

    private static String pointSummary(NavMesh mesh) {
        final var counts = new java.util.TreeMap<String, Integer>();
        for (var point : mesh.points()) counts.merge(point.type(), 1, Integer::sum);
        int unreachable = org.cubedstrike.bot.nav.TacticalAnalyzer.unreachableCount(mesh);
        return mesh.points().size() + " 个战术点" + (counts.isEmpty() ? "" : "\n" + String.join("\n", counts.entrySet().stream().map(Object::toString).toList()))
                + (unreachable == 0 ? "" : "\n双方均不可达的区域 " + unreachable);
    }

    private static int analyzeNav(CommandSourceStack source, BotManager manager, BotHostBridge bridge,
                                  String explicitArena, boolean preview) {
        if (bridge == null) {
            source.sendFailure(BotMessages.error("[CSBot] 主插件桥接未就绪"));
            return 0;
        }
        String arena = resolveArenaName(source, manager, bridge, explicitArena);
        if (arena == null) return 0;
        var snapshot = bridge.arenaSnapshot(arena);
        var level = snapshot.flatMap(s -> manager.resolveArenaLevel(source.getServer(), s));
        if (level.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 竞技场不存在或世界未加载"));
            return 0;
        }
        try {
            final long start = System.currentTimeMillis();
            var result = manager.navMeshes().analyze(level.get(), snapshot.orElseThrow(), preview,
                    message -> source.sendSuccess(() -> BotMessages.message("[CSBot] " + message), false));
            if (!preview) manager.navEditors().notifyMeshChanged(arena);
            source.sendSuccess(() -> BotMessages.message("[CSBot] " + arena
                    + (preview ? " 预览，未保存\n" : " 已保存\n") + pointSummary(result.mesh())
                    + "\n耗时 " + (System.currentTimeMillis()-start) + " ms"), false);
            return 1;
        } catch (IOException e) {
            source.sendFailure(BotMessages.error("[CSBot] 分析失败 " + e.getMessage()));
            return 0;
        }
    }

    private static int bakeNav(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String explicitArena
    ) {
        if (bridge == null) {
            source.sendFailure(BotMessages.error("[CSBot] CubedStrike 主插件桥接未就绪"));
            return 0;
        }
        final String arena = resolveArenaName(source, manager, bridge, explicitArena);
        if (arena == null) {
            return 0;
        }
        final Optional<ArenaBotSnapshot> snapOpt = bridge.arenaSnapshot(arena);
        if (snapOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 竞技场不存在: " + arena));
            return 0;
        }
        final Optional<ServerLevel> levelOpt = manager.resolveArenaLevel(source.getServer(), snapOpt.get());
        if (levelOpt.isEmpty()) {
            source.sendFailure(BotMessages.error(
                    "[CSBot] 竞技场世界未加载: " + snapOpt.get().worldKey()));
            return 0;
        }
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 开始烘焙竞技场 '" + arena + "' 导航网格..."), false);
        final long startMs = System.currentTimeMillis();
        try {
            final NavMeshManager.BakeResult result = manager.navMeshes().bake(levelOpt.get(), snapOpt.get(),
                    message -> source.sendSuccess(() -> BotMessages.message("[CSBot] " + message), false));
            final long elapsed = System.currentTimeMillis() - startMs;
            manager.navEditors().notifyMeshChanged(arena);
            final String backupNote = result.backupFile()
                    .map(p -> "\n备份 " + p.getFileName())
                    .orElse("");
            source.sendSuccess(() -> BotMessages.message(
                    "[CSBot] 烘焙完成 " + arena + "\n" + result.mesh().areaCount()
                            + " 个区域\n剔除 " + result.rejectedLinks() + " 条连接\n"
                            + pointSummary(result.mesh()) + "\n耗时 " + elapsed + " ms" + backupNote), false);
            return 1;
        } catch (final IOException error) {
            source.sendFailure(BotMessages.error("[CSBot] 导航网格烘焙/保存失败: " + error.getMessage()));
            return 0;
        }
    }

    private static int saveNav(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String explicitArena
    ) {
        final String arena = resolveArenaName(source, manager, bridge, explicitArena);
        if (arena == null) {
            return 0;
        }
        try {
            manager.navMeshes().save(arena);
            source.sendSuccess(() -> BotMessages.message("[CSBot] 已保存导航网格: " + arena), false);
            return 1;
        } catch (final IOException error) {
            source.sendFailure(BotMessages.error("[CSBot] 保存失败: " + error.getMessage()));
            return 0;
        }
    }

    private static int optimizeNav(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final int before = mesh.areaCount();
        final int merges = mesh.optimize(org.cubedstrike.bot.nav.NavMeshBaker.MAX_OPTIMIZED_SIDE);
        manager.navEditors().session(player.getUUID()).pruneMissingAreas(id -> mesh.area(id) != null);
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 优化完成: 合并 " + merges + " 次\n区域数 " + before + " -> " + mesh.areaCount()
                        + "\n保存 /csbot nav save"), false);
        return merges;
    }

    // =========================================================================
    // Selection commands
    // =========================================================================

    private static int setSelectMode(
            final CommandSourceStack source,
            final BotManager manager,
            final boolean multi
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        session.setMultiSelectMode(multi);
        session.bumpRevision();
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 选择模式已设为: " + (multi ? "多选" : "单选")), false);
        return 1;
    }

    private static int clearSelection(final CommandSourceStack source, final BotManager manager) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        session.clearSelection();
        session.bumpRevision();
        source.sendSuccess(() -> BotMessages.message("[CSBot] 已清空选区"), false);
        return 1;
    }

    private static int modifySelection(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final boolean add,
            final Integer explicitId
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final int targetId;
        if (explicitId != null) {
            if (mesh.area(explicitId) == null) {
                source.sendFailure(BotMessages.error("[CSBot] Area 不存在: #" + explicitId));
                return 0;
            }
            targetId = explicitId;
        } else {
            final net.minecraft.world.phys.Vec3 look = player.getLookAngle();
            final NavArea nearest = mesh.findNearestAreaForEditor(
                    player.getX(), player.getY(), player.getZ(),
                    player.getEyeY(), look.x, look.y, look.z);
            if (nearest == null) {
                source.sendFailure(BotMessages.error("[CSBot] 附近无可用 Area"));
                return 0;
            }
            targetId = nearest.id();
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        if (add) {
            if (!session.multiSelectMode()) {
                session.clearSelection();
            }
            session.addSelected(targetId);
        } else {
            session.removeSelected(targetId);
        }
        session.bumpRevision();
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已" + (add ? "选中" : "移出") + " Area #" + targetId
                        + "\n当前选区 " + session.selectedAreaIds()), false);
        return 1;
    }

    // =========================================================================
    // Area CRUD
    // =========================================================================

    private static int setAreaCorner(
            final CommandSourceStack source,
            final BotManager manager,
            final boolean isPos1
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final BlockPos pos = player.blockPosition();
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        if (isPos1) {
            session.setPos1(pos);
        } else {
            session.setPos2(pos);
        }
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已设置 " + (isPos1 ? "pos1" : "pos2") + " = ("
                        + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")"), false);
        return 1;
    }

    private static int createAreaFromCorners(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        if (session.pos1() == null || session.pos2() == null) {
            source.sendFailure(BotMessages.error("[CSBot] 请先执行 /csbot nav area pos1 和 pos2"));
            return 0;
        }
        return createAreaExplicit(source, manager, bridge,
                session.pos1().getX(), session.pos1().getZ(),
                session.pos2().getX(), session.pos2().getZ(),
                session.pos1().getY());
    }

    private static int createAreaExplicit(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int x1,
            final int z1,
            final int x2,
            final int z2,
            final double y
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, true);
        if (mesh == null) {
            return 0;
        }
        final NavArea created = mesh.createArea(x1, x2, z1, z2, y, "");
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        session.selectInteractive(created.id());
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已创建 Area #" + created.id() + " ["
                        + created.minX() + ".." + created.maxX() + ", y=" + created.y()
                        + ", " + created.minZ() + ".." + created.maxZ() + "]"), false);
        return 1;
    }

    private static int areaInfo(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final Integer explicitId
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> targets = resolveTargetAreaIds(player, manager, mesh, explicitId);
        if (targets.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 未找到目标 Area"));
            return 0;
        }
        final StringBuilder sb = new StringBuilder();
        for (final int id : targets) {
            final NavArea area = mesh.area(id);
            if (area == null) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append("\n§8────────────────────────§r\n");
            }
            sb.append("[CSBot] Area #").append(area.id())
                    .append(" place=").append(area.placeName().isEmpty() ? "<none>" : area.placeName())
                    .append("\nbounds=[").append(area.minX()).append("..").append(area.maxX())
                    .append(", y=").append(area.y())
                    .append(", ").append(area.minZ()).append("..").append(area.maxZ()).append("]")
                    .append("\nflags=").append(area.flags())
                    .append("\nout=").append(area.connections().size())
                    .append("\nin=").append(mesh.inboundAreaIds(area.id()));
        }
        source.sendSuccess(() -> BotMessages.message(sb.toString()), false);
        return targets.size();
    }

    private static int updateAreaPlace(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String placeName
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> targets = resolveTargetAreaIds(player, manager, mesh, null);
        if (targets.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 无可修改的 Area"));
            return 0;
        }
        final String effective = "clear".equalsIgnoreCase(placeName) ? "" : placeName;
        int updated = 0;
        for (final int id : targets) {
            final NavArea area = mesh.area(id);
            if (area != null) {
                area.setPlaceName(effective);
                updated++;
            }
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        final int count = updated;
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已更新 " + count + " 个 Area 的地名为 '"
                        + (effective.isEmpty() ? "<空>" : effective) + "'"), false);
        return count;
    }

    private static int updateAreaFlag(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final boolean add,
            final String rawFlag
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> targets = resolveTargetAreaIds(player, manager, mesh, null);
        if (targets.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 无可修改的 Area"));
            return 0;
        }
        final String flag = rawFlag.trim().toUpperCase(Locale.ROOT);
        int updated = 0;
        for (final int id : targets) {
            final NavArea area = mesh.area(id);
            if (area != null) {
                if (add) {
                    area.flags().add(flag);
                } else {
                    area.flags().remove(flag);
                }
                updated++;
            }
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        final int count = updated;
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已对 " + count + " 个 Area " + (add ? "添加" : "移除") + "标签 " + flag + ""), false);
        return count;
    }

    private static int resizeArea(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int x1,
            final int z1,
            final int x2,
            final int z2,
            final Double y
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> targets = resolveTargetAreaIds(player, manager, mesh, null);
        if (targets.size() != 1) {
            source.sendFailure(BotMessages.error("[CSBot] resize 只能作用于单个 Area，请先单选一个区域"));
            return 0;
        }
        final NavArea area = mesh.area(targets.getFirst());
        if (area == null) {
            return 0;
        }
        area.resize(x1, x2, z1, z2, y != null ? y : area.y());
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已调整 Area #" + area.id() + " 范围至 ["
                        + area.minX() + ".." + area.maxX() + ", y=" + area.y()
                        + ", " + area.minZ() + ".." + area.maxZ() + "]"), false);
        return 1;
    }

    private static int splitAreaCellAtPlayer(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int sideLength
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final int cellX = (int) Math.floor(player.getX());
        final int cellZ = (int) Math.floor(player.getZ());
        final net.minecraft.world.phys.Vec3 look = player.getLookAngle();
        final NavArea containing = mesh.findNearestAreaForEditor(
                player.getX(), player.getY(), player.getZ(),
                player.getEyeY(), look.x, look.y, look.z);
        if (containing == null
                || cellX < containing.minX() || cellX > containing.maxX()
                || cellZ < containing.minZ() || cellZ > containing.maxZ()) {
            source.sendFailure(BotMessages.error("[CSBot] 你脚下的方块 (" + cellX + ", " + cellZ + ") 不在任何 NavArea 内"));
            return 0;
        }
        final int size = Math.max(1, sideLength);
        final int halfLow = (size - 1) / 2;
        final int halfHigh = size - 1 - halfLow;
        final Optional<NavMesh.SplitResult> resOpt = mesh.splitAreaBox(
                containing.id(),
                cellX - halfLow, cellX + halfHigh,
                cellZ - halfLow, cellZ + halfHigh);
        if (resOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 拆分失败"));
            return 0;
        }
        final NavMesh.SplitResult res = resOpt.get();
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        session.clearSelection();
        session.selectInteractive(res.focus().id());
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        final NavArea f = res.focus();
        reply(source, "[CSBot] 已从 #" + containing.id() + " 拆出 Area #" + f.id()
                + " [" + f.minX() + ".." + f.maxX() + "]x[" + f.minZ() + ".." + f.maxZ()
                + "]\n共生成 " + res.created().size()
                + " 个无重叠 Area\n已选中 #" + f.id() + "\n保存 /csbot nav save");
        return 1;
    }

    private static int splitAreaAlongAxis(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final boolean splitAlongX,
            final int coord
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> targets = resolveTargetAreaIds(player, manager, mesh, null);
        if (targets.size() != 1) {
            source.sendFailure(BotMessages.error("[CSBot] 请先单选 1 个要拆分的 Area"));
            return 0;
        }
        final int targetId = targets.getFirst();
        final Optional<NavMesh.SplitResult> resOpt = mesh.splitAreaAxis(targetId, splitAlongX, coord);
        if (resOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 切分坐标 " + (splitAlongX ? "X=" : "Z=") + coord
                    + " 不在 #" + targetId + " 的可切分范围内"));
            return 0;
        }
        final NavMesh.SplitResult res = resOpt.get();
        final NavEditorSession session = manager.navEditors().session(player.getUUID());
        session.clearSelection();
        session.selectInteractive(res.focus().id());
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        reply(source, "[CSBot] 已沿 " + (splitAlongX ? "X=" : "Z=") + coord + " 将 #" + targetId
                + " 拆分为 #" + res.created().get(0).id() + " 与 #" + res.created().get(1).id()
                + "\n保存 /csbot nav save");
        return 1;
    }

    private static int deleteAreas(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final Integer explicitId
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> targets = resolveTargetAreaIds(player, manager, mesh, explicitId);
        if (targets.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 无可删除的 Area"));
            return 0;
        }
        int deleted = 0;
        for (final int id : targets) {
            if (mesh.deleteArea(id)) {
                deleted++;
            }
        }
        manager.navEditors().session(player.getUUID()).pruneMissingAreas(id -> mesh.area(id) != null);
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        final int count = deleted;
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已删除 " + count + " 个 Area"), false);
        return count;
    }

    // =========================================================================
    // Connection CRUD
    // =========================================================================

    private static int listConnections(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final Integer explicitId
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> targets = resolveTargetAreaIds(player, manager, mesh, explicitId);
        if (targets.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 未找到目标 Area"));
            return 0;
        }
        final NavArea area = mesh.area(targets.getFirst());
        if (area == null) {
            return 0;
        }
        final StringBuilder sb = new StringBuilder("[CSBot] Area #").append(area.id())
                .append(" 出边 (").append(area.connections().size()).append("):");
        for (final NavConnection c : area.connections()) {
            sb.append("\n  -> #").append(c.targetAreaId())
                    .append(" [").append(c.type().name()).append("] portal=(")
                    .append(String.format(Locale.ROOT, "%.1f, %.1f, %.1f",
                            c.portalX(), c.portalY(), c.portalZ()))
                    .append(")");
        }
        sb.append("\n入边来源: ").append(mesh.inboundAreaIds(area.id()));
        source.sendSuccess(() -> BotMessages.message(sb.toString()), false);
        return area.connections().size();
    }

    private static int addConnFromSelection(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String rawType,
            final boolean twoWay
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavLinkType type = parseLinkType(source, rawType);
        if (type == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> sel = manager.navEditors().session(player.getUUID()).selectedAreaList();
        if (sel.size() < 2) {
            source.sendFailure(BotMessages.error("[CSBot] 请在多选模式下按顺序至少选中 2 个 Area"));
            return 0;
        }
        int created = 0;
        for (int i = 0; i < sel.size() - 1; i++) {
            if (mesh.addOrUpdateConnection(sel.get(i), sel.get(i + 1), type, twoWay)) {
                created++;
            }
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        final int count = created;
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已按选区顺序添加 " + count + " 组" + (twoWay ? "双向" : "单向")
                        + "连接 [" + type.name() + "]"), false);
        return count;
    }

    private static int addConnExplicit(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int fromId,
            final int toId,
            final String rawType,
            final boolean twoWay
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavLinkType type = parseLinkType(source, rawType);
        if (type == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        if (!mesh.addOrUpdateConnection(fromId, toId, type, twoWay)) {
            source.sendFailure(BotMessages.error("[CSBot] 连接失败，请检查 Area ID 是否有效"));
            return 0;
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已添加连接 #" + fromId + (twoWay ? " <-> #" : " -> #") + toId
                        + " [" + type.name() + "]"), false);
        return 1;
    }

    private static int updateConnTypeExplicit(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int fromId,
            final int toId,
            final String rawType
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavLinkType type = parseLinkType(source, rawType);
        if (type == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        if (!mesh.updateConnectionType(fromId, toId, type)) {
            source.sendFailure(BotMessages.error("[CSBot] 未找到连接 #" + fromId + " -> #" + toId));
            return 0;
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已更新连接 #" + fromId + " -> #" + toId + " 类型为 " + type.name()), false);
        return 1;
    }

    private static int updateConnTypeSelection(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String rawType
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final List<Integer> sel = manager.navEditors().session(player.getUUID()).selectedAreaList();
        if (sel.size() < 2) {
            source.sendFailure(BotMessages.error("[CSBot] 请至少选中 2 个 Area"));
            return 0;
        }
        return updateConnTypeExplicit(source, manager, bridge, sel.get(0), sel.get(1), rawType);
    }

    private static int updateConnPortal(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int fromId,
            final int toId
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        if (!mesh.updateConnectionPortal(fromId, toId, player.getX(), player.getY(), player.getZ())) {
            source.sendFailure(BotMessages.error("[CSBot] 未找到连接 #" + fromId + " -> #" + toId));
            return 0;
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已将连接 #" + fromId + " -> #" + toId + " 的 portal 更新为当前脚下坐标"), false);
        return 1;
    }

    private static int removeConnSelection(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final boolean twoWay
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        final List<Integer> sel = manager.navEditors().session(player.getUUID()).selectedAreaList();
        if (sel.size() < 2) {
            source.sendFailure(BotMessages.error("[CSBot] 请至少选中 2 个 Area"));
            return 0;
        }
        int removed = 0;
        for (int i = 0; i < sel.size() - 1; i++) {
            if (mesh.removeConnection(sel.get(i), sel.get(i + 1), twoWay)) {
                removed++;
            }
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        final int count = removed;
        source.sendSuccess(() -> BotMessages.message("[CSBot] 已移除 " + count + " 组连接"), false);
        return count;
    }

    private static int removeConnExplicit(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final int fromId,
            final int toId,
            final boolean twoWay
    ) {
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final NavMesh mesh = resolvePlayerMesh(source, player, manager, bridge, false);
        if (mesh == null) {
            return 0;
        }
        if (!mesh.removeConnection(fromId, toId, twoWay)) {
            source.sendFailure(BotMessages.error("[CSBot] 未找到指定连接"));
            return 0;
        }
        manager.navEditors().notifyMeshChanged(mesh.arenaName());
        source.sendSuccess(() -> BotMessages.message(
                "[CSBot] 已移除连接 #" + fromId + (twoWay ? " <-> #" : " -> #") + toId), false);
        return 1;
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static void reply(final CommandSourceStack source, final String message) {
        final Component comp = BotMessages.message(message);
        if (source.getEntity() instanceof ServerPlayer player) {
            player.sendSystemMessage(comp);
        } else {
            source.sendSuccess(() -> comp, false);
        }
    }

    private static ServerPlayer requirePlayer(final CommandSourceStack source) {
        if (source.getEntity() instanceof ServerPlayer player) {
            return player;
        }
        source.sendFailure(BotMessages.error("[CSBot] 该命令只能由玩家执行"));
        return null;
    }

    private static String resolveArenaName(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String explicitArena
    ) {
        if (explicitArena != null && !explicitArena.isBlank()) {
            return explicitArena;
        }
        if (source.getEntity() instanceof ServerPlayer player) {
            final Optional<String> found = manager.navEditors().resolveArenaAtPlayer(player, bridge);
            if (found.isPresent()) {
                return found.get();
            }
        }
        source.sendFailure(BotMessages.error("[CSBot] 无法识别当前竞技场，请在竞技场维度内执行或指定竞技场名"));
        return null;
    }

    private static NavMesh resolvePlayerMesh(
            final CommandSourceStack source,
            final ServerPlayer player,
            final BotManager manager,
            final BotHostBridge bridge,
            final boolean createIfMissing
    ) {
        if (bridge == null) {
            source.sendFailure(BotMessages.error("[CSBot] CubedStrike 主插件桥接未就绪"));
            return null;
        }
        final Optional<String> arenaOpt = manager.navEditors().resolveArenaAtPlayer(player, bridge);
        if (arenaOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[CSBot] 当前维度不是竞技场"));
            return null;
        }
        if (createIfMissing) {
            return manager.navMeshes().getOrCreateEmpty(arenaOpt.get());
        }
        final Optional<NavMesh> meshOpt = manager.navMeshes().get(arenaOpt.get());
        if (meshOpt.isEmpty()) {
            source.sendFailure(BotMessages.error(
                    "[CSBot] 竞技场 '" + arenaOpt.get() + "' 尚未加载导航网格，请先执行 /csbot nav bake"));
            return null;
        }
        return meshOpt.get();
    }

    private static List<Integer> resolveTargetAreaIds(
            final ServerPlayer player,
            final BotManager manager,
            final NavMesh mesh,
            final Integer explicitId
    ) {
        if (explicitId != null) {
            return mesh.area(explicitId) != null ? List.of(explicitId) : List.of();
        }
        final List<Integer> selected = manager.navEditors().session(player.getUUID()).selectedAreaList();
        if (!selected.isEmpty()) {
            final List<Integer> valid = new ArrayList<>();
            for (final int id : selected) {
                if (mesh.area(id) != null) {
                    valid.add(id);
                }
            }
            if (!valid.isEmpty()) {
                return valid;
            }
        }
        final NavArea nearest = mesh.findNearestArea(player.getX(), player.getY(), player.getZ());
        return nearest == null ? List.of() : List.of(nearest.id());
    }

    private static NavLinkType parseLinkType(final CommandSourceStack source, final String raw) {
        try {
            return NavLinkType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (final IllegalArgumentException ignored) {
            source.sendFailure(BotMessages.error(
                    "[CSBot] 无效连接类型\n可选难度 WALK / JUMP / DROP / CROUCH / LADDER"));
            return null;
        }
    }

    // ==================== BrainLink Advanced Debugger ====================

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> buildBrainlinkSubtree(
            final BotManager manager,
            final Supplier<BotHostBridge> bridgeSupplier
    ) {
        final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> botNames =
                (ctx, builder) -> {
                    for (final BotManager.ManagedBot entry : manager.bots()) {
                        builder.suggest(entry.player().getGameProfile().getName());
                    }
                    return builder.buildFuture();
                };
        final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> throwKinds =
                (ctx, builder) -> {
                    for (final String k : List.of("smoke", "flash", "he", "molotov")) {
                        builder.suggest(k);
                    }
                    return builder.buildFuture();
                };

        return Commands.literal("brainlink")
                .requires(source -> hasPermission(source, bridgeSupplier, PERM_BRAINLINK))
                .then(Commands.literal("on")
                        .executes(ctx -> setBrainlinkEnabled(ctx.getSource(), manager, true)))
                .then(Commands.literal("off")
                        .executes(ctx -> setBrainlinkEnabled(ctx.getSource(), manager, false)))
                .then(Commands.literal("resetround")
                        .executes(ctx -> brainlinkResetRound(ctx.getSource(), manager, bridgeSupplier.get(), null))
                        .then(Commands.argument("arena", StringArgumentType.word())
                                .executes(ctx -> brainlinkResetRound(ctx.getSource(), manager, bridgeSupplier.get(),
                                        StringArgumentType.getString(ctx, "arena")))))
                .then(Commands.literal("tp")
                        .then(Commands.argument("bot", StringArgumentType.word())
                                .suggests(botNames)
                                .executes(ctx -> brainlinkTpBot(ctx.getSource(), manager,
                                        StringArgumentType.getString(ctx, "bot")))))
                .then(Commands.literal("stopwar")
                        .executes(ctx -> brainlinkStopWar(ctx.getSource(), manager, null, null))
                        .then(Commands.literal("on")
                                .executes(ctx -> brainlinkStopWar(ctx.getSource(), manager, null, Boolean.TRUE)))
                        .then(Commands.literal("off")
                                .executes(ctx -> brainlinkStopWar(ctx.getSource(), manager, null, Boolean.FALSE)))
                        .then(Commands.argument("bot", StringArgumentType.word())
                                .suggests(botNames)
                                .executes(ctx -> brainlinkStopWar(ctx.getSource(), manager,
                                        StringArgumentType.getString(ctx, "bot"), null))
                                .then(Commands.literal("on")
                                        .executes(ctx -> brainlinkStopWar(ctx.getSource(), manager,
                                                StringArgumentType.getString(ctx, "bot"), Boolean.TRUE)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> brainlinkStopWar(ctx.getSource(), manager,
                                                StringArgumentType.getString(ctx, "bot"), Boolean.FALSE)))))
                .then(Commands.literal("order")
                        .then(Commands.argument("bot", StringArgumentType.word())
                                .suggests(botNames)
                                .then(Commands.literal("clear")
                                        .executes(ctx -> brainlinkOrderClear(ctx.getSource(), manager,
                                                StringArgumentType.getString(ctx, "bot"))))
                                .then(Commands.literal("throw")
                                        .then(Commands.argument("kind", StringArgumentType.word())
                                                .suggests(throwKinds)
                                                .executes(ctx -> brainlinkOrderThrowHere(
                                                        ctx.getSource(), manager, bridgeSupplier.get(),
                                                        StringArgumentType.getString(ctx, "bot"),
                                                        StringArgumentType.getString(ctx, "kind")))
                                                .then(Commands.literal("here")
                                                        .executes(ctx -> brainlinkOrderThrowHere(
                                                                ctx.getSource(), manager, bridgeSupplier.get(),
                                                                StringArgumentType.getString(ctx, "bot"),
                                                                StringArgumentType.getString(ctx, "kind"))))
                                                .then(Commands.literal("area")
                                                        .then(Commands.argument("areaId", IntegerArgumentType.integer(1))
                                                                .executes(ctx -> brainlinkOrderThrowArea(
                                                                        ctx.getSource(), manager, bridgeSupplier.get(),
                                                                        StringArgumentType.getString(ctx, "bot"),
                                                                        StringArgumentType.getString(ctx, "kind"),
                                                                        IntegerArgumentType.getInteger(ctx, "areaId")))))
                                                .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                                                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                                                .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                                                        .executes(ctx -> brainlinkOrderThrowPos(
                                                                                ctx.getSource(), manager, bridgeSupplier.get(),
                                                                                StringArgumentType.getString(ctx, "bot"),
                                                                                StringArgumentType.getString(ctx, "kind"),
                                                                                DoubleArgumentType.getDouble(ctx, "x"),
                                                                                DoubleArgumentType.getDouble(ctx, "y"),
                                                                                DoubleArgumentType.getDouble(ctx, "z"))))))))
                                .then(Commands.literal("goto")
                                        .then(Commands.literal("here")
                                                .executes(ctx -> brainlinkOrderGotoHere(
                                                        ctx.getSource(), manager,
                                                        StringArgumentType.getString(ctx, "bot"), List.of()))
                                                .then(Commands.literal("must-pass")
                                                        .then(Commands.argument("area1", IntegerArgumentType.integer(1))
                                                                .executes(ctx -> brainlinkOrderGotoHere(
                                                                        ctx.getSource(), manager,
                                                                        StringArgumentType.getString(ctx, "bot"),
                                                                        List.of(IntegerArgumentType.getInteger(ctx, "area1"))))
                                                                .then(Commands.argument("area2", IntegerArgumentType.integer(1))
                                                                        .executes(ctx -> brainlinkOrderGotoHere(
                                                                                ctx.getSource(), manager,
                                                                                StringArgumentType.getString(ctx, "bot"),
                                                                                List.of(
                                                                                        IntegerArgumentType.getInteger(ctx, "area1"),
                                                                                        IntegerArgumentType.getInteger(ctx, "area2"))))))))
                                        .then(Commands.literal("area")
                                                .then(Commands.argument("destArea", IntegerArgumentType.integer(1))
                                                        .executes(ctx -> brainlinkOrderGotoArea(
                                                                ctx.getSource(), manager,
                                                                StringArgumentType.getString(ctx, "bot"),
                                                                IntegerArgumentType.getInteger(ctx, "destArea"),
                                                                List.of()))
                                                        .then(Commands.literal("must-pass")
                                                                .then(Commands.argument("area1", IntegerArgumentType.integer(1))
                                                                        .executes(ctx -> brainlinkOrderGotoArea(
                                                                                ctx.getSource(), manager,
                                                                                StringArgumentType.getString(ctx, "bot"),
                                                                                IntegerArgumentType.getInteger(ctx, "destArea"),
                                                                                List.of(IntegerArgumentType.getInteger(ctx, "area1"))))
                                                                        .then(Commands.argument("area2", IntegerArgumentType.integer(1))
                                                                                .executes(ctx -> brainlinkOrderGotoArea(
                                                                                        ctx.getSource(), manager,
                                                                                        StringArgumentType.getString(ctx, "bot"),
                                                                                        IntegerArgumentType.getInteger(ctx, "destArea"),
                                                                                        List.of(
                                                                                                IntegerArgumentType.getInteger(ctx, "area1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "area2")))))))))
                                        .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                                                .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                                        .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                                                .executes(ctx -> brainlinkOrderGotoPos(
                                                                        ctx.getSource(), manager,
                                                                        StringArgumentType.getString(ctx, "bot"),
                                                                        DoubleArgumentType.getDouble(ctx, "x"),
                                                                        DoubleArgumentType.getDouble(ctx, "y"),
                                                                        DoubleArgumentType.getDouble(ctx, "z"),
                                                                        List.of()))
                                                                .then(Commands.literal("must-pass")
                                                                        .then(Commands.argument("area1", IntegerArgumentType.integer(1))
                                                                                .executes(ctx -> brainlinkOrderGotoPos(
                                                                                        ctx.getSource(), manager,
                                                                                        StringArgumentType.getString(ctx, "bot"),
                                                                                        DoubleArgumentType.getDouble(ctx, "x"),
                                                                                        DoubleArgumentType.getDouble(ctx, "y"),
                                                                                        DoubleArgumentType.getDouble(ctx, "z"),
                                                                                        List.of(IntegerArgumentType.getInteger(ctx, "area1"))))
                                                                                .then(Commands.argument("area2", IntegerArgumentType.integer(1))
                                                                                        .executes(ctx -> brainlinkOrderGotoPos(
                                                                                                ctx.getSource(), manager,
                                                                                                StringArgumentType.getString(ctx, "bot"),
                                                                                                DoubleArgumentType.getDouble(ctx, "x"),
                                                                                                DoubleArgumentType.getDouble(ctx, "y"),
                                                                                                DoubleArgumentType.getDouble(ctx, "z"),
                                                                                                List.of(
                                                                                                        IntegerArgumentType.getInteger(ctx, "area1"),
                                                                                                        IntegerArgumentType.getInteger(ctx, "area2")))))))))))));
    }

    private static boolean requireBrainlinkOn(final CommandSourceStack source, final BotManager manager) {
        if (!manager.isBrainlinkEnabled()) {
            source.sendFailure(BotMessages.error("[BrainLink] 调试器未启用，请先执行 /csbot brainlink on"));
            return false;
        }
        return true;
    }

    private static int setBrainlinkEnabled(
            final CommandSourceStack source,
            final BotManager manager,
            final boolean enabled
    ) {
        manager.setBrainlinkEnabled(enabled);
        source.sendSuccess(() -> BotMessages.message(
                enabled
                        ? "[BrainLink] 高级调试器已开启"
                        : "[BrainLink] 高级调试器已关闭，已清除所有 Bot 调试覆盖状态"), false);
        return 1;
    }

    private static int brainlinkResetRound(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String explicitArena
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        if (bridge == null) {
            source.sendFailure(BotMessages.error("[BrainLink] BotHostBridge 不可用"));
            return 0;
        }
        String arenaName = explicitArena;
        if (arenaName == null || arenaName.isBlank()) {
            final ServerPlayer player = source.getPlayer();
            if (player != null) {
                arenaName = manager.navEditors().resolveArenaAtPlayer(player, bridge).orElse(null);
            }
        }
        if (arenaName == null || arenaName.isBlank()) {
            source.sendFailure(BotMessages.error("[BrainLink] 请在竞技场内执行或指定竞技场名"));
            return 0;
        }
        final Optional<ArenaBotSnapshot> snapOpt = bridge.arenaSnapshot(arenaName);
        if (snapOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到竞技场: " + arenaName));
            return 0;
        }
        final MinecraftServer server = source.getServer();
        int killed = 0;
        for (final org.cubedstrike.api.bot.BotPlayerSnapshot p : snapOpt.get().players()) {
            if (!p.alive() || p.spectator()) {
                continue;
            }
            final ServerPlayer sp = server.getPlayerList().getPlayer(p.uuid());
            if (sp != null && sp.isAlive()) {
                sp.kill();
                killed++;
            }
        }
        int resetBots = 0;
        for (final BotManager.ManagedBot entry : manager.bots()) {
            if (arenaName.equalsIgnoreCase(entry.arenaName())) {
                entry.brain().resetAiStateForDebug();
                resetBots++;
            }
        }
        final String resolvedArena = arenaName;
        final int finalKilled = killed;
        final int finalReset = resetBots;
        source.sendSuccess(() -> BotMessages.message(
                "[BrainLink] 已强制结束竞技场 '" + resolvedArena + "' 本回合\n击杀 "
                        + finalKilled + " 人\n重置 " + finalReset + " 个 Bot AI"), false);
        return 1;
    }

    private static int brainlinkTpBot(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        final Optional<BotManager.ManagedBot> botOpt = manager.findByName(botName);
        if (botOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到 Bot: " + botName));
            return 0;
        }
        final BotManager.ManagedBot entry = botOpt.get();
        entry.player().teleportTo(
                player.serverLevel(),
                player.getX(), player.getY(), player.getZ(),
                player.getYRot(), player.getXRot());
        entry.brain().onTeleportedByDebug(player.getYRot(), player.getXRot());
        source.sendSuccess(() -> BotMessages.message(
                "[BrainLink] 已将 " + entry.player().getGameProfile().getName() + " 传送到你当前位置"), false);
        return 1;
    }

    private static int brainlinkStopWar(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName,
            final Boolean explicitState
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        if (botName != null && !botName.isBlank()) {
            final Optional<BotManager.ManagedBot> botOpt = manager.findByName(botName);
            if (botOpt.isEmpty()) {
                source.sendFailure(BotMessages.error("[BrainLink] 找不到 Bot: " + botName));
                return 0;
            }
            final BotManager.ManagedBot entry = botOpt.get();
            final boolean next = explicitState != null ? explicitState : !entry.brain().isBrainlinkStopWar();
            entry.brain().setBrainlinkStopWar(next);
            source.sendSuccess(() -> BotMessages.message(
                    "[BrainLink] " + entry.player().getGameProfile().getName()
                            + (next ? " 已进入停火状态" : " 已恢复交火")), false);
            return 1;
        }
        final java.util.Collection<BotManager.ManagedBot> all = manager.bots();
        if (all.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 当前没有在线 Bot"));
            return 0;
        }
        final boolean anyActive = all.stream().anyMatch(b -> !b.brain().isBrainlinkStopWar());
        final boolean next = explicitState != null ? explicitState : anyActive;
        for (final BotManager.ManagedBot entry : all) {
            entry.brain().setBrainlinkStopWar(next);
        }
        source.sendSuccess(() -> BotMessages.message(
                "[BrainLink] 全部 " + all.size() + " 个 Bot " + (next ? "已停火" : "已恢复交火")), false);
        return 1;
    }

    private static int brainlinkOrderClear(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        final Optional<BotManager.ManagedBot> botOpt = manager.findByName(botName);
        if (botOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到 Bot: " + botName));
            return 0;
        }
        botOpt.get().brain().clearBrainlinkOrders();
        source.sendSuccess(() -> BotMessages.message(
                "[BrainLink] 已清除 " + botOpt.get().player().getGameProfile().getName() + " 的手动任务"), false);
        return 1;
    }

    private static int brainlinkOrderGotoHere(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName,
            final List<Integer> mustPassIds
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        return brainlinkOrderGotoPos(source, manager, botName,
                player.getX(), player.getY(), player.getZ(), mustPassIds);
    }

    private static int brainlinkOrderGotoArea(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName,
            final int destAreaId,
            final List<Integer> mustPassIds
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        final Optional<BotManager.ManagedBot> botOpt = manager.findByName(botName);
        if (botOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到 Bot: " + botName));
            return 0;
        }
        final Optional<NavMesh> meshOpt = manager.navMeshes().get(botOpt.get().arenaName());
        if (meshOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 竞技场尚无 NavMesh"));
            return 0;
        }
        final NavArea dest = meshOpt.get().area(destAreaId);
        if (dest == null) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到目标 Area #" + destAreaId));
            return 0;
        }
        return brainlinkOrderGotoPos(source, manager, botName,
                dest.centerX(), dest.y(), dest.centerZ(), mustPassIds);
    }

    private static int brainlinkOrderGotoPos(
            final CommandSourceStack source,
            final BotManager manager,
            final String botName,
            final double x,
            final double y,
            final double z,
            final List<Integer> mustPassIds
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        final Optional<BotManager.ManagedBot> botOpt = manager.findByName(botName);
        if (botOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到 Bot: " + botName));
            return 0;
        }
        final BotManager.ManagedBot entry = botOpt.get();
        final List<org.cubedstrike.bot.ai.BotBrain.BrainlinkWaypoint> waypoints = new ArrayList<>();
        if (!mustPassIds.isEmpty()) {
            final Optional<NavMesh> meshOpt = manager.navMeshes().get(entry.arenaName());
            if (meshOpt.isEmpty()) {
                source.sendFailure(BotMessages.error("[BrainLink] 竞技场尚无 NavMesh，无法解析 must-pass Area"));
                return 0;
            }
            final NavMesh mesh = meshOpt.get();
            for (final int id : mustPassIds) {
                final NavArea area = mesh.area(id);
                if (area == null) {
                    source.sendFailure(BotMessages.error("[BrainLink] 找不到必经 Area #" + id));
                    return 0;
                }
                waypoints.add(new org.cubedstrike.bot.ai.BotBrain.BrainlinkWaypoint(
                        new org.cubedstrike.api.bot.BotPosition(area.centerX(), area.y(), area.centerZ()), id));
            }
        }
        waypoints.add(new org.cubedstrike.bot.ai.BotBrain.BrainlinkWaypoint(
                new org.cubedstrike.api.bot.BotPosition(x, y, z), -1));
        entry.brain().setBrainlinkGotoOrder(waypoints);
        final String mustDesc = mustPassIds.isEmpty() ? "" : "\n必经 Area " + mustPassIds;
        source.sendSuccess(() -> BotMessages.message(String.format(Locale.ROOT,
                "[BrainLink] 已命令 %s 前往 (%.1f, %.1f, %.1f)%s",
                entry.player().getGameProfile().getName(), x, y, z, mustDesc)), false);
        return 1;
    }

    private static int brainlinkOrderThrowHere(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String botName,
            final String kind
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        final ServerPlayer player = requirePlayer(source);
        if (player == null) {
            return 0;
        }
        return brainlinkOrderThrowPos(source, manager, bridge, botName, kind,
                player.getX(), player.getY(), player.getZ());
    }

    private static int brainlinkOrderThrowArea(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String botName,
            final String kind,
            final int areaId
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        final Optional<BotManager.ManagedBot> botOpt = manager.findByName(botName);
        if (botOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到 Bot: " + botName));
            return 0;
        }
        final Optional<NavMesh> meshOpt = manager.navMeshes().get(botOpt.get().arenaName());
        if (meshOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 竞技场尚无 NavMesh"));
            return 0;
        }
        final NavArea area = meshOpt.get().area(areaId);
        if (area == null) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到 Area #" + areaId));
            return 0;
        }
        return brainlinkOrderThrowPos(source, manager, bridge, botName, kind,
                area.centerX(), area.y(), area.centerZ());
    }

    private static int brainlinkOrderThrowPos(
            final CommandSourceStack source,
            final BotManager manager,
            final BotHostBridge bridge,
            final String botName,
            final String kind,
            final double x,
            final double y,
            final double z
    ) {
        if (!requireBrainlinkOn(source, manager)) {
            return 0;
        }
        if (bridge == null) {
            source.sendFailure(BotMessages.error("[BrainLink] BotHostBridge 不可用"));
            return 0;
        }
        final Optional<BotManager.ManagedBot> botOpt = manager.findByName(botName);
        if (botOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 找不到 Bot: " + botName));
            return 0;
        }
        final BotManager.ManagedBot entry = botOpt.get();
        final Optional<ArenaBotSnapshot> arenaOpt = bridge.arenaSnapshot(entry.arenaName());
        final Optional<org.cubedstrike.api.bot.BotPlayerSnapshot> selfOpt =
                bridge.playerSnapshot(entry.player().getUUID());
        if (arenaOpt.isEmpty() || selfOpt.isEmpty()) {
            source.sendFailure(BotMessages.error("[BrainLink] 无法获取该 Bot 的竞技场状态"));
            return 0;
        }
        final String err = entry.brain().orderBrainlinkThrow(
                kind,
                new org.cubedstrike.api.bot.BotPosition(x, y, z),
                arenaOpt.get(),
                selfOpt.get());
        if (err != null) {
            source.sendFailure(BotMessages.error("[BrainLink] " + err));
            return 0;
        }
        source.sendSuccess(() -> BotMessages.message(String.format(Locale.ROOT,
                "[BrainLink] 已命令 %s 向 (%.1f, %.1f, %.1f) 投掷 %s",
                entry.player().getGameProfile().getName(), x, y, z, kind)), false);
        return 1;
    }
}
