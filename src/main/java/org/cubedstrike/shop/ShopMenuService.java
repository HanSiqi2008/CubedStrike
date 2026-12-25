// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.shop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.cubedstrike.config.ShopDefinition;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.PlayerMatchState;
import org.cubedstrike.item.InventoryService;
import org.cubedstrike.item.ItemFactory;
import org.spongepowered.api.data.Keys;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.item.inventory.container.ClickContainerEvent;
import org.spongepowered.api.event.item.inventory.container.InteractContainerEvent;
import org.spongepowered.api.item.inventory.Container;
import org.spongepowered.api.item.inventory.ContainerTypes;
import org.spongepowered.api.item.inventory.Inventory;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.Slot;
import org.spongepowered.api.item.inventory.type.ViewableInventory;
import org.spongepowered.plugin.PluginContainer;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 箱子式商店菜单。菜单是插件自己持有的 {@link ViewableInventory}，因此判定
 * “这一下点击是不是点在商品槽位上”只依赖 Sponge 的容器/槽位归属关系：
 *
 * <ul>
 *   <li>{@code ClickContainerEvent#container()} 是玩家当前打开的菜单
 *       （{@code player.containerMenu}），{@code Container#viewed()} 返回该菜单
 *       里每个槽位后备清单对应的 {@link Inventory} 实例；插件清单一定在其中，
 *       而玩家自己的背包、普通箱子都不包含它。</li>
 *   <li>{@code Slot#viewedSlot().parent()} 是“被点的容器槽位”真正读写的清单：
 *       商品槽位得到商店清单，容器下半部分的玩家背包槽位得到玩家背包。</li>
 *   <li>{@code Keys#SLOT_INDEX} 是槽位在容器里的原始编号（9x6 菜单为 0..53，
 *       玩家背包为 54..89），与 {@code ShopDefinition#menuSlot()} 同一坐标系。</li>
 * </ul>
 *
 * <p>展示物的槽位内容不参与判定：点击被取消后（或上一次未被识别的点击之后）
 * 容器里的展示物可能暂时为空，用内容做校验会让单击落空。</p>
 */
public final class ShopMenuService {
    private final PluginContainer plugin;
    private final CubedStrikeConfigStore configs;
    private final ItemFactory items;
    private final InventoryService inventories;
    /** 按玩家索引的会话，用于 closeFor 与容器实例比对。 */
    private final Map<UUID, MenuSession> sessions = new HashMap<>();
    /** 按菜单清单实例索引的会话，用于从容器反查“这是不是商店菜单”。 */
    private final Map<Inventory, MenuSession> menus = new IdentityHashMap<>();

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
        final UUID menuId = UUID.randomUUID();
        final ViewableInventory.Custom menu = ViewableInventory.builder()
                .type(ContainerTypes.GENERIC_9X6)
                .completeStructure()
                .plugin(this.plugin)
                .identity(menuId)
                .build();
        menu.offer(Keys.DISPLAY_NAME, Component.text("商店"));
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
        // openInventory 返回的就是玩家随后真正打开的容器实例（Sponge 里等同于
        // player.containerMenu），用来做“容器即商店菜单”的身份比对。
        final Container container = player.openInventory(menu,
                Component.text("商店")).orElse(null);
        final MenuSession previous = this.sessions.remove(player.uniqueId());
        if (previous != null) {
            this.menus.remove(previous.menu(), previous);
        }
        final MenuSession session = new MenuSession(player.uniqueId(), arena.name(),
                gate, menuId, Map.copyOf(displays), menu, container);
        this.sessions.put(player.uniqueId(), session);
        this.menus.put(menu, session);
        this.plugin.logger().debug("[shop] open {} menu={} slots={} container={}",
                player.name(), menuId, menu.capacity(), container != null);
        return Optional.empty();
    }

    public void click(final ClickContainerEvent event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class).orElse(null);
        if (player == null) {
            return;
        }
        final MenuSession session = this.sessionFor(player, event.container());
        if (session == null) {
            this.plugin.logger().debug("[shop] click {} in {} ignored: not the shop menu",
                    player.name(), event.container().getClass().getSimpleName());
            return;
        }
        // 商店菜单里的点击一律不让原版处理：展示物不能被拿取/拖动/丢弃，
        // 否则第一次没被识别的点击就会把展示物取走，之后槽位变空。
        event.setCancelled(true);
        final Optional<Slot> slot = event.slot();
        if (slot.isEmpty()) {
            this.plugin.logger().debug("[shop] click {} no slot ({})", player.name(),
                    event.getClass().getSimpleName());
            return;
        }
        // 槽位必须真的属于商店清单。容器的 54 之后是玩家背包槽位，
        // 通过 Slot#viewedSlot().parent() 得到槽位后备清单，玩家背包永远
        // 不等于商店清单，因此背包同编号槽位不会被当成购买。
        if (slot.get().viewedSlot().parent() != session.menu()) {
            this.plugin.logger().debug("[shop] click {} player inventory slot ignored",
                    player.name());
            return;
        }
        // 丢弃、拖动、双击聚合（PICKUP_ALL）这些包不是单击本身，不触发购买。
        if (event instanceof ClickContainerEvent.Drop
                || event instanceof ClickContainerEvent.Drag
                || event instanceof ClickContainerEvent.Double) {
            this.plugin.logger().debug("[shop] click {} slot {} {} ignored",
                    player.name(), slot.get().get(Keys.SLOT_INDEX).orElse(-1),
                    event.getClass().getSimpleName());
            return;
        }
        final int menuSlot = slot.get().get(Keys.SLOT_INDEX).orElse(-1);
        final ShopDefinition product = this.productAt(menuSlot);
        if (product == null) {
            this.plugin.logger().debug("[shop] click {} menu slot {} has no product",
                    player.name(), menuSlot);
            return;
        }
        this.plugin.logger().debug("[shop] click {} slot {} buy {} (expected={} slotItem={})",
                player.name(), menuSlot, product.name(),
                describe(session.displays().get(menuSlot)), describe(slot.get().peek()));
        this.buy(player, session, product);
    }

    /** 判断事件里的容器是不是这个玩家的商店菜单，并返回对应会话。 */
    private MenuSession sessionFor(final ServerPlayer player, final Container container) {
        if (this.menus.isEmpty()) {
            return null; // 没有打开任何商店菜单时不做额外工作
        }
        for (final Inventory viewed : container.viewed()) {
            final MenuSession candidate = this.menus.get(viewed);
            if (candidate != null
                    && candidate.playerId().equals(player.uniqueId())) {
                return candidate;
            }
        }
        // 兜底：容器实现返回了包装过的清单对象时，退化为比对打开时拿到的容器。
        final MenuSession session = this.sessions.get(player.uniqueId());
        if (session != null && session.container() == container) {
            return session;
        }
        return null;
    }

    private ShopDefinition productAt(final int menuSlot) {
        for (final ShopDefinition shop : this.configs.shops().values()) {
            if (shop.menuSlot() == menuSlot) {
                return shop;
            }
        }
        return null;
    }

    public void close(final InteractContainerEvent.Close event) {
        // 打开新容器时旧容器也会收到 Close；这里只按“被关闭容器里可见的清单”
        // 定位会话，因此不会删掉刚建立的会话（第一次点击不会落空）。
        for (final Inventory viewed : event.container().viewed()) {
            final MenuSession session = this.menus.remove(viewed);
            if (session != null) {
                this.sessions.remove(session.playerId(), session);
            }
        }
    }

    public void closeFor(final UUID playerId) {
        final MenuSession session = this.sessions.remove(playerId);
        if (session != null) {
            this.menus.remove(session.menu(), session);
        }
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
            this.plugin.logger().debug("[shop] buy {} denied: {}", player.name(),
                    denied.get());
            this.message(player, denied.get(), NamedTextColor.RED);
            return;
        }
        final PlayerMatchState state = arena.player(player.uniqueId());
        if (state == null) {
            return;
        }
        if (state.money() < product.cost()) {
            this.plugin.logger().debug("[shop] buy {} rejected: money {} < {}",
                    player.name(), state.money(), product.cost());
            this.message(player, "经济点不足！", NamedTextColor.RED);
            return;
        }
        final InventoryService.PurchasePlan plan =
                this.inventories.planPurchase(player, product.items());
        if (!plan.success()) {
            this.plugin.logger().debug("[shop] buy {} plan failed: {}",
                    player.name(), plan.error());
            this.message(player, plan.error(), NamedTextColor.RED);
            return;
        }
        if (!this.inventories.applyPurchase(player, plan)) {
            this.plugin.logger().debug("[shop] buy {} apply failed", player.name());
            this.message(player, "购买失败，背包未扣除经济点。", NamedTextColor.RED);
            return;
        }
        state.money(state.money() - product.cost());
        if (arena.analyzer() != null) {
            final java.util.List<org.cubedstrike.analyzer.MatchAnalyzerRecorder.BoughtItem> boughtItems =
                    new java.util.ArrayList<>(plan.stacks().size());
            for (final InventoryService.ResolvedStack stack : plan.stacks()) {
                boughtItems.add(new org.cubedstrike.analyzer.MatchAnalyzerRecorder.BoughtItem(
                        stack.slot(),
                        stack.quantity(),
                        stack.itemId(),
                        extractItemDetail(stack.component()),
                        stack.component()));
            }
            arena.analyzer().recordBuy(
                    player.uniqueId(), product.fileName(), product.cost(), boughtItems);
        }
        this.plugin.logger().debug("[shop] buy {} ok: {} for {}", player.name(),
                product.name(), product.cost());
        this.message(player, "已购买 " + product.name(), NamedTextColor.GREEN);
    }

    private void message(final ServerPlayer player, final String text,
            final NamedTextColor color) {
        player.sendMessage(Component.text(text, color));
    }

    private static final java.util.regex.Pattern DETAIL_ID_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?:GunId|AmmoId|MeleeWeaponId|ThrowableId|AttachmentId)\\s*:\\s*\"([^\"]+)\"");

    private static String extractItemDetail(final String component) {
        if (component == null || component.isBlank()) {
            return null;
        }
        final java.util.regex.Matcher matcher = DETAIL_ID_PATTERN.matcher(component);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String describe(final ItemStack stack) {
        return stack == null || stack.isEmpty() ? "empty" : String.valueOf(stack.type());
    }

    public interface PurchaseGate {
        Optional<String> check(ServerPlayer player, ArenaRuntime arena);

        ArenaRuntime arena(String name);
    }

    private record MenuSession(UUID playerId, String arenaName, PurchaseGate gate,
            UUID menuId, Map<Integer, ItemStack> displays,
            ViewableInventory.Custom menu, Container container) {
    }
}
