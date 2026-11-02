package org.cubedstrike.shop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.cubedstrike.config.ShopDefinition;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.GamePhase;
import org.cubedstrike.game.PlayerMatchState;
import org.cubedstrike.item.InventoryService;
import org.cubedstrike.item.ItemFactory;
import org.spongepowered.api.data.Keys;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.item.inventory.container.ClickContainerEvent;
import org.spongepowered.api.event.item.inventory.container.InteractContainerEvent;
import org.spongepowered.api.item.inventory.ContainerTypes;
import org.spongepowered.api.item.inventory.Inventory;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.ItemStackComparators;
import org.spongepowered.api.item.inventory.Slot;
import org.spongepowered.api.item.inventory.type.ViewableInventory;
import org.spongepowered.plugin.PluginContainer;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Chest-menu shop. The menu is a plugin-owned view inventory, so display items
 * cannot be extracted when a client sends multiple click variants quickly.
 */
public final class ShopMenuService {
    private final PluginContainer plugin;
    private final CubedStrikeConfigStore configs;
    private final ItemFactory items;
    private final InventoryService inventories;
    private final Map<UUID, MenuSession> sessions = new HashMap<>();

    public ShopMenuService(final PluginContainer plugin,
            final CubedStrikeConfigStore configs, final ItemFactory items,
            final InventoryService inventories) {
        this.plugin = plugin;
        this.configs = configs;
        this.items = items;
        this.inventories = inventories;
    }

    public Optional<String> open(final ServerPlayer player, final ArenaRuntime arena,
            final PurchaseGate gate) {
        final Optional<String> denied = gate.check(player, arena);
        if (denied.isPresent()) {
            return denied;
        }
        final ViewableInventory.Custom menu = ViewableInventory.builder()
                .type(ContainerTypes.GENERIC_9X6)
                .completeStructure()
                .plugin(this.plugin)
                .identity(UUID.randomUUID())
                .build();
        menu.offer(Keys.DISPLAY_NAME, Component.text("CubedStrike 商店"));
        final Map<Integer, ItemStack> displays = new HashMap<>();

        for (final ShopDefinition shop : this.configs.shops().values()) {
            final Optional<ItemStack> item = this.items.create(player,
                    shop.displayItem(), shop.displayComponent(), 1, null);
            if (item.isEmpty()) {
                this.plugin.logger().warn("Shop '{}' uses unavailable display item {}",
                        shop.name(), shop.displayItem());
                continue;
            }
            this.items.setDisplayMetadata(item.get(), shop.name(), shop.lore());
            menu.set(shop.menuSlot(), item.get());
            displays.put(shop.menuSlot(), item.get().copy());
        }
        // 会话按玩家保存：ViewableInventory 的 identity 不一定以 UNIQUE_ID
        // 键暴露，按菜单 UUID 查找会永远找不到会话。
        this.sessions.put(player.uniqueId(), new MenuSession(arena.name(), gate,
                Map.copyOf(displays), menu));
        player.openInventory(menu);
        return Optional.empty();
    }

