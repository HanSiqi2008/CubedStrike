// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.api.bot.ShopCatalogItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Pure economy purchase planner that picks shop items from the host's live catalog
 * based on remaining money, team, difficulty, and {@link BotPersonality}.
 */
public final class BuyStrategy {
    private BuyStrategy() {
    }

    public static List<String> planPurchases(
            final int startMoney,
            final String team,
            final BotDifficulty difficulty,
            final boolean hasPrimaryWeapon,
            final List<ShopCatalogItem> catalog
    ) {
        return planPurchases(startMoney, team, difficulty, BotPersonality.RIFLER,
                hasPrimaryWeapon, false, false, false, catalog, new Random(0L));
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
        return planPurchases(startMoney, team, difficulty, BotPersonality.RIFLER,
                hasPrimaryWeapon, hasChestplate, hasHelmet, hasDefuser, catalog, new Random(0L));
    }

    public static List<String> planPurchases(
            final int startMoney,
            final String team,
            final BotDifficulty difficulty,
            final BotPersonality personality,
            final boolean hasPrimaryWeapon,
            final boolean hasChestplate,
            final boolean hasHelmet,
            final boolean hasDefuser,
            final List<ShopCatalogItem> catalog,
            final Random rng
    ) {
        if (catalog == null || catalog.isEmpty() || startMoney <= 0) {
            return List.of();
        }
        final BotPersonality role = personality == null ? BotPersonality.RIFLER : personality;
        final Random random = rng == null ? new Random(0L) : rng;
        int budget = startMoney;
        final List<String> chosen = new ArrayList<>();

        // SNIPER saving for AWP: if no primary yet and money is close to AWP (3200..4749),
        // occasionally eco (skip primary) so next round can afford the AWP.
        final ShopCatalogItem awp = findMatching(catalog, "MAIN", List.of("awp"), Integer.MAX_VALUE);
        final boolean savingForAwp = role.saveForAwp()
                && !hasPrimaryWeapon
                && awp != null
                && budget < awp.price()
                && budget >= awp.price() - 1550
                && random.nextDouble() < 0.45d;

        // 1. Armor (chestplate + helmet) when missing and affordable (skip in pistol/eco round).
        if (budget >= 1000 && !savingForAwp) {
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

        // 2. Primary weapon chosen according to personality + team preference + weighted randomness.
        boolean boughtPrimary = hasPrimaryWeapon;
        if (!hasPrimaryWeapon && !savingForAwp && budget >= role.ecoThreshold()) {
            final ShopCatalogItem primary = pickPrimaryWeapon(catalog, team, role, budget, random);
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

        // 5. CT defuser (SPECIAL) when missing and affordable (SUPPORT prioritizes defuser even earlier).
        if ("CT".equalsIgnoreCase(team) && !hasDefuser) {
            final ShopCatalogItem defuser = findBestAffordable(catalog, "SPECIAL", budget);
            if (defuser != null) {
                chosen.add(defuser.id());
                budget -= defuser.price();
            }
        }

        // 6. Utility (throwables) for HARD/PROFESSIONAL or SUPPORT/LURKER bots with spare money.
        if ((difficulty.useUtility() || role == BotPersonality.SUPPORT || role == BotPersonality.LURKER)
                && budget >= 300) {
            final int utilBudget = budget;
            final List<ShopCatalogItem> utils = catalog.stream()
                    .filter(item -> item.inventoryType().equalsIgnoreCase("THROWABLE"))
                    .filter(item -> item.price() <= utilBudget)
                    .toList();
            if (!utils.isEmpty()) {
                chosen.add(utils.get(random.nextInt(utils.size())).id());
            }
        }

        return chosen;
    }

    private static ShopCatalogItem pickPrimaryWeapon(
            final List<ShopCatalogItem> catalog,
            final String team,
            final BotPersonality role,
            final int budget,
            final Random random
    ) {
        final List<ShopCatalogItem> affordable = catalog.stream()
                .filter(item -> item.inventoryType().equalsIgnoreCase("MAIN"))
                .filter(item -> item.price() <= budget)
                .toList();
        if (affordable.isEmpty()) {
            return null;
        }
        // Assign preference weights based on personality keywords, team flavor, and price tier.
        final double[] weights = new double[affordable.size()];
        double totalWeight = 0.0d;
        for (int i = 0; i < affordable.size(); i++) {
            final ShopCatalogItem item = affordable.get(i);
            final String key = (item.id() + " " + item.displayName() + " " + item.detailId())
                    .toLowerCase(Locale.ROOT);
            double w = 1.0d;
            // Personality keyword match (earlier keywords weigh much higher).
            final List<String> prefs = role.preferredWeaponKeywords();
            for (int k = 0; k < prefs.size(); k++) {
                if (key.contains(prefs.get(k))) {
                    w += (prefs.size() - k) * 4.5d;
                    break;
                }
            }
            // Team flavor: CTs prefer M4/AUG slightly more, Ts prefer AK-47 slightly more.
            if ("CT".equalsIgnoreCase(team) && (key.contains("m4") || key.contains("aug"))) {
                w += 3.0d;
            } else if ("T".equalsIgnoreCase(team) && key.contains("ak")) {
                w += 3.0d;
            }
            // Mildly favor higher-tier affordable guns without making them 100% deterministic.
            w += item.price() / 2000.0d;
            weights[i] = w;
            totalWeight += w;
        }
        double roll = random.nextDouble() * totalWeight;
        for (int i = 0; i < affordable.size(); i++) {
            roll -= weights[i];
            if (roll <= 0.0d) {
                return affordable.get(i);
            }
        }
        return affordable.get(affordable.size() - 1);
    }

    private static ShopCatalogItem findMatching(
            final List<ShopCatalogItem> catalog,
            final String inventoryType,
            final List<String> keywords,
            final int budget
    ) {
        for (final ShopCatalogItem item : catalog) {
            if (!item.inventoryType().equalsIgnoreCase(inventoryType) || item.price() > budget) {
                continue;
            }
            final String key = (item.id() + " " + item.displayName() + " " + item.detailId())
                    .toLowerCase(Locale.ROOT);
            for (final String kw : keywords) {
                if (key.contains(kw)) {
                    return item;
                }
            }
        }
        return null;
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
