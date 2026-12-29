// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.analyzer.MatchAnalyzerRecorder;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionType;
import org.cubedstrike.api.combat.CombatActionContext;
import org.cubedstrike.api.combat.CombatActionResult;
import org.cubedstrike.api.combat.CombatActionType;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.DamageResult;
import org.cubedstrike.api.damage.DeathInfo;
import org.cubedstrike.api.damage.HitZone;
import org.cubedstrike.api.world.ArenaCleanupScope;
import org.cubedstrike.chat.DeathMessageContext;
import org.cubedstrike.chat.DeathMessageFormatter;
import org.cubedstrike.chat.RoundDiagnosticEngine;
import org.cubedstrike.config.AnalyzerSettings;
import org.cubedstrike.config.ArenaConfig;
import org.cubedstrike.config.ChatSettings;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.cubedstrike.config.InventoryType;
import org.cubedstrike.config.KitItem;
import org.cubedstrike.config.LocationPoint;
import org.cubedstrike.config.MainConfig;
import org.cubedstrike.item.InventoryService;
import org.cubedstrike.item.ItemFactory;
import org.cubedstrike.item.ItemMarker;
import org.cubedstrike.map.ArenaMapService;
import org.cubedstrike.scoreboard.MatchScoreboard;
import org.cubedstrike.shop.ShopMenuService;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.block.BlockTypes;
import org.spongepowered.api.data.Keys;
import org.spongepowered.api.entity.Entity;
import org.spongepowered.api.entity.Item;
import org.spongepowered.api.entity.projectile.arrow.Arrow;
import org.spongepowered.api.entity.projectile.arrow.SpectralArrow;
import org.spongepowered.api.entity.living.player.gamemode.GameMode;
import org.spongepowered.api.entity.living.player.gamemode.GameModes;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.item.ItemTypes;
import org.spongepowered.api.event.cause.entity.damage.DamageTypes;
import org.spongepowered.api.event.cause.entity.damage.source.DamageSource;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.ItemStackSnapshot;
import org.spongepowered.api.item.inventory.Slot;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.util.MinecraftDayTime;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.api.world.server.ServerLocation;
import org.spongepowered.api.world.server.ServerWorld;
import org.spongepowered.plugin.PluginContainer;
import org.spongepowered.math.vector.Vector3i;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Server-thread owner for matchmaking, rounds, economy and C4 flow.
 */
public final class GameManager {
    private final PluginContainer plugin;
    private final CubedStrikeConfigStore configs;
    private final ArenaMapService maps;
    private final ItemFactory items;
    private final InventoryService inventories;
    private final MatchScoreboard scoreboards = new MatchScoreboard();
    private final DeathMessageFormatter deathMessages = new DeathMessageFormatter();
    private final RoundDiagnosticEngine roundDiagnostics = new RoundDiagnosticEngine();
    private final ShopMenuService shops;
    private final Map<String, ArenaRuntime> arenas = new LinkedHashMap<>();
    private final Map<UUID, String> playerArenas = new HashMap<>();
    private final Map<UUID, String> spectatorArenas = new HashMap<>();
    private final Map<UUID, String> setupPlayers = new HashMap<>();
    private final Set<UUID> teleporting = new HashSet<>();
    private final Set<String> c4ExplodingArenas = new HashSet<>();
    /** 断线时未能完成清理、需要在重新加入时重置的玩家。 */
    private final Set<UUID> rejoinResets = new HashSet<>();
    /** 重生落点最多尝试次数（每次间隔 {@link #RESPAWN_RETRY_TICKS} tick）。 */
    private static final int RESPAWN_PLACE_ATTEMPTS = 4;
    /** 游戏模式命令的复查次数：命令是异步执行的，需隔 tick 复核。 */
    private static final int MODE_CHECK_ATTEMPTS = 5;
    private static final int RESPAWN_RETRY_TICKS = 2;
    /** 传送成功后的复查次数（防止落点被原版重生/客户端回包顶回）。 */
    private static final int RESPAWN_VERIFY_PASSES = 1;

    public GameManager(final PluginContainer plugin,
            final CubedStrikeConfigStore configs, final ArenaMapService maps,
            final ItemFactory items, final InventoryService inventories) {
        this.plugin = plugin;
        this.configs = configs;
        this.maps = maps;
        this.items = items;
        this.inventories = inventories;
        this.shops = new ShopMenuService(plugin, configs, items, inventories);
        this.reloadRuntimeArenas();
    }

    public void reloadRuntimeArenas() {
        for (final ArenaConfig arena : this.configs.arenas().values()) {
            final ArenaStatus status;
            if (!arena.map().enabled()) {
                status = ArenaStatus.DISABLED;
            } else if (!java.nio.file.Files.isRegularFile(
                    this.configs.arenaCache(arena.name()))) {
                status = ArenaStatus.RESTORE_FAILED;
                this.plugin.logger().error(
                        "Arena '{}' is enabled but has no cache; it will not accept players",
                        arena.name());
            } else {
                status = ArenaStatus.RESTORING;
            }
            final ArenaRuntime existing = this.arenas.get(arena.name());
            if (existing == null) {
                this.arenas.put(arena.name(),
                        new ArenaRuntime(arena, status));
            } else if (!existing.isPlaying()) {
                existing.config(arena);
                if (!arena.map().enabled()) {
                    existing.status(ArenaStatus.DISABLED);
                } else if (!java.nio.file.Files.isRegularFile(
                        this.configs.arenaCache(arena.name()))) {
                    existing.status(ArenaStatus.RESTORE_FAILED);
                    this.plugin.logger().error(
                            "Arena '{}' is enabled but has no cache; "
                                    + "it will not accept players",
                            arena.name());
                } else if (existing.status() != ArenaStatus.AVAILABLE
                        && existing.status() != ArenaStatus.IN_GAME) {
                    existing.status(ArenaStatus.RESTORING);
                }
            }
        }
        this.arenas.keySet().removeIf(name -> !this.configs.arenas().containsKey(name));
    }

    public void restoreEnabledArenas() {
        for (final ArenaRuntime arena : this.arenas.values()) {
            if (arena.status() != ArenaStatus.RESTORING) {
                continue;
            }
            this.maps.restore(arena.name()).whenComplete((ignored, error) ->
                    this.onServer(() -> {
                        if (error == null) {
                            arena.status(ArenaStatus.AVAILABLE);
                            arena.restrictionReason(null);
                            this.configureArena(arena);
                            this.plugin.logger().info(
                                    "Arena '{}' restored for this server session",
                                    arena.name());
                        } else {
                            arena.status(ArenaStatus.RESTORE_FAILED);
                            arena.restrictionReason(rootMessage(error));
                            this.plugin.logger().error(
                                    "Arena '{}' restore failed: {}",
                                    arena.name(), rootMessage(error));
                        }
                    }));
        }
    }

    public void tick() {
        this.reconcileArenaOwnership();
        this.detectMissingPlayers();
        final Map<UUID, ServerPlayer> online = new HashMap<>();
        for (final ServerPlayer player : Sponge.server().onlinePlayers()) {
            online.put(player.uniqueId(), player);
            this.tickHunger(player);
        }
        for (final ArenaRuntime arena : List.copyOf(this.arenas.values())) {
            this.enforceGameModes(arena);
            switch (arena.phase()) {
                case LOBBY -> this.tickLobby(arena);
                case PREPARE -> this.tickPrepare(arena);
                case LIVE -> this.tickLive(arena);
                case CHECK -> this.tickCheck(arena);
                case FINAL -> this.tickFinal(arena);
            }
            if (arena.analyzer() != null
                    && (arena.phase() == GamePhase.LIVE || arena.phase() == GamePhase.CHECK)) {
                this.trackHealthIncreases(arena);
            }
            for (final UUID spectatorId : List.copyOf(arena.spectators())) {
                if (!online.containsKey(spectatorId)) {
                    arena.removeSpectator(spectatorId);
                    this.spectatorArenas.remove(spectatorId);
                    this.rejoinResets.add(spectatorId);
                }
            }
            for (final ServerPlayer player : online.values()) {
                if (arena.player(player.uniqueId()) != null
                        || arena.spectators().contains(player.uniqueId())) {
                    this.scoreboards.update(player, arena, this.configs.main());
                }
            }
        }
    }

    /**
     * 每 tick 核对权威索引（{@link #playerArenas}）与各竞技场名册的一致性。
     * 索引→名册缺失时清索引；名册→索引缺失时补索引；名册指向另一竞技场时
     * 删除该幽灵名册。任何修正都带 uuid/arena/名册大小告警，防止双归属或
     * 幽灵记录长期存在。
     */
    private void reconcileArenaOwnership() {
        for (final Map.Entry<UUID, String> entry :
                List.copyOf(this.playerArenas.entrySet())) {
            final UUID playerId = entry.getKey();
            final ArenaRuntime arena = this.arenas.get(entry.getValue());
            if (arena != null && arena.player(playerId) != null) {
                continue;
            }
            this.plugin.logger().warn(
                    "Arena index for player {} pointed to '{}' but the roster"
                            + " entry was missing; clearing the index"
                            + " (roster size {})",
                    playerId, entry.getValue(),
                    arena == null ? 0 : arena.players().size());
            this.playerArenas.remove(playerId);
        }
        for (final ArenaRuntime arena : this.arenas.values()) {
            for (final UUID playerId : List.copyOf(arena.players().keySet())) {
                final String indexed = this.playerArenas.get(playerId);
                if (arena.name().equals(indexed)) {
                    continue;
                }
                if (indexed == null) {
                    this.plugin.logger().warn(
                            "Player {} was in arena '{}' roster without an index"
                                    + " entry; restoring the index"
                                    + " (roster size {})",
                            playerId, arena.name(), arena.players().size());
                    this.playerArenas.put(playerId, arena.name());
                } else {
                    this.plugin.logger().warn(
                            "Player {} was in arena '{}' roster but indexed to"
                                    + " '{}'; removing the ghost roster entry"
                                    + " (roster size {})",
                            playerId, arena.name(), indexed,
                            arena.players().size());
                    this.releasePlayer(playerId, arena);
                }
            }
        }
    }

    /**
     * 原子释放：把玩家从指定竞技场名册与权威索引成对移除。所有
     * leave/disconnect/detach/closeArena/startMatch 清理都走这里；玩家
     * 离线时同样生效（调用方不得把它包在在线判断里）。
     *
     * <p>若索引指向的是另一个竞技场，则本场只是幽灵名册：只删本场名册，
     * 保留权威归属，交给另一竞技场处理。</p>
     */
    private void releasePlayer(final UUID playerId, final ArenaRuntime arena) {
        if (arena == null) {
            final String stale = this.playerArenas.remove(playerId);
            if (stale != null) {
                this.plugin.logger().warn(
                        "Cleared stale arena index '{}' for player {}",
                        stale, playerId);
            }
            return;
        }
        arena.removePlayer(playerId);
        final String indexed = this.playerArenas.get(playerId);
        if (indexed == null) {
            return;
        }
        final ArenaRuntime indexedArena = this.arenas.get(indexed);
        if (indexedArena != null && indexedArena != arena) {
            this.plugin.logger().warn(
                    "Player {} released from arena '{}' but indexed to '{}';"
                            + " keeping the authoritative index",
                    playerId, arena.name(), indexed);
            return;
        }
        this.playerArenas.remove(playerId);
    }

    public Optional<String> join(final ServerPlayer player, final String arenaName) {
        final ArenaRuntime arena = this.arenas.get(arenaName);
        if (arena == null) {
            return Optional.of("竞技场不存在。");
        }
        // 双归属防护：权威索引与任一名册都必须为空才能加入。两者不一致时
        // （例如索引丢失但名册还在）先按离场彻底清理，再要求重新加入，
        // 绝不允许带着旧名册进入另一竞技场。
        final UUID playerId = player.uniqueId();
        final String indexed = this.playerArenas.get(playerId);
        final Optional<ArenaRuntime> rosterOwner =
                this.arenaContaining(playerId);
        if (indexed != null || rosterOwner.isPresent()) {
            if (indexed == null || rosterOwner.isEmpty()
                    || !rosterOwner.get().name().equals(indexed)) {
                this.plugin.logger().warn(
                        "Player {} tried to join '{}' with inconsistent arena"
                                + " ownership (index={}, roster={});"
                                + " cleaning up first",
                        playerId, arenaName, indexed,
                        rosterOwner.map(ArenaRuntime::name).orElse("<none>"));
                this.detachFromArena(playerId);
                return Optional.of("检测到残留的竞技场记录，已清理，请重新加入。");
            }
            return Optional.of("你已在竞技场中。");
        }
        if (this.isSpectating(playerId)) {
            return Optional.of("你正在旁观竞技场，请先执行 /cs leave。");
        }
        if (this.setupPlayers.containsKey(player.uniqueId())) {
            // 设置模式与对局互斥：否则 /cs save 会把玩家从对局里拽出来。
            return Optional.of("请先完成或退出竞技场设置（/cs save）。");
        }
        if (arena.status() == ArenaStatus.RESTORING) {
            return Optional.of("竞技场地图正在还原，请稍后。");
        }
        if (arena.status() == ArenaStatus.RESTORE_FAILED) {
            return Optional.of("竞技场地图还原失败。");
        }
        if (arena.status() != ArenaStatus.AVAILABLE
                || arena.phase() != GamePhase.LOBBY) {
            return Optional.of("该竞技场当前不可加入。");
        }
        if (arena.players().size() >= arena.config().rule().maxPlayer()) {
            return Optional.of("竞技场已满。");
        }
        arena.config().validatePlayable();
        final int money = this.configs.main().economy().startMoney();
        arena.players().put(player.uniqueId(),
                new PlayerMatchState(player.uniqueId(), money));
        this.playerArenas.put(player.uniqueId(), arena.name());
        this.shops.closeFor(player.uniqueId());
        this.inventories.clear(player);
        this.setGameMode(player, "adventure");
        this.inventories.giveTeamSelector(player, null);
        final LocationPoint lobby = arena.config().place().lobby();
        this.navigate(player, arena, lobby);
        if (arena.players().size() >= arena.config().rule().minPlayer()) {
            if (arena.countdown() <= 0) {
                arena.countdown(this.configs.main().time().lobbyWaitingTime());
            }
        } else {
            arena.countdown(this.configs.main().time().lobbyWaitingTime());
        }
        this.broadcast(arena, player.name() + " 加入了竞技场", NamedTextColor.YELLOW);
        return Optional.empty();
    }

    public boolean spectatorEnabled() {
        return this.configs.main().spectator().enable();
    }

    public boolean spectatorGuiEnabled() {
        return this.configs.main().spectator().enable()
                && this.configs.main().spectator().guiEnable();
    }

    public boolean isSpectating(final UUID playerId) {
        if (this.spectatorArenas.containsKey(playerId)) {
            return true;
        }
        for (final ArenaRuntime arena : this.arenas.values()) {
            if (arena.spectators().contains(playerId)) {
                return true;
            }
        }
        return false;
    }

    public Optional<ArenaRuntime> spectatingArenaFor(final UUID playerId) {
        final String name = this.spectatorArenas.get(playerId);
        if (name != null) {
            final ArenaRuntime arena = this.arenas.get(name);
            if (arena != null && arena.spectators().contains(playerId)) {
                return Optional.of(arena);
            }
        }
        for (final ArenaRuntime arena : this.arenas.values()) {
            if (arena.spectators().contains(playerId)) {
                return Optional.of(arena);
            }
        }
        return Optional.empty();
    }

