// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.api.bot.ShopCatalogItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BuyStrategyTest {

    @Test
    void buysArmorPrimaryAmmoDefuserOnFullBuy() {
        final List<ShopCatalogItem> catalog = List.of(
                new ShopCatalogItem("ak47.toml", "AK-47", "MAIN", 2700, "tacz:modern_kinetic_gun", "mcs2:cs_ak47", true),
                new ShopCatalogItem("usp.toml", "USP", "SUB", 500, "tacz:modern_kinetic_gun", "mcs2:cs_usp", true),
                new ShopCatalogItem("ammo.toml", "7.62", "MAIN_AMMO", 100, "tacz:ammo", "mcs2:762", true),
                new ShopCatalogItem("vest.toml", "Vest", "CHESTPLATE", 650, "minecraft:iron_chestplate", "", true),
                new ShopCatalogItem("helm.toml", "Helm", "HELMET", 350, "minecraft:iron_helmet", "", true),
                new ShopCatalogItem("defuser.toml", "Defuser", "SPECIAL", 400, "minecraft:diamond_pickaxe", "", true),
                new ShopCatalogItem("flash.toml", "Flash", "THROWABLE", 200, "lrtactical:throwable", "flash", true)
        );

        final List<String> ctFull = BuyStrategy.planPurchases(
                5000, "CT", BotDifficulty.EXPERT, false, catalog);
        assertTrue(ctFull.contains("vest.toml"));
        assertTrue(ctFull.contains("helm.toml"));
        assertTrue(ctFull.contains("ak47.toml"));
        assertTrue(ctFull.contains("ammo.toml"));
        assertTrue(ctFull.contains("defuser.toml"));

        final List<String> tEco = BuyStrategy.planPurchases(
                800, "T", BotDifficulty.NORMAL, false, catalog);
        assertFalse(tEco.contains("ak47.toml"));
        assertTrue(tEco.contains("usp.toml"));
    }
}
