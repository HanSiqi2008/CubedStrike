// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.cubedstrike.api.item.ItemCreationProvider;
import org.cubedstrike.api.item.ItemCreationSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.UUID;

/**
 * Platform-specialized NeoForge implementation of {@link ItemCreationProvider} registered at
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#IMPL_PRIORITY_GAMEPLATFORM}.
 *
 * <p>Parses vanilla and modded 1.21.1 item component specs directly through vanilla
 * {@link ItemParser} using the active server's registry access, without executing
 * {@code /item replace} or touching any player's offhand slot.</p>
 */
public final class NeoForgeItemCreationProvider implements ItemCreationProvider {
    public static final String ID = "neoforge";
    private static final Logger LOGGER = LoggerFactory.getLogger(NeoForgeItemCreationProvider.class);

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Optional<Object> createNativeItemStack(
            final UUID contextPlayerId,
            final ItemCreationSpec spec
    ) {
        final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return Optional.empty();
        }
        final String fullSpec = spec.fullSpec();
        try {
            final ItemParser parser = new ItemParser(server.registryAccess());
            final ItemParser.ItemResult parsed = parser.parse(new StringReader(fullSpec));
            final ItemStack stack = new ItemStack(parsed.item(), 1);
            stack.applyComponents(parsed.components());
            if (stack.isEmpty()) {
                return Optional.empty();
            }
            stack.setCount(Math.min(spec.count(), stack.getMaxStackSize()));
            return Optional.of(stack);
        } catch (final CommandSyntaxException | RuntimeException error) {
            LOGGER.error("Failed to parse item spec '{}' via NeoForge ItemParser: {}",
                    fullSpec, error.getMessage());
            return Optional.empty();
        }
    }

    private static final String[] DETAIL_KEYS = {
            "GunId", "AmmoId", "MeleeWeaponId", "ThrowableId", "AttachmentId"
    };

    @Override
    public int maxStackSize(final Object nativeItemStack) {
        if (nativeItemStack instanceof ItemStack stack && !stack.isEmpty()) {
            return stack.getMaxStackSize();
        }
        return -1;
    }

    @Override
    public Optional<String> itemDetailId(final Object nativeItemStack) {
        if (!(nativeItemStack instanceof ItemStack stack) || stack.isEmpty()) {
            return Optional.empty();
        }
        final CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData == null || customData.isEmpty()) {
            return Optional.empty();
        }
        final CompoundTag tag = customData.copyTag();
        for (final String key : DETAIL_KEYS) {
            if (tag.contains(key)) {
                final String value = tag.getString(key);
                if (!value.isBlank()) {
                    return Optional.of(value);
                }
            }
        }
        return Optional.empty();
    }

    @Override
    public void syncPlayerInventory(final UUID playerId) {
        final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || playerId == null) {
            return;
        }
        final ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null) {
            return;
        }
        player.getInventory().setChanged();
        player.inventoryMenu.broadcastFullState();
    }
}