    public Optional<String> spectate(final ServerPlayer player, final String arenaName) {
        if (!this.spectatorEnabled()) {
            return Optional.of("旁观功能未启用。");
        }
        final ArenaRuntime arena = this.arenas.get(arenaName);
        if (arena == null) {
            return Optional.of("竞技场不存在。");
        }
        final UUID playerId = player.uniqueId();
        if (this.playerArenas.containsKey(playerId)
                || this.arenaContaining(playerId).isPresent()) {
            return Optional.of("你已在竞技场对局中，无法旁观。");
        }
        if (this.setupPlayers.containsKey(playerId)) {
            return Optional.of("请先完成或退出竞技场设置（/cs save）。");
        }
        final Optional<ArenaRuntime> currentSpectating = this.spectatingArenaFor(playerId);
        if (currentSpectating.isPresent()) {
            if (currentSpectating.get() == arena) {
                return Optional.of("你已在旁观该竞技场。");
            }
            return Optional.of("你正在旁观其他竞技场，请先执行 /cs leave。");
        }
        if (arena.status() == ArenaStatus.RESTORING) {
            return Optional.of("竞技场地图正在还原，请稍后。");
        }
        if (arena.status() == ArenaStatus.RESTORE_FAILED) {
            return Optional.of("竞技场地图还原失败。");
        }
        if (!arena.config().map().enabled() || arena.status() == ArenaStatus.DISABLED) {
            return Optional.of("该竞技场未启用。");
        }
        if (!arena.isPlaying() && arena.phase() != GamePhase.FINAL) {
            return Optional.of("该竞技场尚未开始游戏，请直接加入。");
        }
        final LocationPoint anchor = this.spectatorAnchor(arena);
        if (anchor == null) {
            return Optional.of("该竞技场未配置可用的旁观落点。");
        }
        arena.spectators().add(playerId);
        this.spectatorArenas.put(playerId, arena.name());
        this.shops.closeFor(playerId);
        this.inventories.clear(player);
        this.setGameMode(player, "spectator");
        this.navigate(player, arena, anchor);
        this.onServer(() -> this.ensureSpectatorMode(playerId, arena, 0));
        this.scoreboards.update(player, arena, this.configs.main());
        player.sendMessage(Component.text(
                "已进入竞技场 " + arena.config().map().displayName()
                        + " 的旁观模式，使用 /cs leave 退出。",
                NamedTextColor.AQUA));
        return Optional.empty();
    }

    private LocationPoint spectatorAnchor(final ArenaRuntime arena) {
        if (!arena.config().place().ctSpawns().isEmpty()) {
            return arena.config().place().ctSpawns().get(0);
        }
        if (!arena.config().place().tSpawns().isEmpty()) {
            return arena.config().place().tSpawns().get(0);
        }
        return arena.config().place().lobby();
    }

    private void ensureSpectatorMode(final UUID playerId, final ArenaRuntime arena,
            final int attempt) {
        if (!arena.spectators().contains(playerId)) {
            return;
        }
        final ServerPlayer player = Sponge.server().player(playerId).orElse(null);
        if (player == null) {
            return;
        }
        final boolean alreadySpectator = player.gameMode().get().equals(GameModes.SPECTATOR.get());
        if (!alreadySpectator) {
            this.setGameMode(player, "spectator");
            if (attempt + 1 < MODE_CHECK_ATTEMPTS) {
                Sponge.server().scheduler().submit(Task.builder()
                        .plugin(this.plugin)
                        .delay(Ticks.of(2))
                        .execute(() -> this.ensureSpectatorMode(playerId, arena, attempt + 1))
                        .build());
            }
        }
    }

    private boolean detachSpectator(final UUID playerId) {
        boolean removed = this.spectatorArenas.remove(playerId) != null;
        for (final ArenaRuntime candidate : this.arenas.values()) {
            if (candidate.removeSpectator(playerId)) {
                removed = true;
            }
        }
        return removed;
    }

    public Optional<String> leave(final ServerPlayer player, final boolean disconnected) {
        final UUID playerId = player.uniqueId();
        if (this.detachSpectator(playerId)) {
            this.inventories.clear(player);
            this.scoreboards.clear(player);
            this.shops.closeFor(playerId);
            this.setGameMode(player, this.worldDefaultGameMode());
            player.offer(Keys.DISPLAY_NAME, Component.text(player.name()));
            if (!disconnected && player.isOnline()) {
                this.maps.teleportOut(player).exceptionally(error -> {
                    this.plugin.logger().warn("Could not send spectator {} out of arena: {}",
                            player.name(), rootMessage(error));
                    return null;
                });
                player.sendMessage(Component.text("已退出旁观模式。", NamedTextColor.YELLOW));
            }
            return Optional.empty();
        }
        final boolean inArena = this.playerArenas.containsKey(playerId)
                || this.arenaContaining(playerId).isPresent();
        if (!inArena) {
            this.playerArenas.remove(playerId);
            this.setupPlayers.remove(playerId);
            this.scoreboards.clear(player);
            return Optional.of("你不在竞技场中。");
        }
        this.detachFromArena(playerId);
        this.inventories.clear(player);
        this.scoreboards.clear(player);
        this.shops.closeFor(player.uniqueId());
        this.setGameMode(player, this.worldDefaultGameMode());
        player.offer(Keys.DISPLAY_NAME, Component.text(player.name()));
        if (!disconnected && player.isOnline()) {
            this.maps.teleportOut(player).exceptionally(error -> {
                this.plugin.logger().warn("Could not send {} out of arena: {}",
                        player.name(), rootMessage(error));
                return null;
            });
        }
        return Optional.empty();
    }

    /**
     * 玩家直接断线：语义等同 {@code /cs leave}。Sponge 的断线事件可能在
     * 异步线程触发，也可能在玩家被移出在线列表之后才到，因此统一调度回主
     * 线程并按 UUID 处理，不依赖在线实体是否存在。
     */
    public void disconnect(final UUID playerId) {
        if (playerId == null || !Sponge.isServerAvailable()) {
            return;
        }
        if (Sponge.server().onMainThread()) {
            this.handleDisconnect(playerId);
            return;
        }
        try {
            this.onServer(() -> this.handleDisconnect(playerId));
        } catch (final RuntimeException error) {
            // 服务器正在关闭时调度器可能拒绝任务；此时玩家数据随关服保存，
            // 下次登录仍会走 rejoinSpawn/handleRejoin 的兜底重置。
            this.plugin.logger().debug(
                    "Could not schedule disconnect cleanup for {}: {}",
                    playerId, rootMessage(error));
        }
    }

    private void handleDisconnect(final UUID playerId) {
        final boolean wasSpectating = this.detachSpectator(playerId);
        final ArenaRuntime arena = this.detachFromArena(playerId);
        if (arena == null && !wasSpectating) {
            // 从未加入对局或旁观的玩家断线：不动其背包与位置。
            return;
        }
        // 断线时背包清理可能因实体已移除/数据已保存而失效，标记下来在
        // 重新加入时再做一次完整重置。
        this.rejoinResets.add(playerId);
        final ServerPlayer online = Sponge.server().player(playerId).orElse(null);
        if (online == null) {
            return;
        }
        this.inventories.clear(online);
        this.scoreboards.clear(online);
        this.shops.closeFor(playerId);
        this.setGameMode(online, this.worldDefaultGameMode());
        online.offer(Keys.DISPLAY_NAME, Component.text(online.name()));
        online.offer(Keys.POTION_EFFECTS, List.of());
    }

    /**
     * 把玩家移出对局并触发与 {@code /cs leave} 相同的收尾判定：
     * C4 转移、单队全退判负、淘汰、空场还原、人数不足结束。
     *
     * @return 玩家此前所在的竞技场；不在对局中时返回 {@code null}
     */
    private ArenaRuntime detachFromArena(final UUID playerId) {
        // 先收集所有仍登记该玩家的竞技场：权威索引可能丢失，名册也可能
        // 同时出现在两个竞技场（双归属），必须一次清理干净。
        final List<ArenaRuntime> rosterOwners = new ArrayList<>();
        for (final ArenaRuntime candidate : this.arenas.values()) {
            if (candidate.player(playerId) != null) {
                rosterOwners.add(candidate);
            }
        }
        final String indexedName = this.playerArenas.get(playerId);
        final ArenaRuntime indexedArena =
                indexedName == null ? null : this.arenas.get(indexedName);
        if (rosterOwners.size() > 1) {
            this.plugin.logger().warn(
                    "Player {} was present in {} arena rosters ({}); cleaning"
                            + " every entry before detaching",
                    playerId, rosterOwners.size(),
                    rosterOwners.stream().map(ArenaRuntime::name).toList());
        }
        // 索引指向的竞技场只有在名册里确实有该玩家时才算主场；否则以名册
        // 实际所在的竞技场为准，避免把正在进行的另一场对局漏掉。
        final ArenaRuntime arena = indexedArena != null
                && indexedArena.player(playerId) != null
                ? indexedArena
                : rosterOwners.stream().findFirst().orElse(indexedArena);
        if (arena == null) {
            this.playerArenas.remove(playerId);
            return null;
        }
        // 名册清理前先取出状态：releasePlayer 会把它移除。
        final PlayerMatchState state = arena.player(playerId);
        final boolean carried = arena.carrier().filter(playerId::equals).isPresent();
        if (state != null) {
            state.connected(false);
            state.alive(false);
        }
        if (arena.analyzer() != null && arena.phase() != GamePhase.LOBBY) {
            arena.analyzer().recordPlayerLeave(playerId);
        }
        for (final ArenaRuntime owner : rosterOwners) {
            if (owner == arena) {
                continue;
            }
            owner.removePlayer(playerId);
            this.plugin.logger().warn(
                    "Removed ghost roster entry for player {} from arena '{}'"
                            + " (roster {}); authoritative arena is '{}'",
                    playerId, owner.name(), owner.players().size(),
                    arena.name());
        }
        // 原子释放：主场名册 + 权威索引成对移除，离线玩家同样生效。
        this.releasePlayer(playerId, arena);
        // 离场是整体退出：索引若还指向别的竞技场（幽灵索引）也必须清掉。
        if (this.playerArenas.containsKey(playerId)) {
            this.releasePlayer(playerId, null);
        }
        if (carried) {
            arena.c4Carrier(null);
            this.removeCarrierItems(arena);
            if (arena.c4() == null) {
                // 提前离场也要把 C4 交给留下的 T，否则本回合没有炸弹。
                this.assignC4(arena);
            }
        }
        if (arena.phase() == GamePhase.LOBBY
                && arena.players().size() < arena.config().rule().minPlayer()) {
            arena.countdown(this.configs.main().time().lobbyWaitingTime());
        }
        this.checkTeamForfeit(arena);
        if (!this.hasConnectedPlayers(arena)) {
            this.endEmptyArena(arena);
        } else {
            this.evaluateElimination(arena);
            this.abortIfUnderstaffed(arena);
        }
        return arena;
    }

    /**
     * 断线事件在 Sponge 中可能异步或丢失：每个 tick 核对一次对局名单，
     * 已不在线的玩家按断线处理，避免回合/比赛继续带着“幽灵玩家”。
     */
    private void detectMissingPlayers() {
        for (final ArenaRuntime arena : List.copyOf(this.arenas.values())) {
            for (final UUID playerId : List.copyOf(arena.players().keySet())) {
                final PlayerMatchState state = arena.player(playerId);
                if (state == null || !state.connected()) {
                    continue;
                }
                if (Sponge.server().player(playerId).isEmpty()) {
                    this.plugin.logger().info(
                            "Arena player {} is offline without a disconnect event;"
                                    + " treating as left", playerId);
                    this.handleDisconnect(playerId);
                }
            }
        }
    }

    private Optional<ArenaRuntime> arenaContaining(final UUID playerId) {
        for (final ArenaRuntime arena : this.arenas.values()) {
            if (arena.player(playerId) != null) {
                return Optional.of(arena);
            }
        }
        return Optional.empty();
    }

    /** 对局中人数已低于 min-player：不能无限继续，结束并还原竞技场。 */
    private void abortIfUnderstaffed(final ArenaRuntime arena) {
        if (arena.phase() != GamePhase.PREPARE && arena.phase() != GamePhase.LIVE
                && arena.phase() != GamePhase.CHECK) {
            return;
        }
        if (arena.finalWinner() != null) {
            // 单队全退已判定最终胜负，不要覆盖既定结果。
            return;
        }
        if (this.connectedPlayerCount(arena) >= arena.config().rule().minPlayer()) {
            return;
        }
        this.broadcast(arena, "剩余玩家少于最小人数，对局结束，竞技场即将还原。",
                NamedTextColor.YELLOW);
        this.closeArena(arena);
    }

    private int connectedPlayerCount(final ArenaRuntime arena) {
        return (int) arena.players().values().stream()
                .filter(PlayerMatchState::connected)
                .filter(state -> Sponge.server().player(state.playerId()).isPresent())
                .count();
    }

    /**
     * 重新登录时把登录落点直接改为主世界出生点，避免先落进竞技场世界。
     * 除内存里的断线 / 对局名单外，也检查玩家上次所在的存档位置：
     * 服务端重启会清空内存状态，但存档点仍在竞技场世界。
     *
     * @param fromLocation 玩家上次退出时所在的位置
     * @return 需要重置时返回主世界出生点
     */
    public Optional<ServerLocation> rejoinSpawn(final UUID playerId,
            final ServerLocation fromLocation) {
        if (this.setupPlayers.containsKey(playerId)) {
            return Optional.empty();
        }
        if (!this.needsRejoinReset(playerId)
                && !this.inArenaWorld(fromLocation.world())) {
            return Optional.empty();
        }
        this.rejoinResets.add(playerId);
        return this.overworldSpawn();
    }

    private boolean needsRejoinReset(final UUID playerId) {
        return this.rejoinResets.contains(playerId)
                || this.playerArenas.containsKey(playerId)
                || this.arenaContaining(playerId).isPresent();
    }

    /**
     * 重新加入服务器时的重置：清空全部背包（竞技场套件/商店物品/C4 都带
     * 插件标记）、恢复生存模式、移除计分板/队伍/Tab 隐藏，送回主世界出生点。
     * 断线时已从竞技场名单移除，因此不会被自动拉回对局。
     */
    public void handleRejoin(final ServerPlayer player) {
        final UUID playerId = player.uniqueId();
        final boolean flagged = this.rejoinResets.remove(playerId);
        if (this.setupPlayers.containsKey(playerId)) {
            // 竞技场设置是管理员主动进入的模式，不是对局残留。
            return;
        }
        if (!flagged && !this.hasStaleArenaState(player)) {
            return;
        }
        // 断线事件缺失时补做一次离场判定（含弃权/淘汰/空场还原）。
        this.detachFromArena(playerId);
        this.shops.closeFor(playerId);
        this.inventories.clear(player);
        this.scoreboards.clear(player);
        player.offer(Keys.DISPLAY_NAME, Component.text(player.name()));
        player.offer(Keys.POTION_EFFECTS, List.of());
        player.offer(Keys.HEALTH, player.maxHealth().get());
        player.offer(Keys.FOOD_LEVEL, 20);
        this.setGameMode(player, this.worldDefaultGameMode());
        this.ensureOverworldSpawn(playerId);
        this.plugin.logger().info(
                "Player {} rejoined with leftover arena state; reset to overworld spawn",
                player.name());
    }

