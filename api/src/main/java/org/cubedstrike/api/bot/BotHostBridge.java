// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Host bridge exposed by CubedStrike (Sponge) for the optional NeoForge bot extension.
 *
 * <p>Provides direct server-authoritative match snapshots and controlled match actions
 * (join, leave, team preference, shop purchase, team radio) without duplicating host
 * game rules inside the bot mod.</p>
 */
public interface BotHostBridge {

    List<String> listEnabledArenas();

    List<String> listAllArenas();

    Optional<ArenaBotSnapshot> arenaSnapshot(String arenaName);

    Optional<String> arenaOfPlayer(UUID playerId);

    Optional<BotPlayerSnapshot> playerSnapshot(UUID playerId);

    List<ActiveSmokeSnapshot> activeSmokes(String arenaName);

    long remainingFlashMs(UUID playerId);

    /**
     * Checks whether the given online player holds the specified administrative permission node
     * (delegating to Sponge's active permission provider when an external plugin such as LuckPerms
     * is installed, or falling back to vanilla OP level 3+ otherwise).
     */
    default boolean hasPermission(final UUID playerId, final String permissionNode) {
        return false;
    }

    /**
     * Runs host-side pre-login initialization (e.g. firing Sponge {@code ServerSideConnectionEvent.Auth})
     * so permission plugins such as LuckPerms preload the bot's user data before {@code placeNewPlayer}.
     */
    default void prepareBotLogin(final UUID botId, final String botName) {
    }

    BotActionResult joinArena(UUID botId, String arenaName, String preferredTeam);

    BotActionResult leaveArena(UUID botId);

    BotActionResult purchaseItem(UUID botId, String shopEntryId);

    List<ShopCatalogItem> availableShopItems(UUID botId);

    void sendTeamRadio(UUID botId, String message);
}
