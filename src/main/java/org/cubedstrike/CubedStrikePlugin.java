// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike;

import com.google.inject.Inject;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.damage.DamageEventHandler;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.DamageResult;
import org.cubedstrike.api.damage.DeathInfo;
import org.cubedstrike.command.CsCommand;
import org.cubedstrike.command.ShoutCommand;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.cubedstrike.game.GameManager;
import org.cubedstrike.item.InventoryService;
import org.cubedstrike.item.ItemFactory;
import org.cubedstrike.listener.GameEventListener;
import org.cubedstrike.map.ArenaMapService;
import org.cubedstrike.platform.NoOpExtraGameActionProvider;
import org.cubedstrike.platform.SpongeArenaCleanupProvider;
import org.cubedstrike.platform.SpongeBotHostBridge;
import org.cubedstrike.platform.SpongeCombatActionGuard;
import org.cubedstrike.platform.SpongeDamageInfoProvider;
import org.cubedstrike.platform.SpongeItemCreationProvider;
import org.spongepowered.api.Server;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.config.ConfigDir;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.lifecycle.RegisterCommandEvent;
import org.spongepowered.api.event.lifecycle.RegisterDataEvent;
import org.spongepowered.api.event.lifecycle.StartedEngineEvent;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.service.permission.PermissionService;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.plugin.PluginContainer;
import org.spongepowered.plugin.builtin.jvm.Plugin;

import java.io.IOException;
import java.nio.file.Path;

/**
 * CubedStrike plugin entry point.
 */
@Plugin("cubedstrike")
public final class CubedStrikePlugin {
    private final PluginContainer plugin;
    private final CubedStrikeConfigStore configs;
    private final ItemFactory items;
    private final InventoryService inventories;
    private final ArenaMapService maps;
    private final GameManager games;
    private final GameEventListener listener;
    private final SpongeDamageInfoProvider spongeDamageProvider;
    private final SpongeItemCreationProvider spongeItemProvider;
    private final SpongeArenaCleanupProvider spongeCleanupProvider;
    private final SpongeCombatActionGuard spongeCombatGuard;
    private final NoOpExtraGameActionProvider noOpExtraActionProvider;
    private final CsCommand csCommand;
    private final ShoutCommand shoutCommand;

