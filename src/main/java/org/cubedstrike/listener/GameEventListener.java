// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.listener;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.cubedstrike.game.GameManager;
import org.cubedstrike.game.GameTeam;
import org.cubedstrike.game.PlayerMatchState;
import org.cubedstrike.item.InventoryService;
import org.cubedstrike.item.ItemFactory;
import org.cubedstrike.item.ItemMarker;
import org.cubedstrike.shop.ArenaMenuService;
import org.spongepowered.api.data.Keys;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.block.ChangeBlockEvent;
import org.spongepowered.api.event.block.InteractBlockEvent;
import org.spongepowered.api.event.cause.entity.damage.source.DamageSource;
import org.spongepowered.api.event.entity.DamageEntityEvent;
import org.spongepowered.api.event.entity.DestructEntityEvent;
import org.spongepowered.api.event.entity.MoveEntityEvent;
import org.spongepowered.api.event.entity.living.player.RespawnPlayerEvent;
import org.spongepowered.api.event.item.inventory.ChangeInventoryEvent;
import org.spongepowered.api.event.item.inventory.DropItemEvent;
import org.spongepowered.api.event.item.inventory.InteractItemEvent;
import org.spongepowered.api.event.item.inventory.UseItemStackEvent;
import org.spongepowered.api.event.item.inventory.container.ClickContainerEvent;
import org.spongepowered.api.event.message.PlayerChatEvent;
import org.spongepowered.api.event.network.ServerSideConnectionEvent;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.ItemStackSnapshot;
import org.spongepowered.api.item.inventory.Slot;
import org.spongepowered.api.world.server.ServerLocation;

import java.util.List;

public final class GameEventListener {
    private final GameManager games;
    private final ItemFactory items;
    private final InventoryService inventories;
    private final ArenaMenuService arenaMenus;

    public GameEventListener(final GameManager games, final ItemFactory items,
            final InventoryService inventories, final ArenaMenuService arenaMenus) {
        this.games = games;
        this.items = items;
        this.inventories = inventories;
        this.arenaMenus = arenaMenus;
    }

    @Listener
    public void onMove(final MoveEntityEvent event) {
        if (event.entity() instanceof ServerPlayer player
                && this.games.handleMove(player)) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onDamage(final DamageEntityEvent event) {
        if (!(event.entity() instanceof ServerPlayer victim)) {
            return;
        }
        final DamageSource source = event.cause().first(DamageSource.class)
                .orElse(null);
        final ServerPlayer attacker = source == null ? null : source.source()
                .filter(ServerPlayer.class::isInstance)
                .map(ServerPlayer.class::cast)
                .orElseGet(() -> source.indirectSource()
                        .filter(ServerPlayer.class::isInstance)
                        .map(ServerPlayer.class::cast)
                        .orElse(null));
        final boolean explosion = source != null
                && source.type().equals(
                        org.spongepowered.api.event.cause.entity.damage.DamageTypes
                                .EXPLOSION.get());
        if (!this.games.damageAllowed(victim, attacker, explosion)) {
            event.setCancelled(true);
            return;
        }
        if (source != null && event.finalDamage() > 0) {
            this.games.recordDamage(victim, source);
        }
    }

    @Listener
    public void onDeath(final DestructEntityEvent.Death event) {
        if (event.entity() instanceof ServerPlayer player) {
            final DamageSource source = event.cause().first(DamageSource.class)
                    .orElse(null);
            this.games.handleDeath(player, source);
        }
    }

    @Listener
    public void onUseItem(final InteractItemEvent.Secondary event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player != null && this.games.interactItem(player,
                event.itemStack().asMutable())) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onFinishItemUse(final UseItemStackEvent.Finish event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player != null && this.games.finishItemUse(player,
                event.itemStackInUse().asMutable())) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onDropPre(final DropItemEvent.Pre event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player == null || this.games.arenaFor(player).isEmpty()) {
            return;
        }
        final List<ItemStackSnapshot> keep = new java.util.ArrayList<>();
        boolean removed = false;
        for (final ItemStackSnapshot snapshot : event.droppedItems()) {
            if (this.games.allowDrop(player, snapshot.asMutable())) {
                keep.add(snapshot);
            } else {
                removed = true;
            }
        }
        if (removed) {
            // 商店物品/大厅内禁止丢弃：把禁用物品从掉落列表里移除。
            event.droppedItems().clear();
            event.droppedItems().addAll(keep);
            if (keep.isEmpty()) {
                event.setCancelled(true);
            }
        }
    }

    @Listener
    public void onDrop(final ChangeInventoryEvent.Drop event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player == null) {
            return;
        }
        // slot().peek() 是物品扣出之后的空槽，必须读 transaction 的原始物品。
        ItemStack dropped = ItemStack.empty();
        for (final org.spongepowered.api.item.inventory.transaction.SlotTransaction tx
                : event.transactions()) {
            if (!tx.original().isEmpty()) {
                dropped = tx.original().asMutable();
                break;
            }
        }
        if (!dropped.isEmpty() && !this.games.allowDrop(player, dropped)) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onContainerDrop(final ClickContainerEvent.Drop event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player == null) {
            return;
        }
        ItemStack fromSlot = ItemStack.empty();
        for (final org.spongepowered.api.item.inventory.transaction.SlotTransaction tx
                : event.transactions()) {
            if (!tx.original().isEmpty()) {
                fromSlot = tx.original().asMutable();
                break;
            }
        }
        final ItemStack fromCursor = event.cursorTransaction().original().asMutable();
        // 光标拖出窗口时 slot 可能是空的，真正被丢的是光标上的物品。
        if ((!fromSlot.isEmpty() && !this.games.allowDrop(player, fromSlot))
                || (!fromCursor.isEmpty()
                && !this.games.allowDrop(player, fromCursor))) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onRespawn(final RespawnPlayerEvent event) {
        this.games.prepareRespawn(event);
    }

