// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.config.ArenaConfig;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.cubedstrike.config.LocationPoint;
import org.cubedstrike.game.ArenaStatus;
import org.cubedstrike.game.GameManager;
import org.cubedstrike.game.GamePhase;
import org.cubedstrike.map.ArenaMapService;
import org.cubedstrike.scoreboard.MatchScoreboard;
import org.cubedstrike.shop.ArenaMenuService;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.command.CommandCompletion;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.command.exception.CommandException;
import org.spongepowered.api.command.parameter.ArgumentReader;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.plugin.PluginContainer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class CsCommand implements Command.Raw {
    private static final List<String> ROOT_COMMANDS = List.of(
            "gui", "join", "spectate", "leave", "setuparena", "enablearena",
            "disablearena", "rmarena", "forcestart", "reload",
            "setwaitinglobby", "tspawn", "ctspawn", "c4pos", "bake", "save");

    private final PluginContainer plugin;
    private final CubedStrikeConfigStore configs;
    private final GameManager games;
    private final ArenaMapService maps;
    private final ArenaMenuService menus;

    public CsCommand(final PluginContainer plugin,
            final CubedStrikeConfigStore configs, final GameManager games,
            final ArenaMapService maps) {
        this.plugin = plugin;
        this.configs = configs;
        this.games = games;
        this.maps = maps;
        this.menus = new ArenaMenuService(plugin, games);
    }

    public ArenaMenuService menus() {
        return this.menus;
    }

    @Override
    public CommandResult process(final CommandCause cause,
            final ArgumentReader.Mutable arguments) throws CommandException {
        final String raw = arguments.remaining().trim();
        final String[] parts = raw.isEmpty() ? new String[0] : raw.split("\\s+", 2);
        final String command = parts.length == 0 ? "help"
                : parts[0].toLowerCase(java.util.Locale.ROOT);
        final String rest = parts.length < 2 ? "" : parts[1].trim();
        try {
            return switch (command) {
                case "gui" -> this.gui(cause);
                case "join" -> this.join(cause, rest);
                case "spectate" -> this.spectate(cause, rest);
                case "leave" -> this.leave(cause);
                case "setuparena" -> this.setupArena(cause, rest);
                case "enablearena" -> this.setEnabled(cause, rest, true);
                case "disablearena" -> this.setEnabled(cause, rest, false);
                case "rmarena" -> this.removeArena(cause, rest);
                case "forcestart" -> this.forceStart(cause);
                case "reload" -> this.reload(cause, rest);
                case "setwaitinglobby" -> this.setPlace(cause, "lobby");
                case "tspawn" -> this.setPlace(cause, "t");
                case "ctspawn" -> this.setPlace(cause, "ct");
                case "c4pos" -> this.setPlace(cause, "c4");
                case "bake" -> this.bakeNav(cause);
                case "save" -> this.save(cause);
                default -> {
                    cause.sendMessage(this.help());
                    yield CommandResult.success();
                }
            };
        } catch (final IllegalArgumentException | IllegalStateException error) {
            cause.sendMessage(Component.text(error.getMessage(), NamedTextColor.RED));
            return CommandResult.error(Component.text(error.getMessage(), NamedTextColor.RED));
        }
    }

    private CommandResult gui(final CommandCause cause) {
        CommandPermissionGate.requireUser(cause, "cs.gui");
        final ServerPlayer player = this.player(cause);
        this.menus.open(player);
        return CommandResult.success();
    }

    private CommandResult join(final CommandCause cause, final String arenaName) {
        CommandPermissionGate.requireUser(cause, "cs.join");
        final ServerPlayer player = this.player(cause);
        if (arenaName.isBlank()) {
            throw new IllegalArgumentException("用法: /cs join <arena_name>");
        }
        this.games.join(player, arenaName).ifPresent(message -> {
            throw new IllegalArgumentException(message);
        });
        return CommandResult.success();
    }

    private CommandResult spectate(final CommandCause cause, final String arenaName) {
        CommandPermissionGate.requireUser(cause, "cs.spectate");
        final ServerPlayer player = this.player(cause);
        if (arenaName.isBlank()) {
            throw new IllegalArgumentException("用法: /cs spectate <arena_name>");
        }
        this.games.spectate(player, arenaName).ifPresent(message -> {
            throw new IllegalArgumentException(message);
        });
        return CommandResult.success();
    }

    private CommandResult leave(final CommandCause cause) {
        CommandPermissionGate.requireUser(cause, "cs.leave");
        final String problem = this.games.leave(this.player(cause), false).orElse(null);
        if (problem != null) {
            cause.sendMessage(Component.text(problem, NamedTextColor.YELLOW));
        }
        return CommandResult.success();
    }

    private CommandResult setupArena(final CommandCause cause, final String name) {
        this.requireAdmin(cause, "cs.setuparena");
        final ServerPlayer player = this.player(cause);
        if (this.games.arenaFor(player).isPresent()
                || this.games.isSpectating(player.uniqueId())) {
            throw new IllegalStateException("游戏中或旁观中的玩家不能设置竞技场。");
        }
        if (!this.configs.isArenaNameValid(name)) {
            throw new IllegalArgumentException("竞技场名称只能包含小写字母、数字、_、.、-");
        }
        ArenaConfig arena = this.configs.arenas().get(name);
        if (arena == null) {
            try {
                arena = this.configs.createArena(name);
            } catch (final java.io.IOException error) {
                throw new IllegalStateException("无法创建竞技场配置: " + error.getMessage());
            }
            this.games.reloadRuntimeArenas();
        } else if (arena.map().enabled()) {
            throw new IllegalStateException("必须先停用竞技场才能进入设置。");
        }
        this.games.setupPlayer(player, name);
        final String finalName = arena.name();
        this.maps.setupWorld(player, arena).whenComplete((ignored, error) ->
                this.onServer(() -> {
                    if (error != null) {
                        this.games.leaveSetup(player);
                        this.message(player, "进入竞技场地图失败: " + rootMessage(error),
                                NamedTextColor.RED);
                    } else {
                        this.games.configureArena(finalName);
                        this.message(player, "已进入 " + finalName + " 设置模式。",
                                NamedTextColor.GREEN);
                    }
                }));
        return CommandResult.success();
    }

    private CommandResult setEnabled(final CommandCause cause, final String name,
            final boolean enabled) {
        this.requireAdmin(cause, enabled ? "cs.enablearena" : "cs.disablearena");
        this.requireNotPlaying(cause);
        final ArenaConfig config = this.configs.arenas().get(name);
        if (config == null) {
            throw new IllegalArgumentException("竞技场不存在。");
        }
        final var runtime = this.games.arena(name).orElse(null);
        if (!enabled) {
            if (runtime != null && runtime.isPlaying()) {
                throw new IllegalStateException("正在游戏的竞技场不能停用。");
            }
            if (runtime != null && runtime.phase() == GamePhase.LOBBY) {
                for (final var state : List.copyOf(runtime.players().values())) {
                    Sponge.server().player(state.playerId()).ifPresent(player ->
                            this.games.leave(player, false));
                }
                runtime.players().clear();
                runtime.countdown(0);
            }
            try {
                this.configs.setArenaEnabled(name, false);
            } catch (final java.io.IOException error) {
                throw new IllegalStateException("保存配置失败: " + error.getMessage());
            }
            if (runtime != null) {
                runtime.config(this.configs.arena(name));
                runtime.status(ArenaStatus.DISABLED);
            }
            cause.sendMessage(Component.text("竞技场已停用。", NamedTextColor.YELLOW));
            return CommandResult.success();
        }
        config.validatePlayable();
        if (!java.nio.file.Files.isRegularFile(this.configs.arenaCache(name))) {
            throw new IllegalStateException("竞技场缓存不存在，请先执行 /cs save。");
        }
        if (config.map().enabled() && runtime != null
                && (runtime.status() == ArenaStatus.AVAILABLE
                || runtime.status() == ArenaStatus.IN_GAME
                || runtime.status() == ArenaStatus.RESTORING)) {
            // 重复启用会触发“删维度→导入”，对进行中的对局是破坏性的。
            throw new IllegalStateException("竞技场已启用。");
        }
        if (runtime != null && runtime.status() == ArenaStatus.RESTORING) {
            throw new IllegalStateException("竞技场正在还原，请稍候。");
        }
        if (runtime != null) {
            runtime.status(ArenaStatus.RESTORING);
            runtime.restrictionReason(null);
        }
        this.maps.restore(name).whenComplete((ignored, error) ->
                this.onServer(() -> {
                    if (error != null) {
                        if (runtime != null) {
                            runtime.status(ArenaStatus.RESTORE_FAILED);
                            runtime.restrictionReason(rootMessage(error));
                        }
                        cause.sendMessage(Component.text("竞技场还原失败: "
                                + rootMessage(error), NamedTextColor.RED));
                        return;
                    }
                    try {
                        this.configs.setArenaEnabled(name, true);
                        if (runtime != null) {
                            runtime.config(this.configs.arena(name));
                            runtime.status(ArenaStatus.AVAILABLE);
                            runtime.restrictionReason(null);
                        }
                        this.games.configureArena(name);
                        cause.sendMessage(Component.text("竞技场已启用。",
                                NamedTextColor.GREEN));
                    } catch (final java.io.IOException saveError) {
                        cause.sendMessage(Component.text("地图已还原，但配置保存失败: "
                                + saveError.getMessage(), NamedTextColor.RED));
                    }
                }));
        return CommandResult.success();
    }

    private CommandResult removeArena(final CommandCause cause, final String name) {
        this.requireAdmin(cause, "cs.rmarena");
        this.requireNotPlaying(cause);
        final ArenaConfig config = this.configs.arenas().get(name);
        if (config == null) {
            throw new IllegalArgumentException("竞技场不存在。");
        }
        if (config.map().enabled()) {
            throw new IllegalStateException("删除前必须停用竞技场。");
        }
        try {
            this.configs.deleteArenaDefinition(name);
            this.games.reloadRuntimeArenas();
        } catch (final java.io.IOException error) {
            throw new IllegalStateException("删除竞技场失败: " + error.getMessage());
        }
        cause.sendMessage(Component.text("竞技场配置和缓存已删除；维度目录保留。",
                NamedTextColor.YELLOW));
        return CommandResult.success();
    }

    private CommandResult forceStart(final CommandCause cause) {
        this.requireAdmin(cause, "cs.forcestart");
        final ServerPlayer player = this.player(cause);
        this.games.forceStart(player).ifPresent(message -> {
            throw new IllegalStateException(message);
        });
        return CommandResult.success();
    }

    private CommandResult reload(final CommandCause cause, final String mode) {
        this.requireAdmin(cause, "cs.reload");
        this.requireNotPlaying(cause);
        final String normalized = mode.isBlank() ? "safe" : mode.toLowerCase();
        try {
            if (normalized.equals("safe") || normalized.equals("main")
                    || normalized.equals("shop") || normalized.equals("all")) {
                if (!normalized.equals("shop")) {
                    this.configs.reloadMain();
                }
                if (!normalized.equals("main")) {
                    final var report = this.configs.reloadShop();
                    if (!report.success()) {
                        throw new IllegalStateException(String.join("; ", report.errors()));
                    }
                }
            }
            if (normalized.equals("arena") || normalized.equals("all")) {
                final Set<String> protectedArenas = new HashSet<>();
                final Set<String> active = new HashSet<>();
                this.games.arenas().forEach((name, arena) -> {
                    if (!arena.players().isEmpty()) {
                        protectedArenas.add(name);
                        active.add(name);
                    }
                });
                final var report = this.configs.reloadArenas(protectedArenas);
                if (!report.success()) {
                    throw new IllegalStateException(String.join("; ", report.errors()));
                }
                this.games.reloadRuntimeArenas();
                this.games.restoreEnabledArenas();
            }
            if (!Set.of("safe", "main", "shop", "arena", "all").contains(normalized)) {
                throw new IllegalArgumentException("未知重载模式。");
            }
            cause.sendMessage(Component.text("配置重载完成。", NamedTextColor.GREEN));
        } catch (final java.io.IOException error) {
            throw new IllegalStateException("配置重载失败: " + error.getMessage());
        }
        return CommandResult.success();
    }

    private CommandResult setPlace(final CommandCause cause, final String kind) {
        this.requireAdmin(cause, "cs.setuparena");
        final ServerPlayer player = this.player(cause);
        final String name = this.games.setupArenaFor(player)
                .orElseThrow(() -> new IllegalStateException("请先执行 /cs setuparena。"));
        final ArenaConfig config = this.configs.arena(name);
        if (!player.world().key().equals(
                org.multiworldplatform.MultiWorldPlatform.api().keyForName(name))) {
            throw new IllegalStateException("你不在该竞技场维度。");
        }
        final LocationPoint point = new LocationPoint(player.position().x(),
                player.position().y(), player.position().z());
        final ArenaConfig updated = switch (kind) {
            case "lobby" -> config.withLobby(point);
            case "t" -> {
                if (config.place().tSpawns().size() >= 5) {
                    throw new IllegalStateException("T 出生点最多五个。");
                }
                yield config.withTSpawn(point);
            }
            case "ct" -> {
                if (config.place().ctSpawns().size() >= 5) {
                    throw new IllegalStateException("CT 出生点最多五个。");
                }
                yield config.withCtSpawn(point);
            }
            case "c4" -> {
                if (config.place().c4Plants().size() >= 2) {
                    throw new IllegalStateException("C4 安放点最多两个。");
                }
                yield config.withC4Plant(point);
            }
            default -> throw new IllegalArgumentException("未知坐标类型");
        };
        try {
            this.configs.saveArena(updated);
        } catch (final java.io.IOException error) {
            throw new IllegalStateException("保存竞技场失败: " + error.getMessage());
        }
        if (updated.tSpawnOverlapsPlant(this.configs.main().game().c4PlantRange())) {
            this.plugin.logger().warn(
                    "Arena '{}' has a T spawn inside a C4 plant radius", name);
        }
        cause.sendMessage(Component.text("坐标已记录。", NamedTextColor.GREEN));
        return CommandResult.success();
    }

    private CommandResult bakeNav(final CommandCause cause) {
        this.requireAdmin(cause, "cs.setuparena");
        final ServerPlayer player = this.player(cause);
        final String name = this.games.setupArenaFor(player)
                .orElseThrow(() -> new IllegalStateException("请先执行 /cs setuparena。"));
        if (!player.world().key().equals(
                org.multiworldplatform.MultiWorldPlatform.api().keyForName(name))) {
            throw new IllegalStateException("你不在该竞技场维度。");
        }
        final var service = org.cubedstrike.api.PlatformSpecializedRegistry
                .botNavBakeService()
                .orElseThrow(() -> new IllegalStateException(
                        "未安装 CubedStrike Bot 扩展，无法烘焙导航网格。"));
        this.message(player, "正在烘焙 " + name + " 导航网格（后台线程合并与保存）...",
                NamedTextColor.YELLOW);
        service.bakeArenaNav(name).whenComplete((result, error) -> this.onServer(() -> {
            if (error != null) {
                this.message(player, "烘焙导航网格失败: " + rootMessage(error),
                        NamedTextColor.RED);
            } else if (result == null || !result.success()) {
                this.message(player, "烘焙导航网格失败: "
                        + (result == null ? "未知错误" : result.message()), NamedTextColor.RED);
            } else {
                this.message(player, result.message(), NamedTextColor.GREEN);
            }
        }));
        return CommandResult.success();
    }

    private CommandResult save(final CommandCause cause) {
        this.requireAdmin(cause, "cs.setuparena");
        final ServerPlayer player = this.player(cause);
        final String name = this.games.setupArenaFor(player)
                .orElseThrow(() -> new IllegalStateException("当前不在竞技场设置模式。"));
        final ArenaConfig config = this.configs.arena(name);
        config.validatePlayable();
        this.games.leaveSetup(player);
        this.maps.teleportOut(player)
                .thenCompose(ignored -> this.maps.save(name))
                .whenComplete((ignored, error) -> this.onServer(() -> {
                    if (error == null) {
                        this.configs.arenas().get(name);
                        final var runtime = this.games.arena(name).orElse(null);
                        if (runtime != null) {
                            runtime.status(ArenaStatus.DISABLED);
                        }
                        this.message(player, "竞技场地图已缓存。",
                                NamedTextColor.GREEN);
                    } else {
                        this.plugin.logger().error(
                                "Arena '{}' 保存缓存失败: {}", name, rootMessage(error));
                        this.message(player, "保存地图失败: " + rootMessage(error),
                                NamedTextColor.RED);
                    }
                }));
        return CommandResult.success();
    }

    private ServerPlayer player(final CommandCause cause) {
        return cause.first(ServerPlayer.class).orElseThrow(() ->
                new IllegalStateException("该命令只能由玩家执行。"));
    }

    private void requireAdmin(final CommandCause cause, final String node) {
        CommandPermissionGate.requireAdmin(cause, node);
    }

    private void requireNotPlaying(final CommandCause cause) {
        final ServerPlayer player = cause.first(ServerPlayer.class).orElse(null);
        if (player != null && (this.games.arenaFor(player).isPresent()
                || this.games.isSpectating(player.uniqueId()))) {
            throw new IllegalStateException("游戏中或旁观中的玩家不能执行该命令。");
        }
    }

    private void onServer(final Runnable action) {
        Sponge.server().scheduler().submit(Task.builder()
                .plugin(this.plugin).execute(action).build());
    }

    private void message(final ServerPlayer player, final String message,
            final NamedTextColor color) {
        player.sendMessage(Component.text(message, color));
    }

    @Override
    public List<CommandCompletion> complete(final CommandCause cause,
            final ArgumentReader.Mutable arguments) {
        final String raw = arguments.remaining().trim();
        final String[] parts = raw.split("\\s+");
        if (parts.length <= 1) {
            return ROOT_COMMANDS.stream().filter(value -> value.startsWith(raw))
                    .map(CommandCompletion::of).toList();
        }
        if (Set.of("join", "spectate", "enablearena", "disablearena", "rmarena",
                "setuparena").contains(parts[0])) {
            final String prefix = parts[1];
            return this.configs.arenas().keySet().stream()
                    .filter(name -> name.startsWith(prefix))
                    .map(CommandCompletion::of).toList();
        }
        if (parts[0].equals("reload")) {
            return List.of("main", "shop", "arena", "all").stream()
                    .filter(value -> value.startsWith(parts[1]))
                    .map(CommandCompletion::of).toList();
        }
        return List.of();
    }

    @Override
    public boolean canExecute(final CommandCause cause) {
        return true;
    }

    @Override
    public Optional<Component> shortDescription(final CommandCause cause) {
        return Optional.of(Component.text("CubedStrike 竞技场命令"));
    }

    @Override
    public Optional<Component> extendedDescription(final CommandCause cause) {
        return Optional.of(this.help());
    }

    @Override
    public Component usage(final CommandCause cause) {
        return Component.text("/cs <gui|join|leave|setuparena|...>");
    }

    private Component help() {
        return Component.text("""
                /cs gui | join <arena> | spectate <arena> | leave | forcestart
                /cs setuparena <arena> | setwaitinglobby | tspawn | ctspawn | c4pos | bake | save
                /cs enablearena|disablearena|rmarena <arena>
                /cs reload [main|shop|arena|all]
                /shout <message>""");
    }

    private static String rootMessage(final Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