    public void click(final ClickContainerEvent event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class).orElse(null);
        if (player == null) {
            return;
        }
        final MenuSession session = this.sessions.get(player.uniqueId());
        this.plugin.logger().info("[shop] click {} session={} slot={}", player.name(),
                session != null, event.slot().isPresent());
        if (session == null) {
            return;
        }
        event.setCancelled(true);
        final Optional<Slot> clicked = event.slot();
        if (clicked.isEmpty()) {
            this.plugin.logger().info("[shop] click {} has no slot", player.name());
            return;
        }
        final Optional<Integer> slotIndex = clicked.get().get(Keys.SLOT_INDEX);
        if (slotIndex.isEmpty()) {
            this.plugin.logger().info("[shop] click {} has no SLOT_INDEX", player.name());
            return;
        }
        final ShopDefinition product = this.configs.shops().values().stream()
                .filter(shop -> shop.menuSlot() == slotIndex.get())
                .findFirst().orElse(null);
        if (product == null) {
            this.plugin.logger().info("[shop] click {} slot {} has no product",
                    player.name(), slotIndex.get());
            return;
        }
        // 点击的槽位必须真的放着该商品的展示物；玩家背包同编号槽位不算。
        final ItemStack displayed = session.displays().get(slotIndex.get());
        final ItemStack clickedStack = clicked.get().peek();
        // Sponge 的 ViewableInventory 槽位在事件里 peek() 可能是空，
        // 改从菜单容器本身读取该槽的内容。
        final ItemStack menuStack = session.menu().slot(slotIndex.get())
                .map(Slot::peek).orElse(ItemStack.empty());
        this.plugin.logger().info(
                "[shop] click {} slot {} displayed={} clicked={} menu={}",
                player.name(), slotIndex.get(),
                displayed == null ? "null" : String.valueOf(displayed.type()),
                clickedStack.isEmpty() ? "empty" : String.valueOf(clickedStack.type()),
                menuStack.isEmpty() ? "empty" : String.valueOf(menuStack.type()));
        if (displayed == null || menuStack.isEmpty()
                || !menuStack.type().equals(displayed.type())) {
            return;
        }
        if (!clickedStack.isEmpty()
                && !clickedStack.type().equals(displayed.type())) {
            return;
        }
        this.buy(player, session, product);
    }

    public void close(final InteractContainerEvent.Close event) {
        event.cause().first(ServerPlayer.class).ifPresent(player -> {
            final MenuSession session = this.sessions.get(player.uniqueId());
            // 打开新容器时旧容器也会收到 Close；只有关闭的确实是商店菜单
            // 时才删除会话，否则首击会被误删。
            if (session != null && session.menu().equals(event.container())) {
                this.sessions.remove(player.uniqueId());
            }
        });
    }

    public void closeFor(final UUID playerId) {
        this.sessions.remove(playerId);
    }

    private void buy(final ServerPlayer player, final MenuSession session,
            final ShopDefinition product) {
        final ArenaRuntime arena = session.gate().arena(session.arenaName());
        if (arena == null) {
            this.message(player, "竞技场已结束。", NamedTextColor.RED);
            return;
        }
        final Optional<String> denied = session.gate().check(player, arena);
        if (denied.isPresent()) {
            this.plugin.logger().info("[shop] buy {} denied: {}", player.name(),
                    denied.get());
            this.message(player, denied.get(), NamedTextColor.RED);
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null) {
            return;
        }
        if (state.money() < product.cost()) {
            this.plugin.logger().info("[shop] buy {} rejected: money {} < {}",
                    player.name(), state.money(), product.cost());
            this.message(player, "经济点不足！", NamedTextColor.RED);
            return;
        }
        final InventoryService.PurchasePlan plan =
                this.inventories.planPurchase(player, product.items());
        if (!plan.success()) {
            this.plugin.logger().info("[shop] buy {} plan failed: {}",
                    player.name(), plan.error());
            this.message(player, plan.error(), NamedTextColor.RED);
            return;
        }
        if (!this.inventories.applyPurchase(player, plan)) {
            this.plugin.logger().info("[shop] buy {} apply failed", player.name());
            this.message(player, "购买失败，背包未扣除经济点。", NamedTextColor.RED);
            return;
        }
        state.money(state.money() - product.cost());
        this.plugin.logger().info("[shop] buy {} ok: {} for {}", player.name(),
                product.name(), product.cost());
        this.message(player, "已购买 " + product.name(), NamedTextColor.GREEN);
    }

    private void message(final ServerPlayer player, final String text,
            final NamedTextColor color) {
        player.sendMessage(Component.text(text, color));
    }

    public interface PurchaseGate {
        Optional<String> check(ServerPlayer player, ArenaRuntime arena);

        ArenaRuntime arena(String name);
    }

    private record MenuSession(String arenaName, PurchaseGate gate,
            Map<Integer, ItemStack> displays, ViewableInventory.Custom menu) {
    }
}
