// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot;

import com.mojang.authlib.GameProfile;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.Level;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotActionResult;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.bot.ai.BotBrain;
import org.cubedstrike.bot.ai.BotDifficulty;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshManager;
import org.cubedstrike.bot.player.BotConnection;
import org.cubedstrike.bot.player.BotPacketListener;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.cubedstrike.bot.weapon.TaczWeaponAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Central lifecycle and tick manager for all active {@link CsBotPlayer} instances.
 */
public final class BotManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(BotManager.class);
    private static final List<String> NAME_POOL = List.of(
            "Bot_Alpha", "Bot_Bravo", "Bot_Charlie", "Bot_Delta", "Bot_Echo",
            "Bot_Foxtrot", "Bot_Golf", "Bot_Hotel", "Bot_India", "Bot_Juliet",
            "Bot_Kilo", "Bot_Lima", "Bot_Mike", "Bot_Nova", "Bot_Oscar"
    );

    public record ManagedBot(
            CsBotPlayer player,
            BotConnection connection,
            BotBrain brain,
            String arenaName
    ) {
    }

    private final NavMeshManager navMeshes;
    private final TaczWeaponAdapter weapons;
    private final Map<UUID, ManagedBot> bots = new LinkedHashMap<>();
    private final Set<UUID> navDebugViewers = ConcurrentHashMap.newKeySet();
    private final AtomicInteger nameCounter = new AtomicInteger(0);
    private int tickCounter;

    public BotManager(final Path configRoot) {
        this.navMeshes = new NavMeshManager(configRoot.resolve("nav"));
        this.weapons = new TaczWeaponAdapter();
    }

    public NavMeshManager navMeshes() {
        return this.navMeshes;
    }

    public Collection<ManagedBot> bots() {
        return Collections.unmodifiableCollection(this.bots.values());
    }

    public Optional<ManagedBot> findByName(final String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        for (final ManagedBot entry : this.bots.values()) {
            if (entry.player().getGameProfile().getName().equalsIgnoreCase(name)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public boolean toggleNavDebug(final UUID playerId) {
        if (this.navDebugViewers.contains(playerId)) {
            this.navDebugViewers.remove(playerId);
            return false;
        }
        this.navDebugViewers.add(playerId);
        return true;
    }

    public BotActionResult spawnBotInArena(
            final MinecraftServer server,
            final BotHostBridge bridge,
            final String arenaName,
            final String preferredTeam,
            final BotDifficulty difficulty
    ) {
        final Optional<ArenaBotSnapshot> snapOpt = bridge.arenaSnapshot(arenaName);
        if (snapOpt.isEmpty()) {
            return BotActionResult.fail("竞技场不存在: " + arenaName);
        }
        final ServerLevel overworld = server.overworld();
        final String botName = this.nextAvailableName(server);
        final UUID botId = UUID.nameUUIDFromBytes(
                ("CubedStrikeBot:" + botName).getBytes(StandardCharsets.UTF_8));
        final GameProfile profile = new GameProfile(botId, botName);

        final CsBotPlayer bot = new CsBotPlayer(server, overworld, profile);
        final BotConnection connection = new BotConnection();
        final CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);

        try {
            server.getPlayerList().placeNewPlayer(connection, bot, cookie);
            bot.connection = new BotPacketListener(
                    server, connection, bot, cookie,
                    disconnected -> this.removeBot(server, bridge, disconnected.getUUID()));
        } catch (final Throwable t) {
            LOGGER.error("Failed to place CsBotPlayer '{}' into PlayerList", botName, t);
            return BotActionResult.fail("生成假玩家失败: " + t.getMessage());
        }

        final BotActionResult joinRes = bridge.joinArena(botId, arenaName, preferredTeam);
        if (!joinRes.success()) {
            this.removeFromPlayerList(server, bot, connection);
            return joinRes;
        }

        final BotBrain brain = new BotBrain(bot, this.weapons, difficulty);
        this.bots.put(botId, new ManagedBot(bot, connection, brain, arenaName));
        LOGGER.info("Spawned CubedStrike Bot '{}' ({}) in arena '{}' [{}]",
                botName, botId, arenaName, difficulty);
        return BotActionResult.ok(botName);
    }

    public boolean removeBot(
            final MinecraftServer server,
            final BotHostBridge bridge,
            final UUID botId
    ) {
        final ManagedBot entry = this.bots.remove(botId);
        if (entry == null) {
            return false;
        }
        if (bridge != null) {
            try {
                bridge.leaveArena(botId);
            } catch (final Throwable ignored) {
            }
        }
        this.removeFromPlayerList(server, entry.player(), entry.connection());
        return true;
    }

    public int kickAllInArena(
            final MinecraftServer server,
            final BotHostBridge bridge,
            final String arenaName
    ) {
        final List<UUID> targets = new ArrayList<>();
        for (final ManagedBot entry : this.bots.values()) {
            if (arenaName == null || arenaName.isBlank()
                    || entry.arenaName().equalsIgnoreCase(arenaName)) {
                targets.add(entry.player().getUUID());
            }
        }
        int count = 0;
        for (final UUID id : targets) {
            if (this.removeBot(server, bridge, id)) {
                count++;
            }
        }
        return count;
    }

    public void shutdownAll(final MinecraftServer server, final BotHostBridge bridge) {
        this.kickAllInArena(server, bridge, null);
        this.navDebugViewers.clear();
    }

    public int setArenaDifficulty(final String arenaName, final BotDifficulty difficulty) {
        int updated = 0;
        for (final ManagedBot entry : this.bots.values()) {
            if (entry.arenaName().equalsIgnoreCase(arenaName)) {
                entry.brain().setDifficulty(difficulty);
                updated++;
            }
        }
        return updated;
    }

    public void onServerTick(final MinecraftServer server, final BotHostBridge bridge) {
        this.tickCounter++;

        if (!this.bots.isEmpty() && bridge != null) {
            final Map<String, ArenaBotSnapshot> snapshotCache = new HashMap<>();
            final List<UUID> staleBots = new ArrayList<>();

            for (final ManagedBot entry : this.bots.values()) {
                final CsBotPlayer bot = entry.player();
                if (bot.isRemoved()) {
                    staleBots.add(bot.getUUID());
                    continue;
                }
                final ArenaBotSnapshot snapshot = snapshotCache.computeIfAbsent(
                        entry.arenaName(),
                        name -> bridge.arenaSnapshot(name).orElse(null));
                final NavMesh navMesh = this.navMeshes.get(entry.arenaName()).orElse(null);
                try {
                    entry.brain().tick(bridge, snapshot, navMesh);
                } catch (final Throwable t) {
                    LOGGER.warn("Bot '{}' AI tick error: {}", bot.getGameProfile().getName(), t.getMessage());
                }
            }

            for (final UUID stale : staleBots) {
                this.removeBot(server, bridge, stale);
            }
        }

        // Render nav debug particles every 10 ticks for subscribed admins.
        if (this.tickCounter % 10 == 0 && !this.navDebugViewers.isEmpty() && bridge != null) {
            for (final UUID viewerId : this.navDebugViewers) {
                final ServerPlayer viewer = server.getPlayerList().getPlayer(viewerId);
                if (viewer == null) {
                    this.navDebugViewers.remove(viewerId);
                    continue;
                }
                final String dimKey = viewer.serverLevel().dimension().location().toString();
                for (final String arenaName : bridge.listEnabledArenas()) {
                    final Optional<ArenaBotSnapshot> snap = bridge.arenaSnapshot(arenaName);
                    if (snap.isPresent() && dimKey.equals(snap.get().worldKey())) {
                        this.navMeshes.get(arenaName)
                                .ifPresent(mesh -> this.navMeshes.renderDebugParticles(viewer, mesh));
                        break;
                    }
                }
            }
        }
    }

    public Optional<ServerLevel> resolveArenaLevel(
            final MinecraftServer server,
            final ArenaBotSnapshot snapshot
    ) {
        if (snapshot == null || snapshot.worldKey() == null || !snapshot.worldKey().contains(":")) {
            return Optional.empty();
        }
        final ResourceLocation id = ResourceLocation.tryParse(snapshot.worldKey());
        if (id == null) {
            return Optional.empty();
        }
        final ResourceKey<Level> key = ResourceKey.create(
                net.minecraft.core.registries.Registries.DIMENSION, id);
        return Optional.ofNullable(server.getLevel(key));
    }

    private void removeFromPlayerList(
            final MinecraftServer server,
            final CsBotPlayer bot,
            final BotConnection connection
    ) {
        try {
            bot.abortMining();
            bot.stopUsingMainHandItem();
            connection.closeBotConnection();
            server.getPlayerList().remove(bot);
        } catch (final Throwable t) {
            LOGGER.warn("Error removing bot '{}' from PlayerList: {}",
                    bot.getGameProfile().getName(), t.getMessage());
        }
    }

    private String nextAvailableName(final MinecraftServer server) {
        for (int attempt = 0; attempt < 64; attempt++) {
            final int idx = this.nameCounter.getAndIncrement();
            final String base = NAME_POOL.get(idx % NAME_POOL.size());
            final String candidate = idx < NAME_POOL.size() ? base : base + "_" + (idx / NAME_POOL.size());
            if (server.getPlayerList().getPlayerByName(candidate) == null) {
                return candidate;
            }
        }
        return "Bot_" + (System.currentTimeMillis() % 10000);
    }
}
