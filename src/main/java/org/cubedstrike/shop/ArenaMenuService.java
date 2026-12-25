// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.shop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.command.CommandPermissionGate;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.ArenaStatus;
import org.cubedstrike.game.GameManager;
import org.cubedstrike.game.GamePhase;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.data.Keys;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.item.inventory.container.ClickContainerEvent;
import org.spongepowered.api.event.item.inventory.container.InteractContainerEvent;
import org.spongepowered.api.item.ItemTypes;
import org.spongepowered.api.item.inventory.Container;
import org.spongepowered.api.item.inventory.ContainerTypes;
import org.spongepowered.api.item.inventory.Inventory;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.Slot;
import org.spongepowered.api.item.inventory.type.ViewableInventory;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.plugin.PluginContainer;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code /cs gui} 的竞技场选择菜单。
 *
 * <p>菜单是插件持有的 {@link ViewableInventory}，因此：
 * <ul>
 *   <li>会话按菜单清单实例保存，点击时用 {@code container.viewed()} 反查；
 *       不能依赖 {@code UNIQUE_ID}（不一定暴露）。</li>
 *   <li>槽位归属用 {@code Slot#viewedSlot().parent()} 判断，玩家背包槽位
 *       不会被误判成菜单槽位。</li>
 *   <li>菜单里的点击一律取消，否则展示物会被拿进玩家背包。</li>
 * </ul>
 */
public final class ArenaMenuService {
    private final PluginContainer plugin;
    private final GameManager games;
    private final Map<Inventory, Session> menus = new IdentityHashMap<>();

    public ArenaMenuService(final PluginContainer plugin, final GameManager games) {
        this.plugin = plugin;
        this.games = games;
    }

    public void open(final ServerPlayer player) {
        final ViewableInventory.Custom menu = ViewableInventory.builder()
                .type(ContainerTypes.GENERIC_9X6)
                .completeStructure()
                .plugin(this.plugin)
                .identity(UUID.randomUUID())
                .build();
        menu.offer(Keys.DISPLAY_NAME, Component.text("竞技场菜单"));
        final Map<Integer, SlotAction> slots = new HashMap<>();
        final boolean showSpectate = this.games.spectatorGuiEnabled();
        final List<ArenaRuntime> joinable = this.games.arenas().values().stream()
                .filter(arena -> arena.config().map().enabled())
                .filter(arena -> arena.phase() == GamePhase.LOBBY)
                .filter(arena -> arena.status() == ArenaStatus.AVAILABLE
                        || arena.status() == ArenaStatus.IN_GAME)
                .toList();
        int slot = 0;
        for (final ArenaRuntime arena : joinable) {
            if (slot >= 54) {
                break;
            }
            final ItemStack item = ItemStack.of(ItemTypes.COMPASS);
            item.offer(Keys.CUSTOM_NAME, Component.text(
                    arena.config().map().displayName(), NamedTextColor.AQUA));
            item.offer(Keys.LORE, List.of(
                    Component.text("玩家: " + arena.players().size() + "/"
                            + arena.config().rule().maxPlayer()),
                    Component.text("点击加入", NamedTextColor.GREEN)));
            menu.set(slot, item);
            slots.put(slot, new SlotAction(arena.name(), false));
            slot++;
        }
        if (showSpectate && slot < 54) {
            final List<ArenaRuntime> spectatable = this.games.arenas().values().stream()
                    .filter(arena -> arena.config().map().enabled())
                    .filter(arena -> arena.isPlaying() || arena.phase() == GamePhase.FINAL)
                    .filter(arena -> arena.status() == ArenaStatus.IN_GAME
                            || arena.status() == ArenaStatus.AVAILABLE)
                    .toList();
            for (final ArenaRuntime arena : spectatable) {
                if (slot >= 54) {
                    break;
                }
                final ItemStack item = ItemStack.of(ItemTypes.ENDER_EYE);
                item.offer(Keys.CUSTOM_NAME, Component.text(
                        arena.config().map().displayName() + " (进行中)",
                        NamedTextColor.GOLD));
                item.offer(Keys.LORE, List.of(
                        Component.text("玩家: " + arena.players().size() + "/"
                                + arena.config().rule().maxPlayer()
                                + " | 旁观: " + arena.spectators().size()),
                        Component.text("比分: CT " + arena.ctWins() + " : "
                                + arena.tWins() + " T", NamedTextColor.GRAY),
                        Component.text("点击旁观", NamedTextColor.YELLOW)));
                menu.set(slot, item);
                slots.put(slot, new SlotAction(arena.name(), true));
                slot++;
            }
        }
        // openInventory 返回的容器就是玩家随后打开的实例，用于识别事件容器。
        // 标题必须通过带 displayName 的重载传入：ViewableCustomInventory 的
        // getDisplayName() 固定返回 "ViewableCustomInventory"。
        final Container container = player.openInventory(menu,
                Component.text("竞技场菜单")).orElse(null);
        this.menus.put(menu, new Session(player.uniqueId(),
                Map.copyOf(slots), menu, container));
    }

    public void click(final ClickContainerEvent event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player == null) {
            return;
        }
        final Session session = this.sessionFor(player, event.container());
        if (session == null) {
            return;
        }
        // 菜单内点击全部取消：既防止展示物被拿进背包，也避免拖动。
        event.setCancelled(true);
        final Optional<Slot> slot = event.slot();
        if (slot.isEmpty()) {
            return;
        }
        if (event instanceof ClickContainerEvent.Drop
                || event instanceof ClickContainerEvent.Drag
                || event instanceof ClickContainerEvent.Double) {
            this.plugin.logger().info("[gui] {} ignored {}", player.name(),
                    event.getClass().getSimpleName());
            return;
        }
        final int index = slot.get().get(Keys.SLOT_INDEX).orElse(-1);
        // 9x6 菜单占 0..53，玩家背包槽位从 54 开始；用编号区分即可，
        // 不能依赖 viewedSlot().parent() 的实例相等（可能是包装对象）。
        if (index < 0 || index >= 54) {
            this.plugin.logger().info("[gui] {} clicked player inventory slot {}",
                    player.name(), index);
            return;
        }
        final SlotAction action = session.slots().get(index);
        this.plugin.logger().info("[gui] {} clicked slot {} -> {} (session={})",
                player.name(), index, action, session.playerId());
        if (action == null) {
            return;
        }
        final String requiredPermission = action.spectate() ? "cs.spectate" : "cs.join";
        try {
            CommandPermissionGate.requireUser(event.cause(), requiredPermission);
        } catch (final IllegalStateException error) {
            this.plugin.logger().info("[gui] {} denied: {}", player.name(),
                    error.getMessage());
            player.sendMessage(Component.text(error.getMessage(), NamedTextColor.RED));
            return;
        }
        // 点击事件处理期间原版禁止关闭容器（"Closing it must be delayed!"），
        // 因此延后 1 tick 再关菜单并加入或旁观竞技场。
        this.menus.remove(session.menu());
        Sponge.server().scheduler().submit(Task.builder()
                .plugin(this.plugin)
                .delay(Ticks.single())
                .execute(() -> {
                    final ServerPlayer current =
                            Sponge.server().player(player.uniqueId()).orElse(null);
                    if (current == null) {
                        return;
                    }
                    current.closeInventory();
                    final Optional<String> failure = action.spectate()
                            ? this.games.spectate(current, action.arenaName())
                            : this.games.join(current, action.arenaName());
                    this.plugin.logger().info("[gui] {} {} {} -> {}",
                            current.name(), action.spectate() ? "spectate" : "join",
                            action.arenaName(), failure.orElse("ok"));
                    failure.ifPresent(message -> current.sendMessage(
                            Component.text(message, NamedTextColor.RED)));
                })
                .build());
    }

    /** 判断事件容器是不是该玩家的竞技场菜单，并返回对应会话。 */
    private Session sessionFor(final ServerPlayer player, final Container container) {
        if (this.menus.isEmpty()) {
            return null;
        }
        for (final Inventory viewed : container.viewed()) {
            final Session candidate = this.menus.get(viewed);
            if (candidate != null
                    && candidate.playerId().equals(player.uniqueId())) {
                return candidate;
            }
        }
        // 容器实现包装了清单时，退回比对打开时拿到的容器实例。
        for (final Session candidate : this.menus.values()) {
            if (candidate.playerId().equals(player.uniqueId())
                    && candidate.container() == container) {
                return candidate;
            }
        }
        return null;
    }

    public void close(final InteractContainerEvent.Close event) {
        for (final Inventory viewed : event.container().viewed()) {
            this.menus.remove(viewed);
        }
    }

    private record SlotAction(String arenaName, boolean spectate) {
    }

    private record Session(UUID playerId, Map<Integer, SlotAction> slots,
            ViewableInventory.Custom menu, Container container) {
    }
}
