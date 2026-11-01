package org.cubedstrike.shop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.ArenaStatus;
import org.cubedstrike.game.GameManager;
import org.cubedstrike.game.GamePhase;
import org.spongepowered.api.data.Keys;
import org.cubedstrike.command.CommandPermissionGate;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.item.inventory.container.ClickContainerEvent;
import org.spongepowered.api.event.item.inventory.container.InteractContainerEvent;
import org.spongepowered.api.item.ItemTypes;
import org.spongepowered.api.item.inventory.ContainerTypes;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.type.ViewableInventory;
import org.spongepowered.plugin.PluginContainer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ArenaMenuService {
    private final PluginContainer plugin;
    private final GameManager games;
    private final Map<UUID, Map<Integer, String>> sessions = new HashMap<>();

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
        menu.offer(Keys.DISPLAY_NAME, Component.text("选择竞技场"));
        final Map<Integer, String> slots = new HashMap<>();
        final List<ArenaRuntime> available = this.games.arenas().values().stream()
                .filter(arena -> arena.config().map().enabled())
                .filter(arena -> arena.phase() == GamePhase.LOBBY)
                .filter(arena -> arena.status() == ArenaStatus.AVAILABLE
                        || arena.status() == ArenaStatus.IN_GAME)
                .limit(54)
                .toList();
        int slot = 0;
        for (final ArenaRuntime arena : available) {
            final ItemStack item = ItemStack.of(ItemTypes.COMPASS);
            item.offer(Keys.CUSTOM_NAME, Component.text(
                    arena.config().map().displayName(), NamedTextColor.AQUA));
            item.offer(Keys.LORE, List.of(
                    Component.text("玩家: " + arena.players().size() + "/"
                            + arena.config().rule().maxPlayer()),
                    Component.text("点击加入", NamedTextColor.GREEN)));
            menu.set(slot, item);
            slots.put(slot, arena.name());
            slot++;
        }
        final UUID menuId = menu.get(Keys.UNIQUE_ID).orElseThrow();
        this.sessions.put(menuId, slots);
        player.openInventory(menu);
    }

    public void click(final ClickContainerEvent event) {
        final UUID id = event.container().get(Keys.UNIQUE_ID).orElse(null);
        final Map<Integer, String> slots = id == null ? null : this.sessions.get(id);
        if (slots == null) {
            return;
        }
        event.setCancelled(true);
        final ServerPlayer player = event.cause().first(ServerPlayer.class)
                .orElse(null);
        if (player == null || event.slot().isEmpty()) {
            return;
        }
        final int index = event.slot().get().get(Keys.SLOT_INDEX).orElse(-1);
        final String arena = slots.get(index);
        if (arena == null) {
            return;
        }
        // 只接受真正的菜单槽位（玩家背包同样有 0-53 的槽位编号）。
        final var clicked = event.slot().get().peek();
        final var expectedName = this.games.arena(arena)
                .map(runtime -> Component.text(
                        runtime.config().map().displayName(), NamedTextColor.AQUA));
        if (clicked.isEmpty() || expectedName.isEmpty()
                || !clicked.get(Keys.CUSTOM_NAME).equals(expectedName)) {
            return;
        }
        try {
            CommandPermissionGate.requireUser(event.cause(), "cs.join");
        } catch (final IllegalStateException error) {
            player.sendMessage(Component.text(error.getMessage(), NamedTextColor.RED));
            return;
        }
        player.closeInventory();
        this.games.join(player, arena).ifPresent(message ->
                player.sendMessage(Component.text(message, NamedTextColor.RED)));
    }

    public void close(final InteractContainerEvent.Close event) {
        event.container().get(Keys.UNIQUE_ID).ifPresent(this.sessions::remove);
    }
}