    @Inject
    public CubedStrikePlugin(final PluginContainer plugin,
            @ConfigDir(sharedRoot = true) final Path configRoot) {
        this.plugin = plugin;
        this.configs = new CubedStrikeConfigStore(
                configRoot.resolve("cs-sponge"), plugin.logger());
        try {
            this.configs.initialize();
        } catch (final IOException error) {
            throw new IllegalStateException("Could not initialize CubedStrike config", error);
        } catch (final RuntimeException error) {
            // 主配置写错时只报错并用内置默认值继续加载，便于管理员进服修改。
            plugin.logger().error(
                    "CubedStrike 主配置无效，暂用内置默认值运行: {}", error.getMessage());
            this.configs.useBuiltInDefaults();
        }
        this.items = new ItemFactory(plugin);
        this.inventories = new InventoryService(this.items);
        this.maps = new ArenaMapService(plugin, this.configs);
        this.games = new GameManager(plugin, this.configs, this.maps,
                this.items, this.inventories);
        this.csCommand = new CsCommand(plugin, this.configs, this.games, this.maps);
        this.shoutCommand = new ShoutCommand(this.games);
        this.listener = new GameEventListener(this.games, this.items,
                this.inventories, this.csCommand.menus());
        this.spongeDamageProvider = new SpongeDamageInfoProvider();
        this.spongeItemProvider = new SpongeItemCreationProvider(plugin);
        this.spongeCleanupProvider = new SpongeArenaCleanupProvider();
        this.spongeCombatGuard = new SpongeCombatActionGuard();
        this.noOpExtraActionProvider = new NoOpExtraGameActionProvider();
        PlatformSpecializedRegistry.setDamageHandler(new DamageEventHandler() {
            @Override
            public DamageResult onDamage(final DamageInfo info) {
                return CubedStrikePlugin.this.games.handleDamage(info);
            }

            @Override
            public void onDeath(final DeathInfo info) {
                CubedStrikePlugin.this.games.handleDeath(info);
            }
        });
        PlatformSpecializedRegistry.setCombatActionHandler(this.games::handleCombatAction);
        PlatformSpecializedRegistry.setExtraGameActionHandler(this.games::handleExtraGameAction);
        PlatformSpecializedRegistry.setBotHostBridge(
                new SpongeBotHostBridge(this.configs, this.games, this.inventories));
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                this.spongeDamageProvider,
                PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerItemCreationProvider(
                this.spongeItemProvider,
                PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerArenaCleanupProvider(
                this.spongeCleanupProvider,
                PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerCombatActionGuard(
                this.spongeCombatGuard,
                PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerExtraGameActionProvider(
                this.noOpExtraActionProvider,
                PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        // GameEventListener 不是插件主类，Sponge 不会自动注册它的 @Listener
        // 方法；不显式注册时伤害/死亡/物品交互/拾取/方块/重生等事件全部收不到。
        Sponge.eventManager().registerListeners(plugin, this.listener);
        Sponge.eventManager().registerListeners(plugin, this.spongeDamageProvider);
        Sponge.eventManager().registerListeners(plugin, this.spongeCombatGuard);
        plugin.logger().info("CubedStrike initialized; config={}",
                this.configs.directory());
    }

    @Listener
    public void registerData(final RegisterDataEvent event) {
        this.items.registerData(event);
    }

    @Listener
    public void registerCommands(final RegisterCommandEvent<Command.Raw> event) {
        event.register(this.plugin, this.csCommand, "cs", "cubedstrike");
        event.register(this.plugin, this.shoutCommand, "shout");
    }

    @Listener
    public void onServerStarted(final StartedEngineEvent<Server> event) {
        Sponge.server().scheduler().submit(Task.builder()
                .plugin(this.plugin)
                .delay(Ticks.of(20))
                .interval(Ticks.of(20))
                .execute(this.games::tick)
                .build());
        this.games.restoreEnabledArenas();
        this.registerPermissions();
        final String activeDamageProvider = PlatformSpecializedRegistry.activeDamageInfoProvider()
                .map(org.cubedstrike.api.damage.DamageInfoProvider::id)
                .orElse("none");
        final String activeItemProvider = PlatformSpecializedRegistry.activeItemCreationProvider()
                .map(org.cubedstrike.api.item.ItemCreationProvider::id)
                .orElse("none");
        final String activeCleanupProvider = PlatformSpecializedRegistry.activeArenaCleanupProvider()
                .map(org.cubedstrike.api.world.ArenaCleanupProvider::id)
                .orElse("none");
        final String activeCombatGuard = PlatformSpecializedRegistry.activeCombatActionGuard()
                .map(org.cubedstrike.api.combat.CombatActionGuard::id)
                .orElse("none");
        final String activeExtraActionProvider = PlatformSpecializedRegistry
                .activeExtraGameActionProvider()
                .map(org.cubedstrike.api.action.ExtraGameActionProvider::id)
                .orElse("none");
        this.plugin.logger().info(
                "CubedStrike ready with {} arena definitions, {} shop entries, "
                        + "activeDamageProvider={}, activeItemProvider={}, "
                        + "activeCleanupProvider={}, activeCombatGuard={}, "
                        + "activeExtraActionProvider={}",
                this.configs.arenas().size(), this.configs.shops().size(),
                activeDamageProvider, activeItemProvider,
                activeCleanupProvider, activeCombatGuard, activeExtraActionProvider);
    }

    @Listener
    public void onServerStopping(
            final org.spongepowered.api.event.lifecycle.StoppingEngineEvent<Server> event) {
        this.games.shutdownAnalyzers();
    }

    private void registerPermissions() {
        final PermissionService permissions =
                Sponge.server().serviceProvider().permissionService();
        for (final String node : java.util.List.of(
                "cs.join", "cs.spectate", "cs.leave", "cs.gui", "cs.shout",
                "cs.setuparena", "cs.enablearena", "cs.disablearena",
                "cs.rmarena", "cs.forcestart", "cs.reload",
                "csbot.bot_manage", "csbot.management", "csbot.brainlink")) {
            permissions.newDescriptionBuilder(this.plugin)
                    .id(node)
                    .description(net.kyori.adventure.text.Component.text(
                            "CubedStrike command permission: " + node))
                    .register();
        }
    }
}
