// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.cubedstrike.api.item.ItemCreationProvider;
import org.cubedstrike.api.item.ItemCreationSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.UUID;

/**
 * Platform-specialized NeoForge implementation of {@link ItemCreationProvider} registered at
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#PRIORITY_PLATFORM_SPECIALIZED} ({@code 1000}).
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
}
