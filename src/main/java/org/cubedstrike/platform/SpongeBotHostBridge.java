// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.platform;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.bot.ActiveSmokeSnapshot;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotActionResult;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.api.bot.C4BotSnapshot;
import org.cubedstrike.api.bot.ShopCatalogItem;
import org.cubedstrike.config.ArenaConfig;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.cubedstrike.config.LocationPoint;
import org.cubedstrike.config.ShopDefinition;
import org.cubedstrike.config.ShopEntry;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.ArenaStatus;
import org.cubedstrike.game.C4State;
import org.cubedstrike.game.GameManager;
import org.cubedstrike.game.GamePhase;
import org.cubedstrike.game.GameTeam;
import org.cubedstrike.game.PlayerMatchState;
import org.cubedstrike.item.InventoryService;
import org.cubedstrike.shop.ShopMenuService;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.data.Keys;
import org.spongepowered.api.entity.Entity;
import org.spongepowered.api.entity.Item;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.Cause;
import org.spongepowered.api.event.EventContext;
import org.spongepowered.api.event.SpongeEventFactory;
import org.spongepowered.api.network.ServerSideConnection;
import org.spongepowered.api.profile.GameProfile;
import org.spongepowered.math.vector.Vector3d;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Sponge host implementation of {@link BotHostBridge}.
 */
public final class SpongeBotHostBridge implements BotHostBridge {
    private final CubedStrikeConfigStore configs;
    private final GameManager games;
    private final InventoryService inventories;
    private final java.util.Map<String, UUID> droppedC4Ids = new java.util.HashMap<>();

    public SpongeBotHostBridge(
            final CubedStrikeConfigStore configs,
            final GameManager games,
            final InventoryService inventories
    ) {
        this.configs = configs;
        this.games = games;
        this.inventories = inventories;
    }

    @Override
    public List<String> listEnabledArenas() {
        final List<String> result = new ArrayList<>();
        for (final ArenaRuntime arena : this.games.arenas().values()) {
            if (arena.status() == ArenaStatus.AVAILABLE) {
                result.add(arena.name());
            }
        }
        return List.copyOf(result);
    }

    @Override
    public List<String> listAllArenas() {
        return List.copyOf(this.games.arenas().keySet());
    }

    @Override
    public Optional<ArenaBotSnapshot> arenaSnapshot(final String arenaName) {
        if (arenaName == null || arenaName.isBlank()) {
            return Optional.empty();
        }
        final Optional<ArenaRuntime> opt = this.games.arena(arenaName);
        if (opt.isEmpty()) {
            return Optional.empty();
        }
        final ArenaRuntime arena = opt.get();
        final ArenaConfig config = arena.config();
        final List<BotPlayerSnapshot> players = new ArrayList<>(arena.players().size());
        for (final PlayerMatchState state : arena.players().values()) {
            players.add(this.snapshotPlayer(state));
        }

        final C4BotSnapshot c4Snapshot;
        final C4State planted = arena.c4();
        if (planted != null || arena.c4Carrier() != null || arena.phase() != GamePhase.LIVE) {
            this.droppedC4Ids.remove(config.map().dimension());
        }
        if (planted != null) {
            c4Snapshot = C4BotSnapshot.planted(
                    new BotPosition(
                            planted.blockPosition().x() + 0.5d,
                            planted.blockPosition().y(),
                            planted.blockPosition().z() + 0.5d),
                    arena.countdown());
        } else if (arena.c4Carrier() != null) {
            final BotPosition carrierPos = Sponge.server().player(arena.c4Carrier())
                    .map(p -> new BotPosition(p.position().x(), p.position().y(), p.position().z()))
                    .orElse(null);
            c4Snapshot = C4BotSnapshot.carried(arena.c4Carrier(), carrierPos);
        } else if (arena.phase() == GamePhase.LIVE) {
            final BotPosition droppedPos = this.findDroppedC4Position(config.map().dimension());
            c4Snapshot = droppedPos != null
                    ? new C4BotSnapshot(C4BotSnapshot.State.DROPPED, null, droppedPos, 0)
                    : C4BotSnapshot.none();
        } else {
            c4Snapshot = C4BotSnapshot.none();
        }

        return Optional.of(new ArenaBotSnapshot(
                arena.name(),
                config.map().dimension(),
                arena.status().name(),
                arena.phase().name(),
                arena.roundNumber(),
                arena.ctWins(),
                arena.tWins(),
                arena.countdown(),
                arena.shoppingRemaining(),
                this.configs.main().game().c4PlantRange(),
                toBotPosition(config.place().lobby()),
                toBotPositions(config.place().ctSpawns()),
                toBotPositions(config.place().tSpawns()),
                toBotPositions(config.place().c4Plants()),
                c4Snapshot,
                players
        ));
    }

