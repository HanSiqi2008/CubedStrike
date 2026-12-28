// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.api.bot.ShopCatalogItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure economy purchase planner that picks shop items from the host's live catalog
 * based on remaining money, team, and difficulty.
 */
public final class BuyStrategy {
    private static final int ECO_THRESHOLD = 2000;

    private BuyStrategy() {
    }

    /**
     * Returns an ordered list of shop item IDs to buy during the PREPARE phase.
     */
    public static List<String> planPurchases(
            final int startMoney,
            final String team,
            final BotDifficulty difficulty,
            final boolean hasPrimaryWeapon,
            final List<ShopCatalogItem> catalog
    ) {
        return planPurchases(startMoney, team, difficulty,
                hasPrimaryWeapon, false, false, false, catalog);
    }

    public static List<String> planPurchases(
            final int startMoney,
            final String team,
            final BotDifficulty difficulty,
            final boolean hasPrimaryWeapon,
            final boolean hasChestplate,
            final boolean hasHelmet,
            final boolean hasDefuser,
            final List<ShopCatalogItem> catalog
    ) {
        if (catalog == null || catalog.isEmpty() || startMoney <= 0) {
            return List.of();
        }
        int budget = startMoney;
        final List<String> chosen = new ArrayList<>();

        // 1. Armor (chestplate + helmet) when missing and affordable (skip in pistol/eco round).
        if (budget >= 1000) {
            if (!hasChestplate) {
                final ShopCatalogItem chest = findBestAffordable(catalog, "CHESTPLATE", budget);
                if (chest != null) {
                    chosen.add(chest.id());
                    budget -= chest.price();
                }
            }
            if (!hasHelmet) {
                final ShopCatalogItem helmet = findBestAffordable(catalog, "HELMET", budget);
                if (helmet != null && budget >= helmet.price()) {
                    chosen.add(helmet.id());
                    budget -= helmet.price();
                }
            }
        }

        // 2. Primary weapon if missing and above eco threshold (or affordable).
        boolean boughtPrimary = hasPrimaryWeapon;
        if (!hasPrimaryWeapon && budget >= ECO_THRESHOLD) {
            final ShopCatalogItem primary = findBestAffordable(catalog, "MAIN", budget);
            if (primary != null) {
                chosen.add(primary.id());
                budget -= primary.price();
                boughtPrimary = true;
            }
        }

        // 3. Fallback to secondary pistol if still no primary and budget allows.
        if (!boughtPrimary && budget >= 500) {
            final ShopCatalogItem sub = findBestAffordable(catalog, "SUB", budget);
            if (sub != null) {
                chosen.add(sub.id());
                budget -= sub.price();
            }
        }

        // 4. Ammo for primary if we have one.
        if (boughtPrimary) {
            final ShopCatalogItem mainAmmo = findCheapestAffordable(catalog, "MAIN_AMMO", budget);
            if (mainAmmo != null) {
                chosen.add(mainAmmo.id());
                budget -= mainAmmo.price();
            }
        }

        // 5. CT defuser (SPECIAL) when missing and affordable.
        if ("CT".equalsIgnoreCase(team) && !hasDefuser) {
            final ShopCatalogItem defuser = findBestAffordable(catalog, "SPECIAL", budget);
            if (defuser != null) {
                chosen.add(defuser.id());
                budget -= defuser.price();
            }
        }

        // 6. Utility (throwables) for HARD/EXPERT bots with spare money.
        if (difficulty.useUtility() && budget >= 300) {
            final ShopCatalogItem util = findCheapestAffordable(catalog, "THROWABLE", budget);
            if (util != null) {
                chosen.add(util.id());
            }
        }

        return chosen;
    }

    private static ShopCatalogItem findBestAffordable(
            final List<ShopCatalogItem> catalog,
            final String inventoryType,
            final int budget
    ) {
        return catalog.stream()
                .filter(item -> item.inventoryType().equalsIgnoreCase(inventoryType))
                .filter(item -> item.price() <= budget)
                .max(Comparator.comparingInt(ShopCatalogItem::price))
                .orElse(null);
    }

    private static ShopCatalogItem findCheapestAffordable(
            final List<ShopCatalogItem> catalog,
            final String inventoryType,
            final int budget
    ) {
        return catalog.stream()
                .filter(item -> item.inventoryType().equalsIgnoreCase(inventoryType))
                .filter(item -> item.price() <= budget)
                .min(Comparator.comparingInt(ShopCatalogItem::price))
                .orElse(null);
    }

    public static boolean isPistolOrSmg(final String detailId) {
        if (detailId == null) {
            return false;
        }
        final String lower = detailId.toLowerCase(Locale.ROOT);
        return lower.contains("usp") || lower.contains("glock") || lower.contains("deagle")
                || lower.contains("p250") || lower.contains("mp5") || lower.contains("p90");
    }
}
