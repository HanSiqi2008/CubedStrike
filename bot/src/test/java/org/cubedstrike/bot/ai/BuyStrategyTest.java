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
                5000, "CT", BotDifficulty.PROFESSIONAL, false, catalog);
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

    @Test
    void respectsPersonalityWeaponPreferencesAndNoDuplicateArmor() {
        final List<ShopCatalogItem> catalog = List.of(
                new ShopCatalogItem("gun-ak47.toml", "AK-47", "MAIN", 2700, "tacz:modern_kinetic_gun", "mcs2:cs_ak", true),
                new ShopCatalogItem("gun-m4a1.toml", "M4A1", "MAIN", 3100, "tacz:modern_kinetic_gun", "mcs2:cs_m4a1", true),
                new ShopCatalogItem("gun-awp.toml", "AWP", "MAIN", 4750, "tacz:modern_kinetic_gun", "mcs2:cs_awp", true),
                new ShopCatalogItem("gun-shotgun.toml", "霰弹枪", "MAIN", 2200, "tacz:modern_kinetic_gun", "mcs2:shotgun", true),
                new ShopCatalogItem("vest.toml", "Vest", "CHESTPLATE", 650, "minecraft:iron_chestplate", "", true),
                new ShopCatalogItem("helm.toml", "Helm", "HELMET", 350, "minecraft:iron_helmet", "", true)
        );

        // Already wearing chestplate + helmet: must not buy duplicate armor.
        final List<String> noDup = BuyStrategy.planPurchases(
                6000, "CT", BotDifficulty.HARD, BotPersonality.RIFLER,
                true, true, true, true, catalog, new java.util.Random(42L));
        assertFalse(noDup.contains("vest.toml"));
        assertFalse(noDup.contains("helm.toml"));

        // Verify BotDifficulty aliases & 4 canonical tiers.
        assertTrue(BotDifficulty.parseOrDefault("simple", null) == BotDifficulty.SIMPLE);
        assertTrue(BotDifficulty.parseOrDefault("professional", null) == BotDifficulty.PROFESSIONAL);
        assertTrue(BotDifficulty.parseOrDefault("easy", null) == BotDifficulty.SIMPLE);
        assertTrue(BotDifficulty.parseOrDefault("expert", null) == BotDifficulty.PROFESSIONAL);
    }

    @Test
    void prioritizesRifleOverFullArmorAndScalesEcoDisciplineByDifficulty() {
        final List<ShopCatalogItem> catalog = List.of(
                new ShopCatalogItem("gun-ak47.toml", "AK-47", "MAIN", 2700, "tacz:modern_kinetic_gun", "mcs2:cs_ak", true),
                new ShopCatalogItem("gun-m4a1.toml", "M4A1", "MAIN", 3100, "tacz:modern_kinetic_gun", "mcs2:cs_m4a1", true),
                new ShopCatalogItem("gun-shotgun.toml", "霰弹枪", "MAIN", 2200, "tacz:modern_kinetic_gun", "mcs2:shotgun", true),
                new ShopCatalogItem("vest.toml", "Vest", "CHESTPLATE", 650, "minecraft:iron_chestplate", "", true),
                new ShopCatalogItem("helm.toml", "Helm", "HELMET", 350, "minecraft:iron_helmet", "", true),
                new ShopCatalogItem("defuser.toml", "Defuser", "SPECIAL", 400, "minecraft:diamond_pickaxe", "", true)
        );

        // With $3200, CT RIFLER must buy a rifle (M4A1 or AK-47) rather than burning $1000 on
        // full armor first and being forced onto a shotgun.
        final List<String> ct3200 = BuyStrategy.planPurchases(
                3200, "CT", BotDifficulty.HARD, BotPersonality.RIFLER,
                false, false, false, false, catalog, new java.util.Random(7L));
        assertTrue(ct3200.contains("gun-m4a1.toml") || ct3200.contains("gun-ak47.toml"));
        assertFalse(ct3200.contains("gun-shotgun.toml"));

        // With $2400 (cannot afford any rifle), PROFESSIONAL bots eco-save much more often than SIMPLE.
        int proEcoCount = 0;
        int simpleEcoCount = 0;
        final java.util.Random rngPro = new java.util.Random(123L);
        final java.util.Random rngSimple = new java.util.Random(123L);
        for (int i = 0; i < 40; i++) {
            if (BuyStrategy.planPurchases(2400, "CT", BotDifficulty.PROFESSIONAL, BotPersonality.RIFLER,
                    false, false, false, false, catalog, rngPro).isEmpty()) {
                proEcoCount++;
            }
            if (BuyStrategy.planPurchases(2400, "CT", BotDifficulty.SIMPLE, BotPersonality.RIFLER,
                    false, false, false, false, catalog, rngSimple).isEmpty()) {
                simpleEcoCount++;
            }
        }
        assertTrue(proEcoCount > 20, "PROFESSIONAL should eco-save when unable to afford a rifle");
        assertTrue(simpleEcoCount == 0, "SIMPLE should not eco-save");
    }
}