    @Override
    public Optional<String> arenaOfPlayer(final UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        for (final ArenaRuntime arena : this.games.arenas().values()) {
            if (arena.players().containsKey(playerId)) {
                return Optional.of(arena.name());
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<BotPlayerSnapshot> playerSnapshot(final UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        for (final ArenaRuntime arena : this.games.arenas().values()) {
            final PlayerMatchState state = arena.player(playerId);
            if (state != null) {
                return Optional.of(this.snapshotPlayer(state));
            }
        }
        return Optional.empty();
    }

    @Override
    public List<ActiveSmokeSnapshot> activeSmokes(final String arenaName) {
        final Optional<ArenaRuntime> opt = this.games.arena(arenaName);
        if (opt.isEmpty()) {
            return List.of();
        }
        final long nowMs = System.currentTimeMillis();
        final List<ExtraGameActionEvent> events = opt.get().extraActions().activeSmokes(nowMs);
        if (events.isEmpty()) {
            return List.of();
        }
        final List<ActiveSmokeSnapshot> result = new ArrayList<>(events.size());
        for (final ExtraGameActionEvent event : events) {
            result.add(new ActiveSmokeSnapshot(
                    event.x(),
                    event.y(),
                    event.z(),
                    event.radius(),
                    event.timestampMs() + event.durationMs()));
        }
        return List.copyOf(result);
    }

    @Override
    public long remainingFlashMs(final UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        final long nowMs = System.currentTimeMillis();
        for (final ArenaRuntime arena : this.games.arenas().values()) {
            if (arena.players().containsKey(playerId)) {
                return arena.extraActions().remainingFlashMs(playerId, nowMs);
            }
        }
        return 0L;
    }

    @Override
    public boolean hasPermission(final UUID playerId, final String permissionNode) {
        return org.cubedstrike.command.CommandPermissionGate
                .hasAdminPermission(playerId, permissionNode);
    }

    @Override
    public void prepareBotLogin(final UUID botId, final String botName) {
        if (botId == null || botName == null || botName.isBlank()) {
            return;
        }
        final GameProfile profile = GameProfile.of(botId, botName);
        final InetSocketAddress dummyAddr = InetSocketAddress.createUnresolved("127.0.0.1", 0);
        final ServerSideConnection dummyConn = (ServerSideConnection) Proxy.newProxyInstance(
                ServerSideConnection.class.getClassLoader(),
                new Class<?>[]{ServerSideConnection.class},
                (proxy, method, args) -> {
                    final String m = method.getName();
                    if ("profile".equals(m)) {
                        return profile;
                    }
                    if ("address".equals(m) || "virtualHost".equals(m)) {
                        return dummyAddr;
                    }
                    if ("isActive".equals(m)) {
                        return true;
                    }
                    if ("toString".equals(m)) {
                        return "BotAuthConnection[" + botName + "]";
                    }
                    if ("hashCode".equals(m)) {
                        return botId.hashCode();
                    }
                    if ("equals".equals(m)) {
                        return proxy == args[0];
                    }
                    final Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret == int.class) {
                        return 0;
                    }
                    if (ret == long.class) {
                        return 0L;
                    }
                    if (ret == Optional.class) {
                        return Optional.empty();
                    }
                    return null;
                });
        final Cause cause = Cause.of(EventContext.empty(), dummyConn);
        Sponge.eventManager().post(SpongeEventFactory.createServerSideConnectionEventAuth(
                cause, Component.empty(), Component.empty(), dummyConn, profile));
    }

    @Override
    public BotActionResult joinArena(
            final UUID botId,
            final String arenaName,
            final String preferredTeam
    ) {
        final Optional<ServerPlayer> playerOpt = Sponge.server().player(botId);
        if (playerOpt.isEmpty()) {
            return BotActionResult.fail("Bot 玩家未在线。");
        }
        final ServerPlayer player = playerOpt.get();
        final Optional<String> error = this.games.join(player, arenaName);
        if (error.isPresent()) {
            return BotActionResult.fail(error.get());
        }
        if (preferredTeam != null && !preferredTeam.isBlank()) {
            final String upper = preferredTeam.trim().toUpperCase(Locale.ROOT);
            final GameTeam pref = "CT".equals(upper) ? GameTeam.CT
                    : "T".equals(upper) ? GameTeam.T : null;
            this.games.arena(arenaName).ifPresent(arena -> {
                final PlayerMatchState state = arena.player(botId);
                if (state != null && arena.phase() == GamePhase.LOBBY) {
                    state.preferredTeam(pref);
                    this.inventories.giveTeamSelector(player, pref);
                }
            });
        }
        return BotActionResult.ok("joined");
    }

    @Override
    public BotActionResult leaveArena(final UUID botId) {
        final Optional<ServerPlayer> playerOpt = Sponge.server().player(botId);
        if (playerOpt.isEmpty()) {
            this.games.disconnect(botId);
            return BotActionResult.ok("disconnected");
        }
        // Pass disconnected=true because the bot is immediately removed from PlayerList;
        // avoids scheduling an async teleportOut that fails on the already-removed bot.
        final Optional<String> error = this.games.leave(playerOpt.get(), true);
        return error.map(BotActionResult::fail).orElseGet(() -> BotActionResult.ok("left"));
    }

    @Override
    public BotActionResult purchaseItem(final UUID botId, final String shopEntryId) {
        if (botId == null || shopEntryId == null || shopEntryId.isBlank()) {
            return BotActionResult.fail("参数无效。");
        }
        final Optional<ServerPlayer> playerOpt = Sponge.server().player(botId);
        if (playerOpt.isEmpty()) {
            return BotActionResult.fail("Bot 未在线。");
        }
        final ServerPlayer player = playerOpt.get();
        final Optional<ArenaRuntime> arenaOpt = this.games.arenaFor(player);
        if (arenaOpt.isEmpty()) {
            return BotActionResult.fail("Bot 不在竞技场中。");
        }
        final ArenaRuntime arena = arenaOpt.get();
        final ShopDefinition product = this.configs.shops().values().stream()
                .filter(def -> def.fileName().equalsIgnoreCase(shopEntryId)
                        || def.name().equalsIgnoreCase(shopEntryId))
                .findFirst()
                .orElse(null);
        if (product == null) {
            return BotActionResult.fail("商品不存在: " + shopEntryId);
        }
        final ShopMenuService.PurchaseGate gate = new ShopMenuService.PurchaseGate() {
            @Override
            public Optional<String> check(final ServerPlayer target, final ArenaRuntime a) {
                return SpongeBotHostBridge.this.games.canShop(target, a);
            }

            @Override
            public ArenaRuntime arena(final String name) {
                return SpongeBotHostBridge.this.games.arena(name).orElse(null);
            }
        };
        final Optional<String> error =
                this.games.shopMenus().purchaseDirect(player, arena, product, gate);
        return error.map(BotActionResult::fail).orElseGet(() -> BotActionResult.ok(product.name()));
    }

    @Override
    public List<ShopCatalogItem> availableShopItems(final UUID botId) {
        final Optional<ServerPlayer> playerOpt = Sponge.server().player(botId);
        if (playerOpt.isEmpty()) {
            return List.of();
        }
        final ServerPlayer player = playerOpt.get();
        final Optional<ArenaRuntime> arenaOpt = this.games.arenaFor(player);
        if (arenaOpt.isEmpty()) {
            return List.of();
        }
        final PlayerMatchState state = arenaOpt.get().player(botId);
        final int money = state == null ? 0 : state.money();
        final List<ShopCatalogItem> items = new ArrayList<>();
        for (final ShopDefinition def : this.configs.shops().values()) {
            final ShopEntry primary = def.items().getFirst();
            final String detailId = ShopMenuService.extractItemDetail(primary.component());
            items.add(new ShopCatalogItem(
                    def.fileName(),
                    def.name(),
                    primary.inventoryType().name(),
                    def.cost(),
                    primary.gotItem(),
                    detailId == null ? "" : detailId,
                    money >= def.cost()));
        }
        return List.copyOf(items);
    }

    @Override
    public void sendTeamRadio(final UUID botId, final String message) {
        if (botId == null || message == null || message.isBlank()) {
            return;
        }
        final Optional<ServerPlayer> senderOpt = Sponge.server().player(botId);
        if (senderOpt.isEmpty()) {
            return;
        }
        final ServerPlayer sender = senderOpt.get();
        final Optional<ArenaRuntime> arenaOpt = this.games.arenaFor(sender);
        if (arenaOpt.isEmpty()) {
            return;
        }
        final ArenaRuntime arena = arenaOpt.get();
        final PlayerMatchState senderState = arena.player(botId);
        if (senderState == null || senderState.team() == null) {
            return;
        }
        final NamedTextColor teamColor = senderState.team() == GameTeam.CT
                ? NamedTextColor.AQUA : NamedTextColor.RED;
        final Component formatted = Component.text(
                "[" + senderState.team().name() + " 无线电] " + sender.name() + ": " + message,
                teamColor);
        for (final PlayerMatchState teammate : arena.teamPlayers(senderState.team())) {
            Sponge.server().player(teammate.playerId()).ifPresent(p -> p.sendMessage(formatted));
        }
    }

    private BotPlayerSnapshot snapshotPlayer(final PlayerMatchState state) {
        final Optional<ServerPlayer> online = Sponge.server().player(state.playerId());
        final String name = online.map(ServerPlayer::name)
                .orElse(state.playerId().toString());
        final double x;
        final double y;
        final double z;
        final float yaw;
        final float pitch;
        final boolean sneaking;
        if (online.isPresent()) {
            final ServerPlayer p = online.get();
            final Vector3d pos = p.position();
            final Vector3d rot = p.rotation();
            x = pos.x();
            y = pos.y();
            z = pos.z();
            pitch = (float) rot.x();
            yaw = (float) rot.y();
            sneaking = p.get(Keys.IS_SNEAKING).orElse(false);
        } else {
            x = 0.0d;
            y = 0.0d;
            z = 0.0d;
            yaw = 0.0f;
            pitch = 0.0f;
            sneaking = false;
        }
        return new BotPlayerSnapshot(
                state.playerId(),
                name,
                state.team() == null ? "NONE" : state.team().name(),
                state.alive(),
                !state.alive(),
                state.connected() && online.isPresent(),
                state.money(),
                x, y, z, yaw, pitch, sneaking
        );
    }

    private BotPosition findDroppedC4Position(final String dimensionKey) {
        if (dimensionKey == null || dimensionKey.isBlank()) {
            return null;
        }
        try {
            final ResourceKey key = ResourceKey.resolve(dimensionKey);
            final Optional<org.spongepowered.api.world.server.ServerWorld> worldOpt =
                    Sponge.server().worldManager().world(key);
            if (worldOpt.isEmpty()) {
                return null;
            }
            final UUID cached = this.droppedC4Ids.get(dimensionKey);
            if (cached != null) {
                final Entity entity = worldOpt.get().entity(cached).orElse(null);
                if (entity instanceof Item item && item.get(Keys.ITEM_STACK_SNAPSHOT)
                        .filter(this.inventories::isC4).isPresent()) {
                    final Vector3d pos = item.position();
                    return new BotPosition(pos.x(), pos.y(), pos.z());
                }
                this.droppedC4Ids.remove(dimensionKey);
            }
            for (final Entity entity : worldOpt.get().entities()) {
                if (entity instanceof Item item && item.get(Keys.ITEM_STACK_SNAPSHOT)
                        .filter(this.inventories::isC4).isPresent()) {
                    this.droppedC4Ids.put(dimensionKey, item.uniqueId());
                    final Vector3d pos = item.position();
                    return new BotPosition(pos.x(), pos.y(), pos.z());
                }
            }
        } catch (final Throwable ignored) {
        }
        return null;
    }

    private static BotPosition toBotPosition(final LocationPoint point) {
        return point == null ? null : new BotPosition(point.x(), point.y(), point.z());
    }

    private static List<BotPosition> toBotPositions(final List<LocationPoint> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        final List<BotPosition> result = new ArrayList<>(points.size());
        for (final LocationPoint p : points) {
            result.add(new BotPosition(p.x(), p.y(), p.z()));
        }
        return List.copyOf(result);
    }
}
