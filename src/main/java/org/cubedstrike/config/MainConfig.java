// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.util.List;

public record MainConfig(GameSettings game, TimeSettings time, EconomySettings economy,
        SpectatorSettings spectator, ChatSettings chat, AnalyzerSettings analyzer,
        List<KitItem> tKit, List<KitItem> ctKit) {

    public MainConfig {
        game = java.util.Objects.requireNonNull(game, "game");
        time = java.util.Objects.requireNonNull(time, "time");
        economy = java.util.Objects.requireNonNull(economy, "economy");
        spectator = java.util.Objects.requireNonNull(spectator, "spectator");
        chat = java.util.Objects.requireNonNull(chat, "chat");
        analyzer = java.util.Objects.requireNonNull(analyzer, "analyzer");
        tKit = List.copyOf(tKit);
        ctKit = List.copyOf(ctKit);
        for (final KitItem item : tKit) {
            if (item.inventoryType() == InventoryType.SHOP) {
                throw new IllegalArgumentException("Shop items cannot be in t-kit");
            }
        }
        for (final KitItem item : ctKit) {
            if (item.inventoryType() == InventoryType.SHOP) {
                throw new IllegalArgumentException("Shop items cannot be in ct-kit");
            }
        }
    }
}
