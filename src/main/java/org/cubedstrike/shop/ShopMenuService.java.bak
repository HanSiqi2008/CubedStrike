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
        final UUID menuId = menu.get(Keys.UNIQUE_ID).orElseGet(UUID::randomUUID);
        this.sessions.put(menuId, new MenuSession(player.uniqueId(), arena.name(), gate,
                Map.copyOf(displays)));
        player.openInventory(menu);
        return Optional.empty();
    }

    public void click(final ClickContainerEvent event) {
        final UUID menuId = event.container().get(Keys.UNIQUE_ID).orElse(null);
        final MenuSession session = menuId == null ? null : this.sessions.get(menuId);
        if (session == null) {
            return;
        }
        event.setCancelled(true);
        final ServerPlayer player = event.cause().first(ServerPlayer.class).orElse(null);
        if (player == null || !player.uniqueId().equals(session.playerId())) {
            return;
        }
        final Optional<Slot> clicked = event.slot();
        if (clicked.isEmpty()) {
            return;
        }
        final Optional<Integer> slotIndex = clicked.get().get(Keys.SLOT_INDEX);
        if (slotIndex.isEmpty()) {
            return;
        }
        final ShopDefinition product = this.configs.shops().values().stream()
                .filter(shop -> shop.menuSlot() == slotIndex.get())
                .findFirst().orElse(null);
        if (product == null) {
            return;
        }
        // 点击的槽位必须真的是菜单里的那个商品槽位：玩家背包槽位的
        // SLOT_INDEX 也在 0-53 内，不能只靠编号匹配就判定购买。
        final ItemStack displayed = session.displays().get(slotIndex.get());
        if (displayed == null || ItemStackComparators.IGNORE_SIZE.get()
                .compare(displayed, clicked.get().peek()) != 0) {
            return;
        }
        this.buy(player, session, product);
    }

    public void close(final InteractContainerEvent.Close event) {
        event.container().get(Keys.UNIQUE_ID)
                .ifPresent(this.sessions::remove);
    }

    public void closeFor(final UUID playerId) {
        this.sessions.entrySet().removeIf(entry ->
                entry.getValue().playerId().equals(playerId));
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
            this.message(player, denied.get(), NamedTextColor.RED);
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null) {
            return;
        }
        if (state.money() < product.cost()) {
            this.message(player, "经济点不足！", NamedTextColor.RED);
            return;
        }
        final InventoryService.PurchasePlan plan =
                this.inventories.planPurchase(player, product.items());
        if (!plan.success()) {
            this.message(player, plan.error(), NamedTextColor.RED);
            return;
        }
        if (!this.inventories.applyPurchase(player, plan)) {
            this.message(player, "购买失败，背包未扣除经济点。", NamedTextColor.RED);
            return;
        }
        state.money(state.money() - product.cost());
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

    private record MenuSession(UUID playerId, String arenaName, PurchaseGate gate,
            Map<Integer, ItemStack> displays) {
    }
}
