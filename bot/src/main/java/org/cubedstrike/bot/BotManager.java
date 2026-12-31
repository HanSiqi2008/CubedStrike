// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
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
import org.cubedstrike.bot.nav.editor.NavEditorManager;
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
    private final NavEditorManager navEditors;
    private final TaczWeaponAdapter weapons;
    private final Map<UUID, ManagedBot> bots = new LinkedHashMap<>();
    private final Map<UUID, Integer> pendingDespawnTicks = new HashMap<>();
    private final Map<String, HumanSignals> signals = new HashMap<>();
    private final Map<UUID, Integer> lastAiError = new HashMap<>();
    private final AtomicInteger nameCounter = new AtomicInteger(0);
    private volatile boolean brainlinkEnabled;

    public BotManager(final Path configRoot) {
        this.navMeshes = new NavMeshManager(configRoot.resolve("nav"));
        this.navEditors = new NavEditorManager(this.navMeshes);
        this.weapons = new TaczWeaponAdapter();
    }

    public NavMeshManager navMeshes() {
        return this.navMeshes;
    }

    public NavEditorManager navEditors() {
        return this.navEditors;
    }

    public Collection<ManagedBot> bots() {
        return Collections.unmodifiableCollection(this.bots.values());
    }

    public boolean isBrainlinkEnabled() {
        return this.brainlinkEnabled;
    }

    public void setBrainlinkEnabled(final boolean enabled) {
        this.brainlinkEnabled = enabled;
        if (!enabled) {
            for (final ManagedBot entry : this.bots.values()) {
                entry.brain().clearBrainlinkOverrides();
            }
        }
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
            bridge.prepareBotLogin(botId, botName);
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
        bot.setGameMode(net.minecraft.world.level.GameType.ADVENTURE);
        bot.getAbilities().invulnerable = false;
        bot.getAbilities().instabuild = false;
        bot.getAbilities().mayfly = false;
        bot.getAbilities().flying = false;

        final org.cubedstrike.bot.ai.BotPersonality balancedPersonality =
                this.pickBalancedPersonality(bridge, arenaName, botId);
        final BotBrain brain = new BotBrain(bot, this.weapons, difficulty, balancedPersonality);
        this.bots.put(botId, new ManagedBot(bot, connection, brain, arenaName));
        LOGGER.info("Spawned CubedStrike Bot '{}' ({}) in arena '{}' [{}/{}]",
                botName, botId, arenaName, difficulty, balancedPersonality.displayName());
        return BotActionResult.ok(botName);
    }

    /**
     * Picks a personality from the least-represented roles on the same team in this arena so
     * 5v5 teams stay balanced instead of one side randomly rolling 3 SNIPERs vs 3 BREACHERs.
     */
    private org.cubedstrike.bot.ai.BotPersonality pickBalancedPersonality(
            final BotHostBridge bridge,
            final String arenaName,
            final UUID newBotId
    ) {
        String myTeam = "";
        final Optional<ArenaBotSnapshot> snapOpt = bridge.arenaSnapshot(arenaName);
        if (snapOpt.isPresent()) {
            for (final org.cubedstrike.api.bot.BotPlayerSnapshot p : snapOpt.get().players()) {
                if (p.uuid().equals(newBotId)) {
                    myTeam = p.team();
                    break;
                }
            }
        }
        final Map<org.cubedstrike.bot.ai.BotPersonality, Integer> counts =
                new java.util.EnumMap<>(org.cubedstrike.bot.ai.BotPersonality.class);
        for (final org.cubedstrike.bot.ai.BotPersonality p : org.cubedstrike.bot.ai.BotPersonality.values()) {
            counts.put(p, 0);
        }
        if (snapOpt.isPresent() && !myTeam.isEmpty()) {
            final Map<UUID, String> teams = new HashMap<>();
            for (final org.cubedstrike.api.bot.BotPlayerSnapshot p : snapOpt.get().players()) {
                teams.put(p.uuid(), p.team());
            }
            for (final ManagedBot existing : this.bots.values()) {
                if (existing.arenaName().equalsIgnoreCase(arenaName)
                        && myTeam.equals(teams.get(existing.player().getUUID()))) {
                    counts.merge(existing.brain().personality(), 1, Integer::sum);
                }
            }
        }
        int minCount = Integer.MAX_VALUE;
        for (final int c : counts.values()) {
            if (c < minCount) {
                minCount = c;
            }
        }
        final List<org.cubedstrike.bot.ai.BotPersonality> least = new ArrayList<>();
        for (final Map.Entry<org.cubedstrike.bot.ai.BotPersonality, Integer> e : counts.entrySet()) {
            if (e.getValue() == minCount) {
                least.add(e.getKey());
            }
        }
        final java.util.Random rng = new java.util.Random(
                newBotId.getLeastSignificantBits() ^ System.nanoTime());
        return least.get(rng.nextInt(least.size()));
    }

    public boolean removeBot(
            final MinecraftServer server,
            final BotHostBridge bridge,
            final UUID botId
    ) {
        this.pendingDespawnTicks.remove(botId);
        this.lastAiError.remove(botId);
        final ManagedBot entry = this.bots.remove(botId);
        if (this.bots.isEmpty()) {
            this.signals.clear();
        }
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
        this.navEditors.shutdownAll(server);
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
        final boolean runsNormally = server.tickRateManager().runsNormally();
        if (runsNormally && !this.bots.isEmpty() && bridge != null) {
            final Map<String, ArenaBotSnapshot> snapshotCache = new HashMap<>();
            final List<UUID> staleBots = new ArrayList<>();
            final Map<UUID, ManagedBot> reboundBots = new HashMap<>();

            for (final ManagedBot entry : this.bots.values()) {
                CsBotPlayer bot = entry.player();
                // If the arena closed or removed the bot (e.g. match finished), wait until
                // GameManager's async teleportOut returns the bot to overworld (or 30 ticks)
                // before removing it from PlayerList so post-match cleanup never fails with
                // "Could not teleport Bot".
                final Optional<String> activeArena = bridge.arenaOfPlayer(bot.getUUID());
                if (activeArena.isEmpty()) {
                    final int waited = this.pendingDespawnTicks.merge(bot.getUUID(), 1, Integer::sum);
                    final boolean returnedToOverworld = bot.serverLevel() == server.overworld();
                    if (returnedToOverworld || waited >= 30 || bot.isRemoved()) {
                        staleBots.add(bot.getUUID());
                    }
                    continue;
                }
                this.pendingDespawnTicks.remove(bot.getUUID());
                // Simulate the client clicking "Respawn" (doImmediateRespawn) when a bot dies
                // inside an active match so CubedStrike transitions it into spectator mode
                // instead of treating the removed dead entity as a disconnect.
                if (bot.isDeadOrDying() || bot.isRemoved()) {
                    if (bot.connection != null) {
                        try {
                            bot.connection.handleClientCommand(new ServerboundClientCommandPacket(
                                    ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                            if (bot.connection.player instanceof CsBotPlayer fresh && fresh != bot) {
                                entry.brain().rebindPlayer(fresh);
                                reboundBots.put(fresh.getUUID(), new ManagedBot(
                                        fresh, entry.connection(), entry.brain(), entry.arenaName()));
                                bot = fresh;
                            }
                        } catch (final Throwable t) {
                            LOGGER.warn("Bot '{}' respawn error: {}",
                                    bot.getGameProfile().getName(), t.getMessage());
                        }
                    }
                    if (bot.isRemoved() || bot.isDeadOrDying()) {
                        continue;
                    }
                }
                try {
                    final ArenaBotSnapshot snapshot = snapshotCache.computeIfAbsent(activeArena.get(), name -> {
                        final ArenaBotSnapshot arena = bridge.arenaSnapshot(name).orElse(null);
                        if (arena != null && "LIVE".equals(arena.phase())) {
                            this.signals.computeIfAbsent(name, ignored -> new HumanSignals())
                                    .scan(server, arena);
                        } else {
                            this.signals.remove(name);
                        }
                        return arena;
                    });
                    final NavMesh navMesh = this.navMeshes.get(activeArena.get()).orElse(null);
                    entry.brain().tick(bridge, snapshot, navMesh);
                } catch (final Throwable t) {
                    final int now = server.getTickCount();
                    final Integer last = this.lastAiError.get(bot.getUUID());
                    if (last == null || now - last >= 100) {
                        this.lastAiError.put(bot.getUUID(), now);
                        LOGGER.warn("Bot '{}' AI tick error", bot.getGameProfile().getName(), t);
                    }
                }
            }

            this.signals.keySet().retainAll(snapshotCache.keySet());
            if (!reboundBots.isEmpty()) {
                this.bots.putAll(reboundBots);
            }
            for (final UUID stale : staleBots) {
                this.removeBot(server, bridge, stale);
            }
        }

        // Update interactive NavMesh editor displays, connection particles, and bot path debug view.
        this.navEditors.tick(server, bridge, this.bots.values());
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