    @Listener
    public void onRespawnPost(final RespawnPlayerEvent.Post event) {
        this.games.finishRespawn(event);
    }

    @Listener
    public void onSwapHand(final ChangeInventoryEvent.SwapHand event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player != null && this.games.inventoryLocked(player)) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onPickup(final ChangeInventoryEvent.Pickup.Pre event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player == null || this.games.arenaFor(player).isEmpty()) {
            return;
        }
        final ItemStack stack = event.originalStack().asMutable();
        final InventoryService.PickupResult result =
                this.games.pickup(player, stack);
        event.setCancelled(true);
        if (result.placed() <= 0) {
            return;
        }
        if (result.remaining() <= 0) {
            event.item().remove();
        } else {
            final ItemStack remaining = stack.copy();
            remaining.setQuantity(result.remaining());
            event.item().offer(Keys.ITEM_STACK_SNAPSHOT, remaining.asImmutable());
        }
    }

    @Listener
    public void onBlockChange(final ChangeBlockEvent.All event) {
        for (final org.spongepowered.api.block.transaction.BlockTransaction transaction :
                event.transactions()) {
            if (transaction.original().location().isEmpty()
                    || transaction.original().location().get().world() == null) {
                continue;
            }
            final ServerLocation location = transaction.original().location().get();
            final ServerPlayer player = event.cause().first(ServerPlayer.class)
                    .orElse(null);
            if (player == null) {
                // 非玩家来源破坏黑曜石同样视为 C4 被拆除，必须清掉安放记录。
                if (transaction.operation().equals(
                        org.spongepowered.api.block.transaction.Operations.BREAK.get())) {
                    this.games.c4BlockRemoved(location);
                }
                continue;
            }
            if (!this.games.blockIsC4(player, location)) {
                continue;
            }
            if (!transaction.operation().equals(
                    org.spongepowered.api.block.transaction.Operations.BREAK.get())) {
                event.setCancelled(true);
                continue;
            }
            final PlayerMatchState state = this.games.arenaFor(player)
                    .map(arena -> arena.player(player.uniqueId())).orElse(null);
            if (state != null && state.team() == GameTeam.CT) {
                this.games.defuse(player);
            } else {
                event.setCancelled(true);
            }
        }
    }

    @Listener
    public void onDigC4(final InteractBlockEvent.Primary.Start event) {
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player == null || event.block().location().isEmpty()
                || !this.games.blockIsC4(player,
                event.block().location().orElseThrow())) {
            return;
        }
        final PlayerMatchState state = this.games.arenaFor(player)
                .map(arena -> arena.player(player.uniqueId())).orElse(null);
        if (state == null || state.team() != GameTeam.CT) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onChat(final PlayerChatEvent.Submit event) {
        final ServerPlayer player = event.player().orElse(null);
        if (player == null || this.games.arenaFor(player).isEmpty()) {
            return;
        }
        if (!this.games.chatAllowed(player)) {
            event.setCancelled(true);
            player.sendMessage(Component.text("阵亡玩家不能发言。",
                    NamedTextColor.RED));
            return;
        }
        final PlayerMatchState state = this.games.arenaFor(player)
                .map(arena -> arena.player(player.uniqueId())).orElse(null);
        if (state != null && state.team() != null) {
            event.setSender(Component.text(player.name(), state.team().color()));
        }
        event.setFilter(recipient -> this.games.sameTeamChat(player, recipient));
    }

    /**
     * 重新登录的落点直接改为主世界出生点，避免先落进（可能正在还原的）
     * 竞技场世界。真正的背包/模式重置在 {@link ServerSideConnectionEvent.Join}。
     */
    @Listener
    public void onLogin(final ServerSideConnectionEvent.Login event) {
        this.games.rejoinSpawn(event.user().uniqueId(), event.fromLocation())
                .ifPresent(event::setToLocation);
    }

    @Listener
    public void onJoin(final ServerSideConnectionEvent.Join event) {
        this.games.handleRejoin(event.player());
    }

    /** 正常退出游戏时立即按“离开对局”处理（服务器线程，实体仍有效）。 */
    @Listener
    public void onLeave(final ServerSideConnectionEvent.Leave event) {
        this.games.disconnect(event.player().uniqueId());
    }

    @Listener
    public void onDisconnect(final ServerSideConnectionEvent.Disconnect event) {
        event.profile().ifPresent(profile ->
                this.games.disconnect(profile.uuid()));
    }

    @Listener
    public void onShopClick(final ClickContainerEvent event) {
        this.games.shopMenus().click(event);
        this.arenaMenus.click(event);
        if (event.isCancelled() || event instanceof ClickContainerEvent.Drop) {
            return;
        }
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player != null && this.games.inventoryLocked(player)) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onShopClose(final org.spongepowered.api.event.item.inventory.container
            .InteractContainerEvent.Close event) {
        this.games.shopMenus().close(event);
        this.arenaMenus.close(event);
    }
}
