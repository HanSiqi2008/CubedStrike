// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.item;

import net.kyori.adventure.text.Component;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.config.InventoryType;
import org.cubedstrike.config.KitItem;
import org.cubedstrike.config.ShopEntry;
import org.cubedstrike.game.GameTeam;
import org.spongepowered.api.data.Keys;
import org.spongepowered.api.entity.EntityTypes;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.ItemStackComparators;
import org.spongepowered.api.item.inventory.ItemStackSnapshot;
import org.spongepowered.api.item.ItemTypes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Enforces the Counter-Strike inventory layout on top of Sponge's player
 * inventory.
 */
public final class InventoryService {
    public static final int INVENTORY_SIZE = 41;

    private final ItemFactory items;

    public InventoryService(final ItemFactory items) {
        this.items = items;
    }

    public void clear(final ServerPlayer player) {
        player.inventory().clear();
    }

    public Optional<ItemMarker> marker(final ItemStack stack) {
        return this.items.marker(stack);
    }

    public List<ItemStack> markedStacks(final ServerPlayer player,
            final ItemMarker marker) {
        final List<ItemStack> result = new ArrayList<>();
        for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
            final ItemStack stack = this.peek(player, slot);
            if (!stack.isEmpty() && this.items.marker(stack)
                    .filter(value -> value == marker).isPresent()) {
                result.add(stack);
            }
        }
        return result;
    }

    public ItemStack peek(final ServerPlayer player, final int slot) {
        return player.inventory().slot(slot)
                .map(org.spongepowered.api.item.inventory.Slot::peek)
                .orElseGet(ItemStack::empty);
    }

    public boolean giveKit(final ServerPlayer player, final List<KitItem> kit) {
        for (final KitItem item : kit) {
            final ItemMarker marker = item.inventoryType() == InventoryType.SPECIAL
                    ? ItemMarker.DEFUSER
                    : ItemMarker.forInventoryType(item.inventoryType());
            if (!this.place(player, item.gotItem(), item.component(), item.count(),
                    item.inventoryType(), false, marker)) {
                return false;
            }
        }
        return true;
    }

    public boolean giveShopItem(final ServerPlayer player, final String shopItem) {
        this.preserveSlot(player, InventoryType.SHOP, ItemMarker.SHOP);
        final boolean placed = this.place(player, shopItem, "", 1,
                InventoryType.SHOP, true, ItemMarker.SHOP);
        if (placed) {
            final ItemStack stack = this.peek(player, InventoryType.SHOP.defaultSlot());
            this.items.setDisplayMetadata(stack, "商店", "");
            this.items.setSlot(player, InventoryType.SHOP.defaultSlot(), stack);
        }
        return placed;
    }

    public boolean giveShopItemIfMissing(final ServerPlayer player,
            final String shopItem) {
        final ItemStack existing = this.peek(player, InventoryType.SHOP.defaultSlot());
        if (this.items.marker(existing)
                .filter(marker -> marker == ItemMarker.SHOP).isPresent()) {
            return true;
        }
        return this.giveShopItem(player, shopItem);
    }

    /**
     * Gives or updates the lobby team-selector wool in the last hotbar slot (slot 8).
     * {@code null} = white wool (random), {@link GameTeam#CT} = blue wool,
     * {@link GameTeam#T} = red wool.
     */
    public boolean giveTeamSelector(final ServerPlayer player,
            final GameTeam preferredTeam) {
        final String itemId;
        final String displayName;
        if (preferredTeam == GameTeam.CT) {
            itemId = "minecraft:blue_wool";
            displayName = "阵营：CT";
        } else if (preferredTeam == GameTeam.T) {
            itemId = "minecraft:red_wool";
            displayName = "阵营：T";
        } else {
            itemId = "minecraft:white_wool";
            displayName = "阵营：随机";
        }
        final Optional<ItemStack> created = this.items.create(
                player, itemId, "", 1, ItemMarker.TEAM_SELECTOR);
        if (created.isEmpty()) {
            return false;
        }
        final ItemStack stack = created.get();
        this.items.setDisplayMetadata(stack, displayName, "右键切换");
        final boolean placed = this.items.setSlot(
                player, InventoryType.SHOP.defaultSlot(), stack);
        if (placed) {
            PlatformSpecializedRegistry.syncPlayerInventory(player.uniqueId());
        }
        return placed;
    }

    public boolean giveC4(final ServerPlayer player, final boolean inPlantZone) {
        this.removeC4(player);
        this.preserveSlot(player, InventoryType.SPECIAL, ItemMarker.C4);
        final boolean placed = this.place(player, inPlantZone ? "minecraft:golden_apple"
                        : "minecraft:quartz", "", 1, InventoryType.SPECIAL,
                true, ItemMarker.C4);
        if (placed) {
            final ItemStack stack = this.peek(player, InventoryType.SPECIAL.defaultSlot());
            this.items.setDisplayMetadata(stack, inPlantZone
                    ? "C4炸药（可安放）" : "C4炸药", "仅在包点内可安放");
            this.items.setSlot(player, InventoryType.SPECIAL.defaultSlot(), stack);
        }
        return placed;
    }

    /**
     * Drops foreign items out of a reserved slot before the plugin replaces it,
     * so giving C4 / the shop item cannot silently delete player belongings.
     */
    private void preserveSlot(final ServerPlayer player, final InventoryType type,
            final ItemMarker keep) {
        for (final int slot : type.allowedSlots()) {
            final ItemStack stack = this.peek(player, slot);
            if (stack.isEmpty() || this.items.marker(stack)
                    .filter(marker -> marker == keep).isPresent()) {
                continue;
            }
            this.drop(player, stack.copy());
            this.items.setSlot(player, slot, ItemStack.empty());
        }
    }

    public boolean updateC4(final ServerPlayer player, final boolean inPlantZone) {
        final ItemStack old = this.peek(player, InventoryType.SPECIAL.defaultSlot());
        if (this.items.marker(old).filter(marker -> marker == ItemMarker.C4).isEmpty()) {
            return this.giveC4(player, inPlantZone);
        }
        final boolean currentlyGolden = old.type().equals(ItemTypes.GOLDEN_APPLE.get());
        if (currentlyGolden == inPlantZone) {
            return true;
        }
        return this.giveC4(player, inPlantZone);
    }

    public void removeC4(final ServerPlayer player) {
        for (int slot : InventoryType.SPECIAL.allowedSlots()) {
            final ItemStack stack = this.peek(player, slot);
            if (this.items.marker(stack).filter(marker -> marker == ItemMarker.C4)
                    .isPresent()) {
                this.items.setSlot(player, slot, ItemStack.empty());
            }
        }
    }

    public void removeShopItems(final ServerPlayer player) {
        for (int slot : InventoryType.SHOP.allowedSlots()) {
            final ItemStack stack = this.peek(player, slot);
            if (this.items.marker(stack).filter(marker -> marker == ItemMarker.SHOP)
                    .isPresent()) {
                this.items.setSlot(player, slot, ItemStack.empty());
            }
        }
    }

    public boolean isC4(final org.spongepowered.api.item.inventory.ItemStackSnapshot snapshot) {
        if (snapshot == null || snapshot.isEmpty()) {
            return false;
        }
        return this.items.marker(snapshot.asMutableCopy())
                .filter(marker -> marker == ItemMarker.C4)
                .isPresent();
    }

    public Optional<Integer> findCarrierSlot(final ServerPlayer player) {
        for (int slot : InventoryType.SPECIAL.allowedSlots()) {
            final ItemStack stack = this.peek(player, slot);
            if (this.items.marker(stack).filter(marker -> marker == ItemMarker.C4)
                    .isPresent()) {
                return Optional.of(slot);
            }
        }
        return Optional.empty();
    }

    public PurchasePlan planPurchase(final ServerPlayer player,
            final List<ShopEntry> entries) {
        final ItemStack[] virtual = new ItemStack[INVENTORY_SIZE];
        for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
            virtual[slot] = this.peek(player, slot).copy();
        }
        final Map<Integer, ItemStack> originals = new HashMap<>();
        final List<ResolvedStack> resolved = new ArrayList<>();

        for (final ShopEntry entry : entries) {
            final ItemMarker marker = entry.inventoryType() == InventoryType.SPECIAL
                    ? ItemMarker.DEFUSER
                    : ItemMarker.forInventoryType(entry.inventoryType());
            final Optional<ItemStack> sample = this.items.create(player, entry.gotItem(),
                    entry.component(), 1, marker);
            if (sample.isEmpty()) {
                return PurchasePlan.failure("无法创建商品 " + entry.gotItem());
            }
            final Placement placement = this.placeVirtual(player, virtual, originals,
                    entry.gotItem(), entry.component(), entry.count(),
                    entry.inventoryType(), entry.inventoryReplace(), sample.get(), marker);
            if (!placement.success()) {
                return PurchasePlan.failure(placement.error());
            }
            resolved.addAll(placement.stacks());
        }
        return PurchasePlan.success(resolved, originals);
    }

    /**
     * Moves as much as possible of an existing dropped stack into the
     * configured slots while preserving its component data.
     *
     * @return quantity moved
     */
    public PickupResult pickup(final ServerPlayer player, final ItemStack stack,
            final InventoryType type) {
        if (stack.isEmpty() || this.items.marker(stack)
                .filter(marker -> marker == ItemMarker.SHOP
                        || marker == ItemMarker.TEAM_SELECTOR)
                .isPresent()) {
            return new PickupResult(0, stack.quantity());
        }
        final ItemStack[] virtual = new ItemStack[INVENTORY_SIZE];
        for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
            virtual[slot] = this.peek(player, slot).copy();
        }
        final ItemMarker marker = this.items.marker(stack).orElse(null);
        final Placement placement = this.placeVirtual(player, virtual,
                new HashMap<>(), "pickup", "", stack.quantity(),
                type, false, stack, marker);
        if (placement.stacks().isEmpty()) {
            return new PickupResult(0, stack.quantity());
        }
        int placed = 0;
        for (final ResolvedStack planned : placement.stacks()) {
            final ItemStack result;
            if (planned.existing()) {
                result = planned.stack().copy();
            } else {
                result = stack.copy();
                result.setQuantity(planned.quantity());
            }
            if (!this.items.setSlot(player, planned.slot(), result)) {
                return new PickupResult(placed, stack.quantity() - placed);
            }
            placed += planned.quantity();
        }
        return new PickupResult(placed, stack.quantity() - placed);
    }

    public boolean applyPurchase(final ServerPlayer player, final PurchasePlan plan) {
        if (!plan.success()) {
            return false;
        }
        final Map<Integer, ItemStackSnapshot> before = new HashMap<>();
        for (final ResolvedStack stack : plan.stacks()) {
            before.computeIfAbsent(stack.slot(),
                    slot -> this.peek(player, slot).asImmutable());
        }
        try {
            for (final ResolvedStack planned : plan.stacks()) {
                final ItemStack stack;
                if (planned.existing()) {
                    // planned.stack() 已经是合并后的完整数量，不能再用增量 planned.quantity() 覆写。
                    stack = planned.stack().copy();
                } else {
                    final Optional<ItemStack> generated = this.items.create(player,
                            planned.itemId(), planned.component(), planned.quantity(),
                            planned.marker());
                    if (generated.isEmpty()) {
                        throw new IllegalStateException("无法生成 " + planned.itemId());
                    }
                    stack = generated.get();
                    stack.setQuantity(planned.quantity());
                }
                if (!this.items.setSlot(player, planned.slot(), stack)) {
                    throw new IllegalStateException("无法写入背包槽位 " + planned.slot());
                }
            }
            for (final ItemStack replaced : plan.replaced().values()) {
                if (!replaced.isEmpty()) {
                    this.drop(player, replaced);
                }
            }
            return true;
        } catch (final RuntimeException error) {
            for (Map.Entry<Integer, ItemStackSnapshot> entry : before.entrySet()) {
                player.inventory().set(entry.getKey(), entry.getValue());
            }
            return false;
        }
    }

    private boolean place(final ServerPlayer player, final String itemId,
            final String component, final int count, final InventoryType type,
            final boolean replace, final ItemMarker marker) {
        final ItemStack[] virtual = new ItemStack[INVENTORY_SIZE];
        for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
            virtual[slot] = this.peek(player, slot).copy();
        }
        final Optional<ItemStack> sample =
                this.items.create(player, itemId, component, 1, null);
        if (sample.isEmpty()) {
            return false;
        }
        final Placement placement = this.placeVirtual(player, virtual,
                new HashMap<>(), itemId, component, count, type, replace,
                sample.get(), marker);
        if (!placement.success()) {
            return false;
        }
        for (final ResolvedStack stack : placement.stacks()) {
            if (stack.existing()) {
                this.items.setSlot(player, stack.slot(), stack.stack());
            } else {
                final Optional<ItemStack> generated = this.items.create(player,
                        itemId, component, stack.quantity(), marker);
                if (generated.isEmpty()) {
                    return false;
                }
                if (!this.items.setSlot(player, stack.slot(), generated.get())) {
                    return false;
                }
            }
        }
        return true;
    }

    private Placement placeVirtual(final ServerPlayer player,
            final ItemStack[] virtual, final Map<Integer, ItemStack> replaced,
            final String itemId, final String component, final int count,
            final InventoryType type, final boolean replace,
            final ItemStack sample, final ItemMarker marker) {
        int remaining = count;
        final List<ResolvedStack> result = new ArrayList<>();
        final int platformMax = PlatformSpecializedRegistry.maxStackSize(sample);
        final int maxStack = Math.max(1,
                platformMax > 0 ? platformMax : sample.maxStackQuantity());
        final List<Integer> slots = type.allowedSlots();

        if (maxStack > 1) {
            for (int slot : slots) {
                final ItemStack existing = virtual[slot];
                if (existing.isEmpty()
                        || ItemStackComparators.IGNORE_SIZE.get()
                                .compare(existing, sample) != 0) {
                    continue;
                }
                final int room = Math.max(0, maxStack - existing.quantity());
                if (room == 0) {
                    continue;
                }
                final int moved = Math.min(remaining, room);
                final ItemStack combined = existing.copy();
                combined.setQuantity(existing.quantity() + moved);
                virtual[slot] = combined;
                result.add(new ResolvedStack(slot, itemId, component, moved,
                        combined, true, marker));
                remaining -= moved;
                if (remaining == 0) {
                    return Placement.success(result);
                }
            }
        }

        for (int slot : slots) {
            if (remaining == 0) {
                break;
            }
            final ItemStack existing = virtual[slot];
            if (!existing.isEmpty()) {
                if (!replace) {
                    continue;
                }
                replaced.putIfAbsent(slot, existing.copy());
            }
            final int moved = maxStack == 1 ? 1 : Math.min(remaining, maxStack);
            final ItemStack placeholder = sample.copy();
            placeholder.setQuantity(moved);
            virtual[slot] = placeholder;
            result.add(new ResolvedStack(slot, itemId, component, moved,
                    placeholder, false, marker));
            remaining -= moved;
        }
        if (remaining > 0) {
            // 购买由调用方整单拒绝；拾取则按纲要 2.3.0 允许部分拾取，
            // 因此这里保留已经算出的放置计划。
            return Placement.failure(replace
                    ? "对应 " + type.configName() + " 槽位不足"
                    : "请先丢弃占用 " + type.configName() + " 槽位的物品", result);
        }
        return Placement.success(result);
    }

    private void drop(final ServerPlayer player, final ItemStack stack) {
        final org.spongepowered.api.entity.Entity entity = player.world()
                .createEntity(EntityTypes.ITEM.get(),
                        player.position().add(0, 0.5, 0));
        entity.offer(Keys.ITEM_STACK_SNAPSHOT, stack.asImmutable());
        player.world().spawnEntity(entity);
    }

    public record ResolvedStack(int slot, String itemId, String component,
            int quantity, ItemStack stack, boolean existing, ItemMarker marker) {
    }

    public record PurchasePlan(boolean success, String error,
            List<ResolvedStack> stacks, Map<Integer, ItemStack> replaced) {

        public PurchasePlan {
            stacks = List.copyOf(stacks);
            replaced = Map.copyOf(replaced);
        }

        public static PurchasePlan failure(final String error) {
            return new PurchasePlan(false, error, List.of(), Map.of());
        }

        public static PurchasePlan success(final List<ResolvedStack> stacks,
                final Map<Integer, ItemStack> replaced) {
            return new PurchasePlan(true, "", stacks, replaced);
        }
    }

    public record PickupResult(int placed, int remaining) {
        public boolean complete() {
            return this.remaining == 0;
        }
    }

    private record Placement(boolean success, String error,
            List<ResolvedStack> stacks) {

        static Placement success(final List<ResolvedStack> stacks) {
            return new Placement(true, "", List.copyOf(stacks));
        }

        static Placement failure(final String error) {
            return new Placement(false, error, List.of());
        }

        static Placement failure(final String error,
                final List<ResolvedStack> stacks) {
            return new Placement(false, error, List.copyOf(stacks));
        }
    }
}