    private boolean hasStaleArenaState(final ServerPlayer player) {
        final UUID playerId = player.uniqueId();
        return this.playerArenas.containsKey(playerId)
                || this.arenaContaining(playerId).isPresent()
                || this.inArenaWorld(player)
                || this.hasArenaItems(player);
    }

    private boolean inArenaWorld(final ServerPlayer player) {
        return this.inArenaWorld(player.world());
    }

    private boolean inArenaWorld(final ServerWorld world) {
        final ResourceKey key = world.key();
        for (final ArenaRuntime arena : this.arenas.values()) {
            if (this.arenaWorld(arena)
                    .map(value -> value.key().equals(key)).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasArenaItems(final ServerPlayer player) {
        for (final Slot slot : player.inventory().slots()) {
            final ItemStack stack = slot.peek();
            if (!stack.isEmpty() && this.items.marker(stack).isPresent()) {
                return true;
            }
        }
        return false;
    }

    private Optional<ServerLocation> overworldSpawn() {
        return Sponge.server().worldManager()
                .world(ResourceKey.minecraft("overworld"))
                .map(world -> ServerLocation.of(world,
                        world.properties().spawnPosition().toDouble()));
    }

    /**
     * 重新加入的玩家必须回到主世界出生点：跨世界沿用 MultiWorldPlatform，
     * 同世界直接校正坐标，避开其“同世界传送返回 false”的判定。
     */
    private void ensureOverworldSpawn(final UUID playerId) {
        this.onServer(() -> {
            final ServerPlayer player = Sponge.server().player(playerId).orElse(null);
            if (player == null) {
                return;
            }
            final ServerLocation target = this.overworldSpawn().orElse(null);
            if (target == null) {
                return;
            }
            if (!player.world().key().equals(target.world().key())) {
                this.maps.teleportOut(player).exceptionally(error -> {
                    this.plugin.logger().warn(
                            "Could not return {} to the overworld: {}",
                            player.name(), rootMessage(error));
                    return null;
                });
                return;
            }
            if (player.position().distanceSquared(target.position()) > 4.0) {
                player.setLocation(target);
            }
        });
    }

    public Optional<String> forceStart(final ServerPlayer player) {
        final String name = this.playerArenas.get(player.uniqueId());
        if (name == null) {
            return Optional.of("你不在等待中的竞技场。");
        }
        return this.forceStart(name);
    }

    public Optional<String> forceStart(final String arenaName) {
        if (arenaName == null || arenaName.isBlank()) {
            return Optional.of("请指定竞技场名称。");
        }
        final ArenaRuntime arena = this.arenas.get(arenaName);
        if (arena == null) {
            return Optional.of("竞技场不存在: " + arenaName);
        }
        if (arena.phase() != GamePhase.LOBBY) {
            return Optional.of("竞技场 '" + arenaName + "' 当前不在等待阶段。");
        }
        if (arena.players().size() < arena.config().rule().minPlayer()) {
            return Optional.of("玩家人数不足。");
        }
        arena.status(ArenaStatus.IN_GAME);
        this.startMatch(arena);
        return Optional.empty();
    }

    public Optional<String> openShop(final ServerPlayer player) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null) {
            return Optional.of("你不在竞技场中。");
        }
        return this.shops.open(player, arena, new ShopMenuService.PurchaseGate() {
            @Override
            public Optional<String> check(final ServerPlayer target,
                    final ArenaRuntime targetArena) {
                return GameManager.this.canShop(target, targetArena);
            }

            @Override
            public ArenaRuntime arena(final String name) {
                return GameManager.this.arenas.get(name);
            }
        });
    }

    public ShopMenuService shopMenus() {
        return this.shops;
    }

    public Optional<ArenaRuntime> arenaFor(final ServerPlayer player) {
        final String name = this.playerArenas.get(player.uniqueId());
        return Optional.ofNullable(name == null ? null : this.arenas.get(name));
    }

    public Optional<ArenaRuntime> arena(final String name) {
        return Optional.ofNullable(this.arenas.get(name));
    }

    public Map<String, ArenaRuntime> arenas() {
        return Collections.unmodifiableMap(this.arenas);
    }

    public boolean isSetup(final ServerPlayer player) {
        return this.setupPlayers.containsKey(player.uniqueId());
    }

    public boolean inventoryLocked(final ServerPlayer player) {
        return this.playerArenas.containsKey(player.uniqueId());
    }

    public void setupPlayer(final ServerPlayer player, final String arenaName) {
        this.setupPlayers.put(player.uniqueId(), arenaName);
    }

    public Optional<String> setupArenaFor(final ServerPlayer player) {
        return Optional.ofNullable(this.setupPlayers.get(player.uniqueId()));
    }

    public void leaveSetup(final ServerPlayer player) {
        this.setupPlayers.remove(player.uniqueId());
    }

    public boolean handleMove(final ServerPlayer player) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null || arena.phase() != GamePhase.PREPARE
                || this.teleporting.contains(player.uniqueId())) {
            return false;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        // 准备阶段只冻结仍存活的玩家。阵亡旁观者必须能自由飞行，否则旁观
        // 移动会被取消；更重要的是 Sponge 的 setLocation 会先 fire
        // MoveEntityEvent，取消它会让传送直接返回 false（历史上的
        // “无法设置竞技场位置”）。
        return state == null || state.alive();
    }

