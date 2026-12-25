// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.combat;

import java.util.Objects;
import java.util.UUID;

/**
 * Platform-agnostic context for a synchronous combat action guard check.
 *
 * @param providerId      Identifier of the emitting {@link CombatActionGuard}
 * @param playerId        UUID of the acting player (non-null)
 * @param actionType      Type of action being attempted (non-null)
 * @param itemId          Optional namespaced item id involved in the action
 * @param nativeItemStack Optional native item stack object (e.g. for checking plugin item markers)
 */
public record CombatActionContext(
        String providerId,
        UUID playerId,
        CombatActionType actionType,
        String itemId,
        Object nativeItemStack
) {
    public CombatActionContext {
        Objects.requireNonNull(providerId, "providerId");
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(actionType, "actionType");
    }
}