    public Optional<String> canShop(final ServerPlayer player,
            final ArenaRuntime arena) {
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null) {
            return Optional.of("你不属于该竞技场。");
        }
        if (arena.phase() != GamePhase.PREPARE && arena.phase() != GamePhase.LIVE) {
            return Optional.of("购买时间已过！");
        }
        if (arena.shoppingRemaining() <= 0) {
            return Optional.of("购买时间已过！");
        }
        if (!this.inTeamSpawnZone(arena, state.team(), player)) {
            return Optional.of("你必须处于己方购买区。");
        }
        if (!state.alive()) {
            return Optional.of("阵亡玩家不能购买。");
        }
        return Optional.empty();
    }

    public boolean damageAllowed(final ServerPlayer victim,
            final ServerPlayer attacker, final boolean explosion) {
        final ArenaRuntime arena = this.arenaFor(victim).orElse(null);
        if (arena == null) {
            return true;
        }
        final PlayerMatchState victimState = arena.player(victim.uniqueId());
        if (victimState == null || !victimState.alive()) {
            return false;
        }
        if (arena.phase() == GamePhase.LOBBY
                || arena.phase() == GamePhase.PREPARE) {
            return false;
        }
        if (arena.phase() == GamePhase.FINAL) {
            // 终局只保留 C4 爆炸伤害，其它伤害（互伤/摔落/火焰）不再生效。
            return explosion;
        }
        if (attacker == null) {
            return true;
        }
        // 只有同一竞技场内的玩家才受回合规则约束；跨竞技场或已离开的
        // 攻击者不能伤害场内玩家。此前的实现误写成“攻击者必须是被害者
        // 本人”，导致 LIVE 阶段的玩家互伤被全部取消（见 INCIDENTS 审计）。
        if (arena != this.arenaFor(attacker).orElse(null)) {
            return false;
        }
        final PlayerMatchState attackerState = arena.player(attacker.uniqueId());
        if (attackerState == null) {
            return false;
        }
        if (attacker.uniqueId().equals(victim.uniqueId())) {
            // 自杀不按队友伤害处理，始终允许（奖励由死亡结算排除）。
            return true;
        }
        return attackerState.alive() && victimState.alive()
                && (this.configs.main().game().friendlyFire()
                || attackerState.team() != victimState.team());
    }

    public DamageResult handleDamage(final DamageInfo info) {
        final ServerPlayer victim = Sponge.server().player(info.victimId()).orElse(null);
        if (victim == null) {
            return DamageResult.ALLOW;
        }
        final ServerPlayer attacker = info.attackerId() == null ? null
                : Sponge.server().player(info.attackerId()).orElse(null);
        if (!this.damageAllowed(victim, attacker, info.explosion())) {
            return DamageResult.CANCEL;
        }
        final double effectiveDamage = Double.isNaN(info.finalDamage())
                ? info.baseDamage() : info.finalDamage();
        if (!Double.isNaN(effectiveDamage) && effectiveDamage > 0.0d) {
            this.recordDamage(victim, info, effectiveDamage);
        }
        return DamageResult.ALLOW;
    }

    public void recordDamage(final ServerPlayer victim, final DamageSource source) {
        final ServerPlayer attacker = source == null ? null : source.source()
                .filter(ServerPlayer.class::isInstance)
                .map(ServerPlayer.class::cast)
                .orElseGet(() -> source.indirectSource()
                        .filter(ServerPlayer.class::isInstance)
                        .map(ServerPlayer.class::cast)
                        .orElse(null));
        this.recordDamage(victim, attacker == null ? null : attacker.uniqueId());
    }

    public void recordDamage(final ServerPlayer victim, final UUID attackerId) {
        final ArenaRuntime arena = this.arenaFor(victim).orElse(null);
        if (arena == null) {
            return;
        }
        final PlayerMatchState state = arena.player(victim.uniqueId());
        if (state == null) {
            return;
        }
        state.lastDamager(attackerId);
    }

    private void recordDamage(final ServerPlayer victim, final DamageInfo info,
            final double effectiveDamage) {
        final ArenaRuntime arena = this.arenaFor(victim).orElse(null);
        if (arena == null) {
            return;
        }
        final PlayerMatchState state = arena.player(victim.uniqueId());
        if (state == null) {
            return;
        }
        state.lastDamager(info.attackerId());
        state.lastDamageInfo(info);
        final double currentHealth = victim.health().get();
        state.lastTrackedHealth(Math.max(0.0, currentHealth - effectiveDamage));
        if (arena.phase() == GamePhase.LIVE) {
            final String attackerName = info.attackerId() == null ? null
                    : Sponge.server().player(info.attackerId())
                            .map(ServerPlayer::name).orElse(null);
            arena.roundStats().recordDamage(
                    victim.uniqueId(), victim.name(),
                    info.attackerId(), attackerName,
                    effectiveDamage, System.currentTimeMillis());
        }
        final MatchAnalyzerRecorder recorder = arena.analyzer();
        if (recorder != null
                && (arena.phase() == GamePhase.LIVE || arena.phase() == GamePhase.CHECK)) {
            final ServerPlayer attacker = info.attackerId() == null ? null
                    : Sponge.server().player(info.attackerId()).orElse(null);
            final String cause = this.analyzerDamageCause(arena, info, attacker);
            final String damageText = formatAnalyzerDamage(effectiveDamage, info.hitZone());
            final double[] posBy = attacker != null ? playerPos(attacker) : null;
            recorder.recordDamage(
                    cause, info.attackerId(), victim.uniqueId(), damageText,
                    analyzerWeaponDescriptor(attacker, info, cause),
                    posBy, playerPos(victim));
        }
    }

    public void handleDeath(final DeathInfo info) {
        final ServerPlayer victim = Sponge.server().player(info.victimId()).orElse(null);
        if (victim == null) {
            return;
        }
        final ArenaRuntime arena = this.arenaFor(victim).orElse(null);
        if (arena == null) {
            return;
        }
        final PlayerMatchState state = arena.player(victim.uniqueId());
        if (state == null || !state.alive()) {
            return;
        }
        final ServerPlayer killer = this.killerFor(victim, state,
                info.killerId(), info.hasDamageSource());
        final DamageInfo fatalDamage = info.fatalDamage() != null
                ? info.fatalDamage() : state.lastDamageInfo();
        this.completeDeath(victim, arena, state, killer, fatalDamage);
    }

    public void handleDeath(final ServerPlayer victim, final DamageSource source) {
        final ArenaRuntime arena = this.arenaFor(victim).orElse(null);
        if (arena == null) {
            return;
        }
        final PlayerMatchState state = arena.player(victim.uniqueId());
        if (state == null || !state.alive()) {
            return;
        }
        final ServerPlayer killer = this.killerFor(victim, state, source);
        this.completeDeath(victim, arena, state, killer, state.lastDamageInfo());
    }

    private void completeDeath(final ServerPlayer victim, final ArenaRuntime arena,
            final PlayerMatchState state, final ServerPlayer killer,
            final DamageInfo fatalDamage) {
        final long nowMs = System.currentTimeMillis();
        final boolean victimHeldKnifeInCombat = arena.phase() == GamePhase.LIVE
                && victim.inventory().hotbar().selectedSlotIndex()
                        == InventoryType.KNIFE.defaultSlot()
                && arena.roundStats().inRecentCombat(victim.uniqueId(), nowMs);
        final boolean victimReloading = arena.extraActions()
                .reloadedRecently(victim.uniqueId(), nowMs, 2_000L);
        final boolean victimFlashed = arena.extraActions()
                .isPlayerFlashed(victim.uniqueId(), nowMs);
        this.inventories.removeShopItems(victim);
        state.alive(false);
        state.awaitingRespawn(true);
        state.deathLocation(this.deathPoint(victim, arena));
        if (arena.phase() == GamePhase.LIVE) {
            arena.roundStats().recordDeathTiming(victim.name(), nowMs);
            if (fatalDamage != null && fatalDamage.explosion() && arena.c4() != null) {
                arena.roundStats().recordC4ExplosionDeath();
            }
        }
        final ChatSettings.DeathMessageMode mode = this.configs.main().chat().deathMessages();
        if (arena.phase() == GamePhase.LIVE && killer != null
                && !killer.uniqueId().equals(victim.uniqueId())) {
            final PlayerMatchState killerState = arena.player(killer.uniqueId());
            if (killerState != null && killerState.team() != state.team()) {
                this.addMoney(killer, arena,
                        this.configs.main().economy().killReward());
                final int combo = killerState.recordKillCombo(nowMs);
                final double killerHealth = killer.health().get();
                final boolean knifeKill = killer.inventory().hotbar().selectedSlotIndex()
                        == InventoryType.KNIFE.defaultSlot();
                final boolean attackerFlashed = arena.extraActions()
                        .isPlayerFlashed(killer.uniqueId(), nowMs);
                final double distance = killer.world().equals(victim.world())
                        ? killer.position().distance(victim.position())
                        : Double.NaN;
                arena.roundStats().recordKill(
                        killer.uniqueId(), killer.name(), killerState.team(),
                        victim.uniqueId(), victim.name(),
                        fatalDamage != null && fatalDamage.isHeadshot(),
                        killerHealth, victimHeldKnifeInCombat, victimReloading);
                final boolean ace = arena.roundStats().isAceKill(
                        killer.uniqueId(), killerState.team());
                final DamageInfo enrichedFatal = this.enrichSmokeTags(
                        arena, killer, victim, fatalDamage, nowMs);
                final DeathMessageContext ctx = new DeathMessageContext(
                        killer.name(), killerState.team().color(),
                        victim.name(), state.team().color(),
                        enrichedFatal, combo,
                        false, false, knifeKill,
                        attackerFlashed, victimFlashed, victimReloading,
                        killerHealth, distance, ace);
                this.broadcastComponent(arena, this.deathMessages.format(mode, ctx));
            } else if (killerState != null && killerState.team() == state.team()) {
                arena.roundStats().recordTeamKill(killer.name(), victim.name());
                final DeathMessageContext ctx = new DeathMessageContext(
                        killer.name(), killerState.team().color(),
                        victim.name(), state.team().color(),
                        fatalDamage, 0,
                        true, false, false,
                        false, victimFlashed, victimReloading,
                        Double.NaN, Double.NaN, false);
                this.broadcastComponent(arena, this.deathMessages.format(mode, ctx));
            }
        } else {
            final boolean suicide = killer != null
                    && killer.uniqueId().equals(victim.uniqueId());
            final DeathMessageContext ctx = new DeathMessageContext(
                    null, null,
                    victim.name(), state.team().color(),
                    fatalDamage, 0,
                    false, suicide, false,
                    false, victimFlashed, victimReloading,
                    Double.NaN, Double.NaN, false);
            this.broadcastComponent(arena, this.deathMessages.format(mode, ctx));
        }
        final MatchAnalyzerRecorder killRecorder = arena.analyzer();
        if (killRecorder != null
                && (arena.phase() == GamePhase.LIVE || arena.phase() == GamePhase.CHECK)) {
            final String cause = this.analyzerDamageCause(arena, fatalDamage, killer);
            final UUID killerId = killer != null ? killer.uniqueId() : null;
            final boolean headshot = fatalDamage != null && fatalDamage.isHeadshot();
            killRecorder.recordKill(cause, killerId, victim.uniqueId(),
                    analyzerWeaponDescriptor(killer, fatalDamage, cause),
                    headshot, playerPos(victim));
        }
        if (arena.phase() == GamePhase.LIVE) {
            this.recordClutchIfApplicable(arena, GameTeam.CT);
            this.recordClutchIfApplicable(arena, GameTeam.T);
        }
        // 死亡当刻先用原版命令切旁观。延迟任务只持有 UUID：原版重生会重建
        // 玩家实体，旧实体已被移除，对旧实体做任何操作都会静默失败。
        final UUID victimId = victim.uniqueId();
        this.onServer(() -> this.ensureMode(victimId, arena, true, 0));
        this.evaluateElimination(arena);
    }

    private void recordClutchIfApplicable(final ArenaRuntime arena, final GameTeam team) {
        if (arena.aliveCount(team) != 1) {
            return;
        }
        final int enemiesAlive = arena.aliveCount(team.opposite());
        if (enemiesAlive < 2) {
            return;
        }
        for (final PlayerMatchState candidate : arena.teamPlayers(team)) {
            if (candidate.alive() && candidate.connected()) {
                Sponge.server().player(candidate.playerId()).ifPresent(survivor ->
                        arena.roundStats().recordPotentialClutch(
                                survivor.uniqueId(), survivor.name(), team, enemiesAlive));
                return;
            }
        }
    }

    public void handleExtraGameAction(final ExtraGameActionEvent event) {
        ArenaRuntime target = null;
        if (event.type() == ExtraGameActionType.ITEM_DISAPPEARED) {
            // 物品消失严格按物品所在维度匹配竞技场，避免玩家在其它维度触发串场。
            if (event.worldKey() != null) {
                for (final ArenaRuntime candidate : this.arenas.values()) {
                    if (event.worldKey().equals(candidate.config().map().dimension())) {
                        target = candidate;
                        break;
                    }
                }
            }
        } else {
            if (event.actorId() != null) {
                final String arenaName = this.playerArenas.get(event.actorId());
                if (arenaName != null) {
                    target = this.arenas.get(arenaName);
                }
            }
            if (target == null && event.worldKey() != null) {
                for (final ArenaRuntime candidate : this.arenas.values()) {
                    if (event.worldKey().equals(candidate.config().map().dimension())) {
                        target = candidate;
                        break;
                    }
                }
            }
        }
        if (target != null && (target.phase() == GamePhase.LIVE
                || target.phase() == GamePhase.PREPARE
                || target.phase() == GamePhase.CHECK)) {
            if (target.phase() == GamePhase.LIVE || target.phase() == GamePhase.PREPARE) {
                target.extraActions().record(event);
            }
            final MatchAnalyzerRecorder recorder = target.analyzer();
            if (recorder != null) {
                this.recordAnalyzerExtraAction(recorder, event);
            }
            if (target.phase() == GamePhase.LIVE) {
                if (event.type() == ExtraGameActionType.GUN_FIRED && event.actorId() != null) {
                    final String actorName = Sponge.server().player(event.actorId())
                            .map(ServerPlayer::name).orElse(null);
                    target.roundStats().recordShotFired(event.actorId(), actorName);
                } else if (event.type() == ExtraGameActionType.ITEM_DISAPPEARED
                        && target.c4() == null
                        && target.roundStats().c4DroppedOnGround()
                        && ("minecraft:quartz".equals(event.itemOrWeaponId())
                                || "minecraft:golden_apple".equals(event.itemOrWeaponId()))) {
                    target.roundStats().recordC4ManualVoid(event.timestampMs());
                } else if (event.type() == ExtraGameActionType.PLAYER_FLASHED
                        && event.actorId() != null && event.targetId() != null) {
                    final PlayerMatchState actorState = target.player(event.actorId());
                    final PlayerMatchState targetState = target.player(event.targetId());
                    if (actorState != null && targetState != null
                            && actorState.team() == targetState.team()) {
                        final String actorName = Sponge.server().player(event.actorId())
                                .map(ServerPlayer::name).orElse(null);
                        target.roundStats().recordTeamFlash(
                                event.actorId(), actorName,
                                event.targetId(), event.timestampMs());
                    }
                }
            }
        }
    }

    private DamageInfo enrichSmokeTags(final ArenaRuntime arena,
            final ServerPlayer killer, final ServerPlayer victim,
            final DamageInfo fatalDamage, final long nowMs) {
        final boolean killerInSmoke = arena.extraActions().isInActiveSmoke(
                killer.position().x(), killer.position().y(), killer.position().z(), nowMs);
        final boolean victimInSmoke = arena.extraActions().isInActiveSmoke(
                victim.position().x(), victim.position().y(), victim.position().z(), nowMs);
        if (!killerInSmoke && !victimInSmoke) {
            return fatalDamage;
        }
        final DamageInfo.Builder builder = fatalDamage != null
                ? DamageInfo.builder(fatalDamage.providerId(), fatalDamage.victimId())
                        .attackerId(fatalDamage.attackerId())
                        .damageTypeId(fatalDamage.damageTypeId())
                        .explosion(fatalDamage.explosion())
                        .baseDamage(fatalDamage.baseDamage())
                        .finalDamage(fatalDamage.finalDamage())
                        .hitZone(fatalDamage.hitZone())
                        .zoneMultiplier(fatalDamage.zoneMultiplier())
                        .weaponId(fatalDamage.weaponId())
                : DamageInfo.builder("cubedstrike", victim.uniqueId())
                        .attackerId(killer.uniqueId());
        if (fatalDamage != null) {
            fatalDamage.multipliers().forEach(builder::multiplier);
            fatalDamage.tags().forEach(builder::tag);
        }
        if (killerInSmoke) {
            builder.tag(DeathMessageContext.TAG_ATTACKER_IN_SMOKE);
        }
        if (victimInSmoke) {
            builder.tag(DeathMessageContext.TAG_VICTIM_IN_SMOKE);
        }
        return builder.build();
    }

    public CombatActionResult handleCombatAction(final CombatActionContext context) {
        final ServerPlayer player = Sponge.server().player(context.playerId()).orElse(null);
        if (player == null || player.gameMode().get().equals(GameModes.CREATIVE.get())) {
            return CombatActionResult.ALLOW;
        }
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null) {
            return CombatActionResult.ALLOW;
        }
        if (context.actionType() == CombatActionType.USE_ITEM
                && context.nativeItemStack() instanceof ItemStack stack) {
            return this.interactItem(player, stack)
                    ? CombatActionResult.CANCEL
                    : CombatActionResult.ALLOW;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null || !state.alive()) {
            return CombatActionResult.CANCEL;
        }
        return arena.phase() == GamePhase.LIVE || arena.phase() == GamePhase.CHECK
                ? CombatActionResult.ALLOW
                : CombatActionResult.CANCEL;
    }

    public boolean interactItem(final ServerPlayer player, final ItemStack stack) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null) {
            return false;
        }
        final Optional<ItemMarker> marker = this.items.marker(stack);
        if (arena.phase() == GamePhase.LOBBY) {
            if (marker.filter(value -> value == ItemMarker.TEAM_SELECTOR).isPresent()) {
                this.cycleTeamPreference(arena, player);
            }
            return true;
        }
        if (marker.isEmpty()) {
            return arena.phase() == GamePhase.PREPARE;
        }
        if (marker.get() == ItemMarker.SHOP) {
            this.openShop(player).ifPresent(message ->
                    player.sendMessage(Component.text(message, NamedTextColor.RED)));
            return true;
        }
        if (marker.get() == ItemMarker.C4) {
            // Let a golden apple finish its normal use duration in a live
            // round; the Finish listener handles the plant and suppresses the
            // golden-apple healing effect.
            return arena.phase() != GamePhase.LIVE;
        }
        return arena.phase() == GamePhase.PREPARE;
    }

    public void startItemUse(final ServerPlayer player, final ItemStack stack) {
        if (this.items.marker(stack).filter(marker -> marker == ItemMarker.C4).isEmpty()) {
            return;
        }
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null || arena.phase() != GamePhase.LIVE || arena.c4() != null) {
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null || state.team() != GameTeam.T || !state.alive()
                || !this.inPlantZone(arena, player)) {
            return;
        }
        state.fusingC4(true);
        if (arena.analyzer() != null) {
            arena.analyzer().recordStartFuse(player.uniqueId(), playerPos(player));
        }
    }

    public void interruptItemUse(final ServerPlayer player, final ItemStack stack) {
        if (this.items.marker(stack).filter(marker -> marker == ItemMarker.C4).isEmpty()) {
            return;
        }
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null) {
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null || !state.fusingC4()) {
            return;
        }
        state.fusingC4(false);
        if (arena.analyzer() != null && arena.c4() == null) {
            arena.analyzer().recordFuseInterrupted(player.uniqueId(), playerPos(player));
        }
    }

    public void startDefuse(final ServerPlayer player, final ServerLocation location) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null || arena.phase() != GamePhase.LIVE || arena.c4() == null) {
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null || state.team() != GameTeam.CT || !state.alive()) {
            return;
        }
        if (arena.analyzer() != null) {
            arena.analyzer().recordStartDefuse(player.uniqueId(), new double[] {
                    location.x(), location.y(), location.z() });
        }
    }

    /**
     * Completes a C4 interaction after the item-use duration has elapsed.
     *
     * @return whether the vanilla item effect must be suppressed
     */
    public boolean finishItemUse(final ServerPlayer player, final ItemStack stack) {
        if (this.items.marker(stack).filter(marker -> marker == ItemMarker.C4).isEmpty()) {
            return false;
        }
        this.tryPlant(player);
        return true;
    }

    public Optional<InventoryType> inventoryType(final ItemStack stack) {
        final Optional<ItemMarker> marker = this.items.marker(stack);
        if (marker.isPresent()) {
            return marker.get().inventoryType();
        }
        for (final KitItem kit : this.configs.main().tKit()) {
            if (this.sameItem(stack, kit.gotItem())) {
                return Optional.of(kit.inventoryType());
            }
        }
        for (final KitItem kit : this.configs.main().ctKit()) {
            if (this.sameItem(stack, kit.gotItem())) {
                return Optional.of(kit.inventoryType());
            }
        }
        for (final org.cubedstrike.config.ShopDefinition shop :
                this.configs.shops().values()) {
            for (final org.cubedstrike.config.ShopEntry item : shop.items()) {
                if (this.sameItem(stack, item.gotItem())) {
                    return Optional.of(item.inventoryType());
                }
            }
        }
        return Optional.empty();
    }

    public InventoryService.PickupResult pickup(final ServerPlayer player,
            final ItemStack stack) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null || arena.phase() == GamePhase.LOBBY) {
            return new InventoryService.PickupResult(0, stack.quantity());
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null) {
            return new InventoryService.PickupResult(0, stack.quantity());
        }
        final Optional<ItemMarker> marker = this.items.marker(stack);
        if (marker.filter(value -> value == ItemMarker.SHOP
                || value == ItemMarker.TEAM_SELECTOR).isPresent()) {
            return new InventoryService.PickupResult(0, stack.quantity());
        }
        if (marker.filter(value -> value == ItemMarker.C4).isPresent()
                && state.team() != GameTeam.T) {
            return new InventoryService.PickupResult(0, stack.quantity());
        }
        if (marker.filter(value -> value == ItemMarker.DEFUSER).isPresent()
                && state.team() != GameTeam.CT) {
            return new InventoryService.PickupResult(0, stack.quantity());
        }
        final InventoryType type = marker.flatMap(ItemMarker::inventoryType)
                .orElseGet(() -> this.inventoryType(stack).orElse(null));
        if (type == null) {
            return new InventoryService.PickupResult(0, stack.quantity());
        }
        final InventoryService.PickupResult result =
                this.inventories.pickup(player, stack, type);
        if (result.placed() > 0) {
            if (marker.filter(value -> value == ItemMarker.C4).isPresent()) {
                arena.c4Carrier(player.uniqueId());
                arena.roundStats().recordC4PickedUp();
            }
            if (arena.analyzer() != null) {
                final MatchAnalyzerRecorder.ItemDescriptor desc = describeItemStack(stack);
                if (desc != null) {
                    arena.analyzer().recordPickup(player.uniqueId(), result.placed(), desc);
                }
            }
        }
        return result;
    }

    public void recordPlayerDrop(final ServerPlayer player, final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null
                || arena.phase() == GamePhase.LOBBY
                || arena.phase() == GamePhase.FINAL) {
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null || !state.alive()) {
            return;
        }
        if (this.items.marker(stack).filter(value -> value == ItemMarker.C4).isPresent()) {
            arena.roundStats().recordC4Dropped(player.name(), System.currentTimeMillis());
        }
        if (arena.analyzer() != null) {
            final MatchAnalyzerRecorder.ItemDescriptor desc = describeItemStack(stack);
            if (desc != null) {
                arena.analyzer().recordDrop(player.uniqueId(), stack.quantity(), desc);
            }
        }
    }

    public boolean allowDrop(final ServerPlayer player, final ItemStack stack) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null) {
            return true;
        }
        if (arena.phase() == GamePhase.LOBBY) {
            return false;
        }
        if (this.items.marker(stack).filter(value -> value == ItemMarker.SHOP
                || value == ItemMarker.TEAM_SELECTOR)
                .isPresent()) {
            return false;
        }
        if (this.items.marker(stack).filter(value -> value == ItemMarker.C4)
                .isPresent()) {
            arena.c4Carrier(null);
        }
        return true;
    }

    public void tickHunger(final ServerPlayer player) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena != null && !arena.config().rule().naturalHunger()) {
            player.offer(Keys.FOOD_LEVEL, player.maxFoodLevel().get());
        }
    }

    public void defuse(final ServerPlayer player) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null || arena.c4() == null || arena.phase() != GamePhase.LIVE) {
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null || state.team() != GameTeam.CT || !state.alive()) {
            return;
        }
        arena.roundStats().recordDefuse(player.uniqueId(), player.name(),
                arena.countdown());
        final C4State defusedC4 = arena.c4();
        if (arena.analyzer() != null && defusedC4 != null) {
            final Vector3i pos = defusedC4.blockPosition();
            arena.analyzer().recordDefused(player.uniqueId(),
                    new double[] { pos.x(), pos.y(), pos.z() });
        }
        this.clearC4Block(arena);
        this.addMoney(player, arena,
                this.configs.main().economy().plantDefuseBonus());
        this.broadcast(arena, "C4 已被拆除！", NamedTextColor.BLUE);
        this.endRound(arena, GameTeam.CT, RoundEndReason.C4_DEFUSED);
    }

    public boolean blockIsC4(final ServerPlayer player,
            final ServerLocation location) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null || arena.c4() == null) {
            return false;
        }
        final C4State c4 = arena.c4();
        return c4.world().equals(location.world().key())
                && c4.blockPosition().equals(location.blockPosition());
    }

    /**
     * Clears the planted-C4 record when the obsidian is broken by a non-player
     * source (modded gun, explosion, piston), so the timer cannot later explode
     * an empty block.
     */
    public void c4BlockRemoved(final ServerLocation location) {
        for (final ArenaRuntime arena : this.arenas.values()) {
            final C4State c4 = arena.c4();
            if (c4 == null
                    || !c4.world().equals(location.world().key())
                    || !c4.blockPosition().equals(location.blockPosition())) {
                continue;
            }
            arena.c4(null);
            this.broadcast(arena, "C4 方块被破坏，计时停止。", NamedTextColor.RED);
        }
    }

    public boolean chatAllowed(final ServerPlayer player) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        return arena == null || arena.phase() == GamePhase.LOBBY
                || Optional.ofNullable(arena.player(player.uniqueId()))
                        .map(PlayerMatchState::alive).orElse(false);
    }

    public boolean sameTeamChat(final ServerPlayer sender,
            final ServerPlayer receiver) {
        final ArenaRuntime arena = this.arenaFor(sender).orElse(null);
        if (arena == null || arena != this.arenaFor(receiver).orElse(null)) {
            return false;
        }
        if (arena.phase() == GamePhase.LOBBY) {
            return true;
        }
        final PlayerMatchState senderState = arena.player(sender.uniqueId());
        final PlayerMatchState receiverState = arena.player(receiver.uniqueId());
        return senderState != null && receiverState != null
                && senderState.alive() && receiverState.alive()
                && senderState.team() == receiverState.team();
    }

    public boolean spectatorChatVisible(final ServerPlayer sender,
            final ServerPlayer receiver) {
        final ArenaRuntime arena = this.spectatingArenaFor(sender.uniqueId()).orElse(null);
        if (arena == null) {
            return false;
        }
        final UUID receiverId = receiver.uniqueId();
        if (arena.spectators().contains(receiverId)) {
            return true;
        }
        final PlayerMatchState receiverState = arena.player(receiverId);
        return receiverState != null && !receiverState.alive();
    }

    public Optional<String> shout(final ServerPlayer player, final String message) {
        if (this.isSpectating(player.uniqueId())) {
            return Optional.of("旁观模式下不能使用 /shout。");
        }
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null) {
            return Optional.of("你不在竞技场中。");
        }
        if (!this.chatAllowed(player)) {
            return Optional.of("阵亡后不能发言，下一回合重生后恢复。");
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        final Component senderName = (state == null || state.team() == null)
                ? Component.text(player.name(), NamedTextColor.WHITE)
                : Component.text(player.name(), state.team().color());
        final Component text = senderName
                .append(Component.text(" [全体] " + message, NamedTextColor.WHITE));
        this.broadcastComponent(arena, text);
        return Optional.empty();
    }

    /**
     * 重生前置阶段：只负责把目标世界改成竞技场世界；模式与落点交给
     * {@link #finishRespawn}（RespawnPlayerEvent.Post）。
     */
    public void prepareRespawn(final org.spongepowered.api.event.entity.living.player.RespawnPlayerEvent event) {
        final ServerPlayer player = event.entity();
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null) {
            return;
        }
        if (event instanceof org.spongepowered.api.event.entity.living.player
                .RespawnPlayerEvent.SelectWorld select) {
            this.arenaWorld(arena).ifPresent(select::setDestinationWorld);
        }
    }

    /**
     * 重生完成后设置模式与位置。Sponge 会重建玩家：{@code Post} 的
     * {@code entity()} 是重建后的实例，前置阶段设置的旁观模式会被原版重生
     * 覆盖，因此这里按 UUID 重新解析在线玩家后再设置模式并传送。位置延后
     * 一个 tick，避免被原版重生位置/客户端回包覆盖。
     */
    public void finishRespawn(
            final org.spongepowered.api.event.entity.living.player.RespawnPlayerEvent.Post event) {
        final ServerPlayer respawned = event.entity();
        final ArenaRuntime arena = this.arenaFor(respawned).orElse(null);
        if (arena == null) {
            return;
        }
        final PlayerMatchState state = arena.player(respawned.uniqueId());
        if (state == null) {
            return;
        }
        final UUID playerId = respawned.uniqueId();
        final boolean dead = !state.alive();
        if (dead && !state.awaitingRespawn()) {
            // 这次阵亡的旁观落点已经处理过（例如旁观者被再次重生），
            // 不要把正在飞行的旁观者拉回死亡点，只校正模式。
            this.setGameMode(respawned, "spectator");
            this.onServer(() -> this.ensureMode(playerId, arena, true, 0));
            return;
        }
        this.setGameMode(respawned, dead ? "spectator" : "adventure");
        this.onServer(() -> this.placeAfterRespawn(playerId, arena, 0, 0));
    }

    /**
     * 把重生后的玩家放回竞技场。每次尝试都按 UUID 重新解析在线玩家：
     * 复用重生前的实体时 Sponge 的 {@code setLocation} 会因实体已被移除而
     * 返回 false（历史上的“无法设置竞技场位置”），传送失败或落点没生效时
     * 按 tick 重试。
     */
    private void placeAfterRespawn(final UUID playerId, final ArenaRuntime arena,
            final int attempt, final int verifyDepth) {
        final ServerPlayer player = Sponge.server().player(playerId).orElse(null);
        if (player == null || !arena.name().equals(this.playerArenas.get(playerId))) {
            // 已离线或已离场：交给 disconnect/leave 分支，不要把人拽回竞技场。
            return;
        }
        final PlayerMatchState state = arena.player(playerId);
        if (state == null) {
            return;
        }
        final boolean dead = !state.alive();
        // 仍未重生 → 死亡点旁观；下一回合已复活 → 队伍出生点。
        final LocationPoint target = dead && state.deathLocation() != null
                ? state.deathLocation() : this.spawnFor(arena, state);
        this.setGameMode(player, dead ? "spectator" : "adventure");
        // 传送本身会 fire MoveEntityEvent；标记后 handleMove 才不会取消它。
        this.teleporting.add(playerId);
        try {
            this.maps.teleport(player, arena.config(), target)
                    .whenComplete((ignored, error) -> {
                        this.teleporting.remove(playerId);
                        final ServerPlayer current =
                                Sponge.server().player(playerId).orElse(null);
                        if (error == null && current != null
                                && this.arrived(current, arena, target)) {
                            if (dead) {
                                state.awaitingRespawn(false);
                            } else {
                                state.deathLocation(null);
                                state.awaitingRespawn(false);
                            }
                            this.ensureMode(playerId, arena, dead, 0);
                            this.verifyPlacement(playerId, arena, verifyDepth);
                            return;
                        }
                        this.retryPlacement(playerId, arena, dead, attempt,
                                verifyDepth, error);
                    });
        } catch (final RuntimeException error) {
            // MUP 未就绪等同步异常：同样走重试/报错，别让调度任务吞掉。
            this.teleporting.remove(playerId);
            this.retryPlacement(playerId, arena, dead, attempt, verifyDepth, error);
        }
    }

    /**
     * 落点失败后的重试/报错。重试仍有次数时延迟几 tick 再来一次，
     * 否则记录竞技场与原因，并至少保证游戏模式正确。
     */
    private void retryPlacement(final UUID playerId, final ArenaRuntime arena,
            final boolean dead, final int attempt, final int verifyDepth,
            final Throwable error) {
        if (attempt + 1 < RESPAWN_PLACE_ATTEMPTS) {
            Sponge.server().scheduler().submit(Task.builder()
                    .plugin(this.plugin)
                    .delay(Ticks.of(RESPAWN_RETRY_TICKS))
                    .execute(() -> this.placeAfterRespawn(playerId, arena,
                            attempt + 1, verifyDepth))
                    .build());
            return;
        }
        this.plugin.logger().error(
                "Could not place player {} in arena '{}' after respawn: {}",
                playerId, arena.name(),
                error == null ? "落点未生效" : rootMessage(error));
        // 落点失败也要保证模式正确，不能停在冒险模式里。
        this.ensureMode(playerId, arena, dead, 0);
    }

    /**
     * 传送成功后再复查一次：原版重生位置或客户端回包可能在下一 tick 把玩家
     * 顶回出生点。只有“世界不对”或“离目标极远”才重新放置，避免正在飞行的
     * 旁观者被拽回死亡点；重放最多一次，避免传送被反复拒绝时形成循环。
     */
    private void verifyPlacement(final UUID playerId, final ArenaRuntime arena,
            final int verifyDepth) {
        if (verifyDepth >= RESPAWN_VERIFY_PASSES) {
            return;
        }
        Sponge.server().scheduler().submit(Task.builder()
                .plugin(this.plugin)
                .delay(Ticks.of(RESPAWN_RETRY_TICKS))
                .execute(() -> {
                    final ServerPlayer player =
                            Sponge.server().player(playerId).orElse(null);
                    if (player == null || !arena.name()
                            .equals(this.playerArenas.get(playerId))) {
                        return;
                    }
                    final PlayerMatchState state = arena.player(playerId);
                    if (state == null) {
                        return;
                    }
                    final LocationPoint target = !state.alive()
                            && state.deathLocation() != null
                            ? state.deathLocation() : this.spawnFor(arena, state);
                    final Optional<ServerWorld> world = this.arenaWorld(arena);
                    final boolean wrongWorld = world.isEmpty()
                            || !player.world().key().equals(world.get().key());
                    final double dx = player.position().x() - target.x();
                    final double dz = player.position().z() - target.z();
                    if (!wrongWorld && dx * dx + dz * dz <= 576.0) {
                        return;
                    }
                    this.placeAfterRespawn(playerId, arena, 0, verifyDepth + 1);
                })
                .build());
    }

    /**
     * 复查落点是否真的生效：玩家必须已在竞技场世界且接近目标坐标，
     * 否则视为失败（原版重生位置或客户端回包可能覆盖传送）。
     */
    private boolean arrived(final ServerPlayer player, final ArenaRuntime arena,
            final LocationPoint target) {
        final Optional<ServerWorld> world = this.arenaWorld(arena);
        if (world.isEmpty() || !player.world().key().equals(world.get().key())) {
            return false;
        }
        final double dy = player.position().y() - target.y();
        return Math.abs(dy) <= 8.0
                && new LocationPoint(player.position().x(), player.position().y(),
                        player.position().z()).horizontalDistanceSquared(target) <= 16.0;
    }

    /**
     * 用原版命令校正游戏模式并复查。SpongeNeo 的 {@code gameMode().set()} 在
     * 该环境下不生效，命令执行又是异步的，所以隔几个 tick 再核对一次。
     */
    private void ensureMode(final UUID playerId, final ArenaRuntime arena,
            final boolean spectator, final int attempt) {
        final ServerPlayer player = Sponge.server().player(playerId).orElse(null);
        if (player == null || !arena.name().equals(this.playerArenas.get(playerId))) {
            return;
        }
        final PlayerMatchState state = arena.player(playerId);
        if (state == null || state.alive() != !spectator) {
            // 阵亡/复活状态已经变化：不要用旧目标覆盖新模式。
            return;
        }
        if (player.gameMode().get().equals(
                spectator ? GameModes.SPECTATOR.get() : GameModes.ADVENTURE.get())) {
            return;
        }
        this.setGameMode(player, spectator ? "spectator" : "adventure");
        if (attempt + 1 < MODE_CHECK_ATTEMPTS) {
            Sponge.server().scheduler().submit(Task.builder()
                    .plugin(this.plugin)
                    .delay(Ticks.of(RESPAWN_RETRY_TICKS))
                    .execute(() -> this.ensureMode(playerId, arena, spectator,
                            attempt + 1))
                    .build());
        }
    }

    /**
     * 记录死亡点。若玩家不是死在竞技场世界（例如被其它插件传走），不要把
     * 那个坐标当成竞技场落点，交给队伍出生点兜底。
     */
    private LocationPoint deathPoint(final ServerPlayer victim,
            final ArenaRuntime arena) {
        final boolean inArenaWorld = this.arenaWorld(arena)
                .map(world -> world.key().equals(victim.world().key()))
                .orElse(false);
        if (!inArenaWorld) {
            return null;
        }
        return new LocationPoint(victim.position().x(), victim.position().y(),
                victim.position().z());
    }

    /**
     * 每秒校正一次竞技场内玩家的游戏模式：存活=冒险，阵亡=旁观。
     * 这样即使某次事件里 set 失败或原版重生改了模式，也会被纠正。
     */
    private void enforceGameModes(final ArenaRuntime arena) {
        for (final PlayerMatchState state : arena.players().values()) {
            Sponge.server().player(state.playerId()).ifPresent(player -> {
                if (!state.alive()) {
                    if (player.gameMode().get() != GameModes.SPECTATOR.get()) {
                        this.setGameMode(player, "spectator");
                    }
                } else if (player.gameMode().get() != GameModes.ADVENTURE.get()) {
                    this.setGameMode(player, "adventure");
                }
            });
        }
    }

    /**
     * 设置游戏模式。优先用 {@code offer(Keys.GAME_MODE)}：SpongeNeo 12 里
     * {@code gameMode().set()} 只改脱钩的快照值，不会写回玩家；offer 才会
     * 走 ServerPlayerData 的 set 分支。回读校验失败时退回原版命令。
     */
    private void setGameMode(final ServerPlayer player, final String mode) {
        final GameMode target = switch (mode) {
            case "adventure" -> GameModes.ADVENTURE.get();
            case "spectator" -> GameModes.SPECTATOR.get();
            default -> GameModes.SURVIVAL.get();
        };
        this.setGameMode(player, target);
    }

    private void setGameMode(final ServerPlayer player, final GameMode target) {
        player.offer(Keys.GAME_MODE, target);
        if (player.gameMode().get() != target) {
            this.runConsoleCommand("gamemode " + legacyName(target) + " "
                    + player.name());
        }
    }

    /** 主世界（level.dat）配置的默认游戏模式；用于玩家离开竞技场后还原。 */
    private GameMode worldDefaultGameMode() {
        try {
            return Sponge.server().worldManager()
                    .world(ResourceKey.minecraft("overworld"))
                    .map(world -> world.properties().gameMode())
                    .orElse(GameModes.SURVIVAL.get());
        } catch (final RuntimeException error) {
            this.plugin.logger().warn(
                    "Could not read overworld default game mode: {}",
                    rootMessage(error));
            return GameModes.SURVIVAL.get();
        }
    }

    private static String legacyName(final GameMode mode) {
        if (mode == GameModes.ADVENTURE.get()) {
            return "adventure";
        }
        if (mode == GameModes.CREATIVE.get()) {
            return "creative";
        }
        if (mode == GameModes.SPECTATOR.get()) {
            return "spectator";
        }
        return "survival";
    }

    private void tickLobby(final ArenaRuntime arena) {
        final int online = (int) arena.players().keySet().stream()
                .filter(id -> Sponge.server().player(id).isPresent())
                .count();
        if (online < arena.config().rule().minPlayer()) {
            arena.countdown(this.configs.main().time().lobbyWaitingTime());
            return;
        }
        if (arena.countdown() <= 0) {
            this.startMatch(arena);
            return;
        }
        arena.countdown(arena.countdown() - 1);
        if (arena.countdown() == 0) {
            this.startMatch(arena);
        }
    }

    private void tickPrepare(final ArenaRuntime arena) {
        if (arena.shoppingRemaining() > 0) {
            arena.shoppingRemaining(arena.shoppingRemaining() - 1);
        }
        arena.countdown(arena.countdown() - 1);
        this.refreshC4Appearance(arena);
        if (arena.countdown() <= 0) {
            arena.phase(GamePhase.LIVE);
            arena.countdown(this.configs.main().time().roundTime());
            arena.roundStats().markLiveStart(
                    System.currentTimeMillis(),
                    arena.aliveCount(GameTeam.CT),
                    arena.aliveCount(GameTeam.T));
            if (arena.analyzer() != null) {
                arena.analyzer().recordRoundStart();
            }
            this.broadcast(arena, "回合开始！", NamedTextColor.GREEN);
        }
    }

    private void tickLive(final ArenaRuntime arena) {
        if (arena.shoppingRemaining() > 0) {
            arena.shoppingRemaining(arena.shoppingRemaining() - 1);
        }
        this.refreshC4Appearance(arena);
        this.evaluateElimination(arena);
        if (arena.phase() != GamePhase.LIVE) {
            return;
        }
        arena.countdown(arena.countdown() - 1);
        if (arena.countdown() > 0) {
            return;
        }
        if (arena.c4() != null) {
            final C4State planted = arena.c4();
            this.explodeC4(arena, planted);
            this.endRound(arena, GameTeam.T, RoundEndReason.C4_EXPLODED);
        } else {
            this.endRound(arena, GameTeam.CT, RoundEndReason.TIME_EXPIRED);
        }
    }

    private void tickCheck(final ArenaRuntime arena) {
        arena.countdown(arena.countdown() - 1);
        if (arena.countdown() <= 0) {
            this.startNextRound(arena);
        }
    }

    private void tickFinal(final ArenaRuntime arena) {
        arena.countdown(arena.countdown() - 1);
        if (arena.countdown() > 0) {
            return;
        }
        this.closeArena(arena);
    }

    /**
     * 结束对局：清空所有玩家状态并把他们送回主世界，等传送完成后再还原
     * 竞技场地图。终局倒计时结束与“人数不足提前结束”共用这一流程。
     */
    private void closeArena(final ArenaRuntime arena) {
        final List<java.util.concurrent.CompletableFuture<Void>> teleports =
                new java.util.ArrayList<>();
        for (final UUID id : List.copyOf(arena.players().keySet())) {
            final String indexed = this.playerArenas.get(id);
            if (!arena.name().equals(indexed)) {
                // 名册与索引不一致：本场只是幽灵，绝不能把属于另一竞技场
                // 的玩家传送出去或清背包。
                this.plugin.logger().warn(
                        "Skipped arena '{}' close teleport for player {}:"
                                + " authoritative index was '{}' (roster size {});"
                                + " removing the ghost entry",
                        arena.name(), id, indexed, arena.players().size());
                this.releasePlayer(id, arena);
                continue;
            }
            // 名册 + 索引成对释放；离线玩家也必须清索引，不能放在 ifPresent 内。
            this.releasePlayer(id, arena);
            Sponge.server().player(id).ifPresent(player -> {
                this.inventories.clear(player);
                this.scoreboards.clear(player);
                this.setGameMode(player, this.worldDefaultGameMode());
                teleports.add(this.maps.teleportOut(player));
            });
        }
        arena.players().clear();
        for (final UUID spectatorId : List.copyOf(arena.spectators())) {
            arena.removeSpectator(spectatorId);
            this.spectatorArenas.remove(spectatorId);
            Sponge.server().player(spectatorId).ifPresent(player -> {
                this.inventories.clear(player);
                this.scoreboards.clear(player);
                this.setGameMode(player, this.worldDefaultGameMode());
                teleports.add(this.maps.teleportOut(player));
            });
        }
        arena.spectators().clear();
        arena.extraActions().clear();
        this.finalizeAnalyzer(arena, arena.finalWinner() == null);
        arena.phase(GamePhase.LOBBY);
        arena.status(ArenaStatus.RESTORING);
        // 先等所有玩家真正离开竞技场世界，再还原地图，避免先删世界后传送。
        java.util.concurrent.CompletableFuture
                .allOf(teleports.toArray(new java.util.concurrent.CompletableFuture[0]))
                .handle((ignored, teleportError) -> {
                    if (teleportError != null) {
                        // 传送失败时不能继续删/重建世界，否则玩家可能还在里面。
                        throw new java.util.concurrent.CompletionException(teleportError);
                    }
                    return null;
                })
                .thenCompose(ignored -> this.maps.restore(arena.name()))
                .whenComplete((ignored, error) ->
                this.onServer(() -> {
                    if (error == null) {
                        arena.status(arena.config().map().enabled()
                                ? ArenaStatus.AVAILABLE : ArenaStatus.DISABLED);
                        arena.restrictionReason(null);
                        this.configureArena(arena);
                    } else {
                        arena.status(ArenaStatus.RESTORE_FAILED);
                        arena.restrictionReason(rootMessage(error));
                        this.plugin.logger().error(
                                "Arena '{}' post-match cleanup failed: {}",
                                arena.name(), rootMessage(error));
                    }
                }));
    }

    private void startMatch(final ArenaRuntime arena) {
        arena.config().validatePlayable();
        arena.resetMatchScores();
        // 离线玩家和归属不一致的幽灵名册都在开赛前原子清理。
        for (final UUID id : List.copyOf(arena.players().keySet())) {
            if (Sponge.server().player(id).isEmpty()) {
                this.releasePlayer(id, arena);
                continue;
            }
            final String indexed = this.playerArenas.get(id);
            if (!arena.name().equals(indexed)) {
                this.plugin.logger().warn(
                        "Removed player {} from arena '{}' roster before match"
                                + " start: authoritative index was '{}'"
                                + " (roster size {})",
                        id, arena.name(), indexed, arena.players().size());
                this.releasePlayer(id, arena);
            }
        }
        final Map<UUID, GameTeam> preferences = new LinkedHashMap<>();
        for (final PlayerMatchState state : arena.players().values()) {
            preferences.put(state.playerId(), state.preferredTeam());
        }
        final TeamBalancer.Assignment assignment = TeamBalancer.assign(
                preferences, ThreadLocalRandom.current());
        for (final Map.Entry<UUID, GameTeam> entry : assignment.teams().entrySet()) {
            final PlayerMatchState state = arena.player(entry.getKey());
            if (state == null) {
                continue;
            }
            state.team(entry.getValue());
            state.preferredTeam(null);
            state.money(this.configs.main().economy().startMoney());
            state.alive(true);
            state.connected(true);
            state.lastDamager(null);
        }
        arena.roundNumber(1);
        arena.status(ArenaStatus.IN_GAME);
        this.startAnalyzerIfEnabled(arena);
        this.beginRound(arena, true);
        for (final UUID rebalancedId : assignment.rebalancedPlayers()) {
            final GameTeam assigned = assignment.teams().get(rebalancedId);
            if (assigned == null) {
                continue;
            }
            Sponge.server().player(rebalancedId).ifPresent(player ->
                    player.sendMessage(Component.text(
                            "因阵营人数不均，你已被自动平衡至 "
                                    + assigned.displayName() + "。",
                            assigned.color())));
        }
    }

    private void cycleTeamPreference(final ArenaRuntime arena,
            final ServerPlayer player) {
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null) {
            return;
        }
        final GameTeam current = state.preferredTeam();
        final GameTeam next;
        if (current == null) {
            next = GameTeam.CT;
        } else if (current == GameTeam.CT) {
            next = GameTeam.T;
        } else {
            next = null;
        }
        state.preferredTeam(next);
        this.inventories.giveTeamSelector(player, next);
        for (final UUID memberId : arena.players().keySet()) {
            Sponge.server().player(memberId).ifPresent(member ->
                    this.scoreboards.update(member, arena, this.configs.main()));
        }
    }

    private void beginRound(final ArenaRuntime arena, final boolean resetAll) {
        arena.phase(GamePhase.PREPARE);
        arena.countdown(this.configs.main().time().prepareTime());
        arena.shoppingRemaining(this.configs.main().time().shoppingTime());
        arena.c4(null);
        arena.c4Carrier(null);
        arena.lastResult(null);
        arena.roundStats().reset();
        arena.extraActions().clear();
        this.removeCarrierItems(arena);
        this.clearDroppedItems(arena);
        this.clearProjectiles(arena);
        for (final PlayerMatchState state : List.copyOf(arena.players().values())) {
            final UUID playerId = state.playerId();
            if (!arena.name().equals(this.playerArenas.get(playerId))) {
                // 名册里的玩家不属于本竞技场：不能传送/清背包/发套件。
                this.plugin.logger().warn(
                        "Skipped round setup for player {}: authoritative arena"
                                + " is '{}' but roster belongs to '{}'"
                                + " (roster size {}); removing the stale entry",
                        playerId, this.playerArenas.get(playerId), arena.name(),
                        arena.players().size());
                this.releasePlayer(playerId, arena);
                continue;
            }
            Sponge.server().player(playerId).ifPresent(player -> {
                final boolean respawning = !state.alive();
                if (resetAll || respawning) {
                    this.inventories.clear(player);
                }
                state.alive(true);
                state.resetRoundCombatState();
                // 新回合统一复活：旧的死亡点/等待重生标记立即失效，
                // 否则稍后点重生会用到上一回合的坐标。
                state.awaitingRespawn(false);
                state.deathLocation(null);
                state.fusingC4(false);
                this.setGameMode(player, "adventure");
                final double maxHealth = player.maxHealth().get();
                player.offer(Keys.HEALTH, maxHealth);
                state.lastTrackedHealth(maxHealth);
                player.offer(Keys.FOOD_LEVEL, 20);
                player.offer(Keys.POTION_EFFECTS, List.of());
                player.offer(Keys.DISPLAY_NAME, Component.text(player.name(),
                        state.team() == null ? NamedTextColor.WHITE : state.team().color()));
                this.inventories.giveShopItemIfMissing(player,
                        this.configs.main().game().shopItem());
                final List<KitItem> kit = state.team() == GameTeam.CT
                        ? this.configs.main().ctKit() : this.configs.main().tKit();
                if (resetAll || respawning) {
                    this.inventories.giveKit(player, kit);
                }
                this.navigate(player, arena, this.spawnFor(arena, state));
            });
        }
        this.assignC4(arena);
        if (arena.analyzer() != null) {
            final Map<UUID, Integer> economy = new LinkedHashMap<>();
            for (final PlayerMatchState state : arena.players().values()) {
                economy.put(state.playerId(), state.money());
            }
            arena.analyzer().recordNextRound(arena.roundNumber(), economy);
        }
        this.broadcast(arena, "第 " + arena.roundNumber() + " 回合：准备阶段",
                NamedTextColor.AQUA);
    }

    private void startNextRound(final ArenaRuntime arena) {
        if (arena.finalWinner() != null) {
            return;
        }
        final int winRounds = arena.config().rule().winRounds();
        if (!arena.overtime() && arena.config().rule().overtimeEnable()
                && arena.ctWins() == winRounds - 1
                && arena.tWins() == winRounds - 1) {
            arena.overtime(true);
            arena.roundNumber(arena.roundNumber() + 1);
            arena.resetLossStreaks();
            if (arena.analyzer() != null) {
                arena.analyzer().recordOvertimeStart();
            }
            if (arena.config().rule().halftimeSwitch()) {
                this.swapSides(arena);
            }
            for (final PlayerMatchState state : arena.players().values()) {
                state.money(arena.config().rule().overtimeStartMoney());
            }
            this.beginRound(arena, true);
            this.broadcast(arena, "进入加时赛！", NamedTextColor.GOLD);
            return;
        }
        if (!arena.halftimeDone() && arena.config().rule().halftimeSwitch()
                && arena.roundNumber() == winRounds - 1) {
            this.swapSides(arena);
            arena.halftimeDone(true);
            arena.resetLossStreaks();
            for (final PlayerMatchState state : arena.players().values()) {
                state.money(this.configs.main().economy().startMoney());
            }
            arena.roundNumber(arena.roundNumber() + 1);
            this.beginRound(arena, true);
            this.broadcast(arena, "半场交换阵营！", NamedTextColor.GOLD);
            return;
        }
        arena.roundNumber(arena.roundNumber() + 1);
        this.beginRound(arena, false);
    }

    private void endRound(final ArenaRuntime arena, final GameTeam winner,
            final RoundEndReason reason) {
        if (arena.phase() != GamePhase.LIVE) {
            return;
        }
        arena.phase(GamePhase.CHECK);
        arena.lastResult(RoundResult.win(winner, reason));
        arena.score(winner);
        if (arena.analyzer() != null) {
            arena.analyzer().recordWon(
                    winner == GameTeam.CT ? "ct" : "t",
                    analyzerWinReason(reason));
        }
        if (arena.overtime()) {
            arena.overtimeRoundPlayed();
        }
        final GameTeam loser = winner.opposite();
        arena.recordLoss(loser);
        final int winReward = reason == RoundEndReason.C4_EXPLODED
                || reason == RoundEndReason.C4_DEFUSED
                ? this.configs.main().economy().winRewardC4()
                : this.configs.main().economy().winRewardDefault();
        for (final PlayerMatchState state : arena.players().values()) {
            Sponge.server().player(state.playerId()).ifPresent(player -> {
                if (state.team() == winner) {
                    this.addMoney(player, arena, winReward);
                } else if (!(reason == RoundEndReason.TIME_EXPIRED
                        && state.team() == GameTeam.T && state.alive()
                        && this.configs.main().economy()
                                .tTimeoutSurviveNoMoney())) {
                    this.addMoney(player, arena,
                            this.configs.main().economy()
                                    .loseBonus(arena.lossStreak(state.team())));
                }
            });
        }
        this.clearC4Block(arena);
        this.clearProjectiles(arena);
        this.broadcastComponent(arena, winner.label()
                .append(Component.text(" 赢得本回合", NamedTextColor.GREEN)));
        arena.roundStats().markRoundEnd(
                winner, reason, System.currentTimeMillis(),
                arena.aliveCount(winner), arena.aliveCount(GameTeam.T));
        final ChatSettings.RoundDiagnosticSettings diagnosticSettings =
                this.configs.main().chat().roundDiagnostic();
        if (diagnosticSettings.enable() && diagnosticSettings.maxEntries() > 0) {
            for (final Component line : this.roundDiagnostics.evaluate(
                    arena.roundStats(), diagnosticSettings.maxEntries())) {
                this.broadcastComponent(arena, line);
            }
        }
        arena.extraActions().clear();
        final GameTeam matchWinner = this.matchWinner(arena);
        if (matchWinner != null) {
            arena.finalWinner(matchWinner);
            arena.phase(GamePhase.FINAL);
            arena.countdown(this.configs.main().time().endWaitingTime());
            this.broadcastComponent(arena, Component.text("最终胜利：",
                    NamedTextColor.GOLD).append(matchWinner.label()));
            for (final PlayerMatchState state : arena.players().values()) {
                Sponge.server().player(state.playerId())
                        .ifPresent(this.inventories::clear);
            }
        } else {
            arena.countdown(this.configs.main().time().checkTime());
        }
    }

    private GameTeam matchWinner(final ArenaRuntime arena) {
        final int target = arena.config().rule().winRounds();
        if (!arena.overtime()) {
            if (arena.ctWins() >= target) {
                return GameTeam.CT;
            }
            if (arena.tWins() >= target) {
                return GameTeam.T;
            }
            return null;
        }
        final int overtimeTarget = arena.config().rule().overtimeWinRounds();
        if (arena.overtimeCtWins() >= overtimeTarget
                && arena.overtimeCtWins() - arena.overtimeTWins() >= 1) {
            return GameTeam.CT;
        }
        if (arena.overtimeTWins() >= overtimeTarget
                && arena.overtimeTWins() - arena.overtimeCtWins() >= 1) {
            return GameTeam.T;
        }
        if (arena.overtimeRoundsPlayed() >= overtimeTarget * 2 - 1) {
            return arena.ctWins() > arena.tWins() ? GameTeam.CT : GameTeam.T;
        }
        return null;
    }

    /**
     * 纲要要求：某个队伍全员退出（不是阵亡）时，直接判定最终胜负。
     */
    private void checkTeamForfeit(final ArenaRuntime arena) {
        if (arena.phase() == GamePhase.LOBBY || arena.phase() == GamePhase.FINAL) {
            return;
        }
        final boolean hasCt = arena.players().values().stream()
                .anyMatch(state -> state.team() == GameTeam.CT);
        final boolean hasT = arena.players().values().stream()
                .anyMatch(state -> state.team() == GameTeam.T);
        if (hasCt == hasT) {
            return;
        }
        final GameTeam winner = hasCt ? GameTeam.CT : GameTeam.T;
        this.broadcastComponent(arena,
                Component.text("对方全员退出，", NamedTextColor.GOLD)
                        .append(winner.label())
                        .append(Component.text(" 获得最终胜利", NamedTextColor.GOLD)));
        arena.finalWinner(winner);
        arena.phase(GamePhase.FINAL);
        arena.countdown(this.configs.main().time().endWaitingTime());
        for (final PlayerMatchState state : arena.players().values()) {
            Sponge.server().player(state.playerId())
                    .ifPresent(this.inventories::clear);
        }
    }

    private void evaluateElimination(final ArenaRuntime arena) {
        if (arena.phase() != GamePhase.LIVE
                || this.c4ExplodingArenas.contains(arena.name())) {
            return;
        }
        final int ctAlive = arena.aliveCount(GameTeam.CT);
        final int tAlive = arena.aliveCount(GameTeam.T);
        if (ctAlive == 0) {
            this.endRound(arena, GameTeam.T, arena.c4() == null
                    ? RoundEndReason.ELIMINATION
                    : RoundEndReason.CT_ELIMINATED_AFTER_PLANT);
        } else if (tAlive == 0 && arena.c4() == null) {
            this.endRound(arena, GameTeam.CT, RoundEndReason.ELIMINATION);
        }
    }

    private void tryPlant(final ServerPlayer player) {
        final ArenaRuntime arena = this.arenaFor(player).orElse(null);
        if (arena == null || arena.phase() != GamePhase.LIVE || arena.c4() != null) {
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null || state.team() != GameTeam.T || !state.alive()
                || !this.inPlantZone(arena, player)
                || !this.inventories.peek(player,
                        InventoryType.SPECIAL.defaultSlot()).type()
                        .equals(ItemTypes.GOLDEN_APPLE.get())
                || this.inventories.findCarrierSlot(player).isEmpty()) {
            return;
        }
        final Vector3i position = player.blockPosition();
        final ServerWorld world = player.world();
        final org.spongepowered.api.block.BlockType type = world.block(position).type();
        if (type != BlockTypes.AIR.get() && type != BlockTypes.STRUCTURE_VOID.get()
                && type != BlockTypes.CAVE_AIR.get()) {
            player.sendMessage(Component.text("此处无法安放 C4。", NamedTextColor.RED));
            return;
        }
        this.inventories.removeC4(player);
        state.fusingC4(false);
        world.setBlock(position, BlockTypes.OBSIDIAN.get().defaultState());
        arena.c4(new C4State(world.key(), position, player.uniqueId()));
        arena.roundStats().markC4Planted();
        if (arena.analyzer() != null) {
            arena.analyzer().recordFused(player.uniqueId(),
                    new double[] { position.x(), position.y(), position.z() });
        }
        arena.countdown(this.configs.main().time().c4Time());
        this.addMoney(player, arena,
                this.configs.main().economy().plantDefuseBonus());
        this.broadcast(arena, "C4 已被安放！", NamedTextColor.RED);
    }

    private void explodeC4(final ArenaRuntime arena, final C4State planted) {
        // 用安放时记录的世界，而不是“当前竞技场世界”：世界可能已被还原/替换，
        // 不能再拿坐标在本世界以外生效。
        final Optional<ServerWorld> world =
                Sponge.server().worldManager().world(planted.world());
        if (world.isEmpty()) {
            this.plugin.logger().warn(
                    "C4 in arena '{}' exploded but its world '{}' is not loaded;"
                            + " skipping the explosion",
                    arena.name(), planted.world());
            return;
        }
        final Vector3i position = planted.blockPosition();
        if (arena.analyzer() != null) {
            arena.analyzer().recordBoom(
                    new double[] { position.x(), position.y(), position.z() });
        }
        final ServerLocation center = ServerLocation.of(world.get(), position);
        final MainConfig main = this.configs.main();
        this.c4ExplodingArenas.add(arena.name());
        try {
            for (final PlayerMatchState state : arena.players().values()) {
                Sponge.server().player(state.playerId()).ifPresent(player -> {
                    if (!state.alive()) {
                        return;
                    }
                    final double distance = Math.sqrt(
                            player.position().distanceSquared(center.position()));
                    if (distance > main.game().c4DamageFalloffRange()) {
                        return;
                    }
                    final double damage = distance <= main.game().c4ExplodeRange()
                            ? 1000.0
                            : 1000.0 * (1.0 - (distance - main.game().c4ExplodeRange())
                            / (main.game().c4DamageFalloffRange()
                            - main.game().c4ExplodeRange()));
                    // 不带 block(ServerLocation)：SpongeNeo 在该 location 上取
                    // BlockSnapshot 会抛 “BlockSnapshot is null”，
                    // 导致整次爆炸伤害被中断。
                    final DamageSource source = DamageSource.builder()
                            .type(DamageTypes.EXPLOSION)
                            .build();
                    final boolean hurt = player.damage(Math.max(1.0, damage), source);
                    if (!hurt && distance <= main.game().c4ExplodeRange()) {
                        // 极端情况下伤害事件被拒，范围内仍应直接死亡。
                        player.offer(Keys.HEALTH, 0.0);
                    }
                });
            }
        } finally {
            this.c4ExplodingArenas.remove(arena.name());
        }
        this.playExplosionEffects(arena, world.get(), position);
    }

    /**
     * 爆炸粒子留在 C4 所在世界的坐标；音效只发给本场玩家，不再用 {@code @a}
     * 让全服（含主世界和其它竞技场）都听到。
     */
    private void playExplosionEffects(final ArenaRuntime arena,
            final ServerWorld world, final Vector3i position) {
        final String dimension = world.key().asString();
        final String x = Integer.toString(position.x());
        final String y = Integer.toString(position.y());
        final String z = Integer.toString(position.z());
        this.runConsoleCommand("execute in " + dimension
                + " run particle minecraft:explosion " + x + " " + y + " " + z
                + " 1 1 1 0 5 force");
        for (final PlayerMatchState state : arena.players().values()) {
            final ServerPlayer player =
                    Sponge.server().player(state.playerId()).orElse(null);
            if (player == null) {
                continue;
            }
            this.runConsoleCommand("execute in " + dimension
                    + " run playsound minecraft:entity.generic.explode master "
                    + player.name() + " " + x + " " + y + " " + z + " 1 1");
        }
    }

    private void runConsoleCommand(final String command) {
        try {
            Sponge.server().commandManager().process(
                    Sponge.systemSubject(), Sponge.systemSubject(), command);
        } catch (final Exception error) {
            this.plugin.logger().warn("Could not run '{}': {}", command,
                    rootMessage(error));
        }
    }

    private void clearC4Block(final ArenaRuntime arena) {
        final C4State c4 = arena.c4();
        if (c4 == null) {
            return;
        }
        arena.c4(null);
        // 只清理记录里的那个世界；世界不在了就不要在别处写空气。
        Sponge.server().worldManager().world(c4.world()).ifPresentOrElse(
                world -> world.setBlock(c4.blockPosition(),
                        BlockTypes.AIR.get().defaultState()),
                () -> this.plugin.logger().warn(
                        "C4 world '{}' for arena '{}' is not loaded;"
                                + " cannot clear the planted block",
                        c4.world(), arena.name()));
    }

    private void clearDroppedItems(final ArenaRuntime arena) {
        this.arenaWorld(arena).ifPresent(world ->
                PlatformSpecializedRegistry.cleanupArena(
                        world.key().asString(), ArenaCleanupScope.DROPPED_ITEMS));
    }

    /** 回合结束/新回合开始前清掉残留的投射物/战术实体。 */
    private void clearProjectiles(final ArenaRuntime arena) {
        this.arenaWorld(arena).ifPresent(world ->
                PlatformSpecializedRegistry.cleanupArena(
                        world.key().asString(), ArenaCleanupScope.PROJECTILES));
    }

    private void assignC4(final ArenaRuntime arena) {
        if (arena.phase() != GamePhase.PREPARE && arena.phase() != GamePhase.LIVE) {
            return;
        }
        if (arena.c4() != null) {
            // 炸弹已经安放，不能再给任何人发第二颗。
            return;
        }
        this.removeCarrierItems(arena);
        final List<UUID> candidates = arena.players().values().stream()
                .filter(state -> state.team() == GameTeam.T && state.alive()
                        && state.connected())
                .map(PlayerMatchState::playerId)
                .toList();
        if (candidates.isEmpty()) {
            return;
        }
        final UUID carrier = candidates.get(ThreadLocalRandom.current()
                .nextInt(candidates.size()));
        Sponge.server().player(carrier).ifPresent(player -> {
            if (this.inventories.giveC4(player,
                    this.inPlantZone(arena, player))) {
                arena.c4Carrier(carrier);
            }
        });
    }

    private void refreshC4Appearance(final ArenaRuntime arena) {
        for (final PlayerMatchState state : List.copyOf(arena.players().values())) {
            final UUID playerId = state.playerId();
            if (!arena.name().equals(this.playerArenas.get(playerId))) {
                // 不能让另一竞技场的回合刷新/接管本场的 C4 外观。
                this.plugin.logger().warn(
                        "Skipped C4 refresh for player {}: authoritative arena"
                                + " is '{}' but roster belongs to '{}'"
                                + " (roster size {}); removing the stale entry",
                        playerId, this.playerArenas.get(playerId), arena.name(),
                        arena.players().size());
                this.releasePlayer(playerId, arena);
                continue;
            }
            if (state.team() != GameTeam.T) {
                continue;
            }
            Sponge.server().player(playerId).ifPresent(player -> {
                if (this.inventories.findCarrierSlot(player).isPresent()) {
                    this.inventories.updateC4(player,
                            this.inPlantZone(arena, player));
                    arena.c4Carrier(player.uniqueId());
                }
            });
        }
    }

    private void removeCarrierItems(final ArenaRuntime arena) {
        for (final PlayerMatchState state : arena.teamPlayers(GameTeam.T)) {
            Sponge.server().player(state.playerId())
                    .ifPresent(this.inventories::removeC4);
        }
    }

    private boolean inPlantZone(final ArenaRuntime arena,
            final ServerPlayer player) {
        final LocationPoint point = new LocationPoint(player.position().x(),
                player.position().y(), player.position().z());
        final double rangeSquared = this.configs.main().game().c4PlantRange()
                * this.configs.main().game().c4PlantRange();
        return arena.config().place().c4Plants().stream()
                .anyMatch(value -> point.horizontalDistanceSquared(value) <= rangeSquared);
    }

    private boolean inTeamSpawnZone(final ArenaRuntime arena, final GameTeam team,
            final ServerPlayer player) {
        final LocationPoint point = new LocationPoint(player.position().x(),
                player.position().y(), player.position().z());
        final double rangeSquared = this.configs.main().game().shoppingRange()
                * this.configs.main().game().shoppingRange();
        final List<LocationPoint> spawns = team == GameTeam.CT
                ? arena.config().place().ctSpawns()
                : arena.config().place().tSpawns();
        return spawns.stream().anyMatch(spawn ->
                point.horizontalDistanceSquared(spawn) <= rangeSquared);
    }

    private LocationPoint spawnFor(final ArenaRuntime arena,
            final PlayerMatchState state) {
        final List<LocationPoint> spawns = state.team() == GameTeam.CT
                ? arena.config().place().ctSpawns()
                : arena.config().place().tSpawns();
        final List<PlayerMatchState> team = arena.teamPlayers(state.team());
        return spawns.get(Math.max(0, team.indexOf(state)) % spawns.size());
    }

    private void navigate(final ServerPlayer player, final ArenaRuntime arena,
            final LocationPoint point) {
        this.teleporting.add(player.uniqueId());
        this.maps.teleport(player, arena.config(), point).whenComplete((ignored, error) -> {
            this.teleporting.remove(player.uniqueId());
            if (error == null) {
                return;
            }
            this.plugin.logger().error("Could not teleport {} in arena {}: {}",
                    player.name(), arena.name(), rootMessage(error));
        });
    }

    private void addMoney(final ServerPlayer player, final ArenaRuntime arena,
            final int amount) {
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state != null) {
            state.addMoney(amount, this.configs.main().economy().maxMoney());
        }
    }

    private void swapSides(final ArenaRuntime arena) {
        // 先交换比分，再交换玩家阵营，保证每支队伍带着自己的胜场换边。
        arena.swapScores();
        for (final PlayerMatchState state : arena.players().values()) {
            state.team(state.team().opposite());
            state.alive(true);
            Sponge.server().player(state.playerId()).ifPresent(player -> {
                player.offer(Keys.DISPLAY_NAME,
                        Component.text(player.name(), state.team().color()));
                this.inventories.clear(player);
                final List<KitItem> kit = state.team() == GameTeam.CT
                        ? this.configs.main().ctKit() : this.configs.main().tKit();
                this.inventories.giveKit(player, kit);
                this.inventories.giveShopItem(player,
                        this.configs.main().game().shopItem());
            });
        }
        if (arena.analyzer() != null) {
            final List<UUID> ctIds = new ArrayList<>();
            final List<UUID> tIds = new ArrayList<>();
            for (final PlayerMatchState state : arena.players().values()) {
                if (state.team() == GameTeam.CT) {
                    ctIds.add(state.playerId());
                } else if (state.team() == GameTeam.T) {
                    tIds.add(state.playerId());
                }
            }
            arena.analyzer().recordSwapCamp(ctIds, tIds);
        }
    }

    private void endEmptyArena(final ArenaRuntime arena) {
        // 空场收尾：名册里的离线/残留玩家同样要成对清掉索引，避免幽灵。
        this.finalizeAnalyzer(arena, arena.finalWinner() == null);
        for (final UUID id : List.copyOf(arena.players().keySet())) {
            this.releasePlayer(id, arena);
        }
        if (arena.phase() == GamePhase.LOBBY) {
            arena.players().clear();
            arena.status(arena.config().map().enabled()
                    ? ArenaStatus.AVAILABLE : ArenaStatus.DISABLED);
            return;
        }
        arena.phase(GamePhase.LOBBY);
        arena.status(ArenaStatus.RESTORING);
        this.clearC4Block(arena);
        this.clearDroppedItems(arena);
        this.maps.restore(arena.name()).whenComplete((ignored, error) ->
                this.onServer(() -> {
                    if (error == null) {
                        arena.status(arena.config().map().enabled()
                                ? ArenaStatus.AVAILABLE : ArenaStatus.DISABLED);
                        arena.restrictionReason(null);
                        arena.players().clear();
                    } else {
                        arena.status(ArenaStatus.RESTORE_FAILED);
                        arena.restrictionReason(rootMessage(error));
                        this.plugin.logger().error(
                                "Arena '{}' empty-match restore failed: {}",
                                arena.name(), rootMessage(error));
                    }
                }));
    }

    private boolean hasConnectedPlayers(final ArenaRuntime arena) {
        return arena.players().values().stream()
                .anyMatch(state -> state.connected()
                        && Sponge.server().player(state.playerId()).isPresent());
    }

    private ServerPlayer killerFor(final ServerPlayer victim,
            final PlayerMatchState victimState, final UUID attributedKillerId,
            final boolean hasDamageSource) {
        if (hasDamageSource) {
            if (attributedKillerId == null
                    || attributedKillerId.equals(victim.uniqueId())) {
                return null;
            }
            return Sponge.server().player(attributedKillerId).orElse(null);
        }
        final UUID last = victimState.lastDamager();
        return last == null || last.equals(victim.uniqueId())
                ? null : Sponge.server().player(last).orElse(null);
    }

    private ServerPlayer killerFor(final ServerPlayer victim,
            final PlayerMatchState victimState, final DamageSource source) {
        if (source != null) {
            final ServerPlayer direct = source.source()
                    .filter(ServerPlayer.class::isInstance)
                    .map(ServerPlayer.class::cast)
                    .orElse(null);
            if (direct != null) {
                return direct.uniqueId().equals(victim.uniqueId()) ? null : direct;
            }
            final ServerPlayer indirect = source.indirectSource()
                    .filter(ServerPlayer.class::isInstance)
                    .map(ServerPlayer.class::cast)
                    .orElse(null);
            if (indirect != null) {
                return indirect.uniqueId().equals(victim.uniqueId()) ? null : indirect;
            }
            return null;
        }
        final UUID last = victimState.lastDamager();
        return last == null || last.equals(victim.uniqueId())
                ? null : Sponge.server().player(last).orElse(null);
    }

    private void configureArena(final ArenaRuntime arena) {
        final ArenaConfig config = arena.config();
        org.multiworldplatform.MultiWorldPlatform.apiIfReady().ifPresent(api -> {
            api.setGameRule(arena.name(), "naturalRegeneration",
                    Boolean.toString(config.rule().naturalRegeneration()));
            api.setGameRule(arena.name(), "doDaylightCycle",
                    Boolean.toString(config.rule().doDaylightCycle()));
            api.setGameRule(arena.name(), "doMobSpawning", "false");
            // 纲要 2.6.3：死亡时除商店物品外全部掉落，不能依赖地图缓存里的
            // keepInventory 设置。
            api.setGameRule(arena.name(), "keepInventory", "false");
            // 死亡后立即重生：避免死亡界面拖到缓冲期之后才点重生，
            // 导致最后一名玩家错过旁观/下一回合的窗口。
            api.setGameRule(arena.name(), "doImmediateRespawn", "true");
            // 统一走插件的彩色击杀播报，关掉原版带名字的死讯。
            api.setGameRule(arena.name(), "showDeathMessages", "false");
            // 插件发装备用 /item replace，关闭命令反馈避免聊天栏刷屏。
            api.setGameRule(arena.name(), "sendCommandFeedback", "false");
        });
        this.arenaWorld(arena).ifPresent(world -> world.properties().setDayTime(
                MinecraftDayTime.of(Sponge.server(), Ticks.of(config.rule().mcTime()))));
    }

    private Optional<ServerWorld> arenaWorld(final ArenaRuntime arena) {
        return org.multiworldplatform.MultiWorldPlatform.apiIfReady()
                .flatMap(api -> Sponge.server().worldManager().world(api.keyForName(
                        arena.name())));
    }

    /**
     * Reapplies the current arena configuration after its world snapshot has
     * been restored.
     */
    public void configureArena(final String arenaName) {
        final ArenaRuntime arena = this.arenas.get(arenaName);
        if (arena != null) {
            this.configureArena(arena);
        }
    }

    private boolean sameItem(final ItemStack stack, final String itemId) {
        return this.items.itemType(itemId)
                .map(type -> stack.type().equals(type))
                .orElse(false);
    }

    private void broadcast(final ArenaRuntime arena, final String message,
            final NamedTextColor color) {
        this.broadcastComponent(arena, Component.text(message, color));
    }

    private void broadcastComponent(final ArenaRuntime arena,
            final Component component) {
        for (final PlayerMatchState state : arena.players().values()) {
            Sponge.server().player(state.playerId())
                    .ifPresent(player -> player.sendMessage(component));
        }
        for (final UUID spectatorId : arena.spectators()) {
            Sponge.server().player(spectatorId)
                    .ifPresent(player -> player.sendMessage(component));
        }
    }

    private void onServer(final Runnable action) {
        Sponge.server().scheduler().submit(Task.builder()
                .plugin(this.plugin)
                .execute(action)
                .build());
    }

    public void shutdownAnalyzers() {
        for (final ArenaRuntime arena : this.arenas.values()) {
            this.finalizeAnalyzer(arena, true);
        }
    }

    private void startAnalyzerIfEnabled(final ArenaRuntime arena) {
        final AnalyzerSettings settings = this.configs.main().analyzer();
        if (!settings.enable()) {
            arena.analyzer(null);
            return;
        }
        final List<MatchAnalyzerRecorder.PlayerIdentity> identities = new ArrayList<>();
        final List<UUID> ctIds = new ArrayList<>();
        final List<UUID> tIds = new ArrayList<>();
        for (final PlayerMatchState state : arena.players().values()) {
            final String name = Sponge.server().player(state.playerId())
                    .map(ServerPlayer::name)
                    .orElse(state.playerId().toString());
            identities.add(new MatchAnalyzerRecorder.PlayerIdentity(state.playerId(), name));
            if (state.team() == GameTeam.CT) {
                ctIds.add(state.playerId());
            } else if (state.team() == GameTeam.T) {
                tIds.add(state.playerId());
            }
        }
        final java.nio.file.Path serverDir = java.nio.file.Path.of("").toAbsolutePath().normalize();
        arena.analyzer(new MatchAnalyzerRecorder(
                settings,
                serverDir,
                arena.name(),
                arena.config().map().displayName(),
                identities,
                ctIds,
                tIds,
                this.plugin.logger()));
    }

    private void finalizeAnalyzer(final ArenaRuntime arena, final boolean aborted) {
        final MatchAnalyzerRecorder recorder = arena.analyzer();
        if (recorder == null) {
            return;
        }
        arena.analyzer(null);
        final String winner = arena.finalWinner() == null ? null
                : (arena.finalWinner() == GameTeam.CT ? "ct" : "t");
        recorder.finalizeMatch(aborted, winner, arena.ctWins(), arena.tWins());
    }

    private void trackHealthIncreases(final ArenaRuntime arena) {
        final MatchAnalyzerRecorder recorder = arena.analyzer();
        if (recorder == null) {
            return;
        }
        for (final PlayerMatchState state : arena.players().values()) {
            if (!state.alive()) {
                continue;
            }
            Sponge.server().player(state.playerId()).ifPresent(player -> {
                final double current = player.health().get();
                final double previous = state.lastTrackedHealth();
                if (!Double.isNaN(previous) && current > previous + 0.01) {
                    recorder.recordHealth(player.uniqueId(), current - previous, current);
                }
                state.lastTrackedHealth(current);
            });
        }
    }

    private void recordAnalyzerExtraAction(
            final MatchAnalyzerRecorder recorder,
            final ExtraGameActionEvent event
    ) {
        switch (event.type()) {
            case GUN_FIRED -> {
                if (event.actorId() == null) {
                    return;
                }
                Sponge.server().player(event.actorId()).ifPresent(player -> {
                    final org.spongepowered.math.vector.Vector3d pos = player.position();
                    final org.spongepowered.math.vector.Vector3d rot = player.headRotation().get();
                    final String itemId = event.itemOrWeaponId() != null
                            ? event.itemOrWeaponId() : "tacz:modern_kinetic_gun";
                    final String detail = event.attributes().get("detail");
                    recorder.recordGunFire(
                            event.actorId(),
                            new MatchAnalyzerRecorder.ItemDescriptor(itemId, detail),
                            pos.x(), pos.y(), pos.z(),
                            rot.y(), rot.x());
                });
            }
            case SMOKE_DEPLOYED -> recorder.recordUtility(
                    "smoke",
                    event.actorId(),
                    event.hasPosition() ? new double[] { event.x(), event.y(), event.z() } : null,
                    event.durationMs());
            case SMOKE_CLEARED -> recorder.recordUtility(
                    "smoke_clear",
                    event.actorId(),
                    event.hasPosition() ? new double[] { event.x(), event.y(), event.z() } : null,
                    0L);
            case FLASHBANG_DETONATED -> recorder.recordUtility(
                    "flash",
                    event.actorId(),
                    event.hasPosition() ? new double[] { event.x(), event.y(), event.z() } : null,
                    event.durationMs());
            case HE_GRENADE_DETONATED -> recorder.recordUtility(
                    "he",
                    event.actorId(),
                    event.hasPosition() ? new double[] { event.x(), event.y(), event.z() } : null,
                    0L);
            case INCENDIARY_DEPLOYED -> recorder.recordUtility(
                    "incendiary",
                    event.actorId(),
                    event.hasPosition() ? new double[] { event.x(), event.y(), event.z() } : null,
                    event.durationMs());
            case PLAYER_FLASHED -> {
                if (event.targetId() == null) {
                    return;
                }
                recorder.recordFlashed(
                        event.actorId(),
                        event.targetId(),
                        event.durationMs());
            }
            case ITEM_DISAPPEARED -> {
                if (event.itemOrWeaponId() == null || event.itemOrWeaponId().isBlank()) {
                    return;
                }
                int count = 1;
                final String countStr = event.attributes().get("count");
                if (countStr != null) {
                    try {
                        count = Math.max(1, Integer.parseInt(countStr));
                    } catch (final NumberFormatException ignored) {
                    }
                }
                final MatchAnalyzerRecorder.ItemDescriptor desc =
                        new MatchAnalyzerRecorder.ItemDescriptor(
                                event.itemOrWeaponId(),
                                event.attributes().get("detail"));
                recorder.recordItemDisappeared(
                        count,
                        desc,
                        event.attributes().get("cause"),
                        event.actorId(),
                        event.hasPosition()
                                ? new double[] { event.x(), event.y(), event.z() }
                                : null);
            }
            default -> {
            }
        }
    }

    private String analyzerDamageCause(
            final ArenaRuntime arena,
            final DamageInfo info,
            final ServerPlayer attacker
    ) {
        if (this.c4ExplodingArenas.contains(arena.name())) {
            return "c4";
        }
        if (info != null && info.explosion()) {
            return "explosion";
        }
        if (attacker != null || (info != null && info.attackerId() != null)) {
            return "direct";
        }
        return "environment";
    }

    private static String formatAnalyzerDamage(final double amount, final HitZone zone) {
        final double rounded = Math.round(amount * 10.0) / 10.0;
        final String num = rounded == Math.rint(rounded)
                ? Long.toString((long) rounded)
                : Double.toString(rounded);
        if (zone == null || zone == HitZone.UNKNOWN) {
            return num;
        }
        final String suffix = switch (zone) {
            case HEAD -> "head";
            case BODY -> "body";
            case LIMB -> "limb";
            case UNKNOWN -> "";
        };
        return suffix.isEmpty() ? num : num + "@" + suffix;
    }

    private static String analyzerWinReason(final RoundEndReason reason) {
        return switch (reason) {
            case ELIMINATION, CT_ELIMINATED_AFTER_PLANT -> "elimination";
            case C4_EXPLODED -> "c4_exploded";
            case C4_DEFUSED -> "c4_defused";
            case TIME_EXPIRED -> "time_expired";
            default -> reason.name().toLowerCase(java.util.Locale.ROOT);
        };
    }

    private static MatchAnalyzerRecorder.ItemDescriptor analyzerWeaponDescriptor(
            final ServerPlayer attacker,
            final DamageInfo info,
            final String cause
    ) {
        final String detail = info == null ? null : info.weaponId();
        final MatchAnalyzerRecorder.ItemDescriptor handDesc = attacker == null ? null
                : describeItemStack(attacker.itemInHand(
                        org.spongepowered.api.data.type.HandTypes.MAIN_HAND));
        if (detail != null && !detail.isBlank()) {
            return new MatchAnalyzerRecorder.ItemDescriptor(
                    handDesc != null ? handDesc.item() : "tacz:modern_kinetic_gun", detail);
        }
        if ("direct".equals(cause) && handDesc != null) {
            return handDesc;
        }
        return null;
    }

    private static MatchAnalyzerRecorder.ItemDescriptor describeItemStack(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        final String itemId = stack.type()
                .findKey(org.spongepowered.api.registry.RegistryTypes.ITEM_TYPE)
                .map(Object::toString)
                .orElse(null);
        if (itemId == null) {
            return null;
        }
        final String detail = PlatformSpecializedRegistry.itemDetailId(stack).orElse(null);
        return new MatchAnalyzerRecorder.ItemDescriptor(itemId, detail);
    }

    private static double[] playerPos(final ServerPlayer player) {
        final org.spongepowered.math.vector.Vector3d p = player.position();
        return new double[] { p.x(), p.y(), p.z() };
    }

    private static String rootMessage(final Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
