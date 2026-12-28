// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import java.util.Random;

/**
 * Randomly assigned per-bot personality archetype governing weapon preference, economy discipline,
 * combat aggression, stealth tendencies, and aim/reaction modifiers.
 */
public enum BotPersonality {
    ENTRY(
            "突破手",
            1700,
            List.of("ak", "m4", "aug"),
            0.86d,
            1.10f,
            0.05f,
            0.85f,
            0.10f,
            0.70d,
            true,
            false
    ),
    RIFLER(
            "步枪手",
            2200,
            List.of("m4", "ak", "aug"),
            1.00d,
            0.95f,
            0.05f,
            0.55f,
            0.25f,
            1.00d,
            false,
            false
    ),
    SNIPER(
            "狙击手",
            2600,
            List.of("awp", "aug", "m4"),
            0.95d,
            0.70f,
            0.12f,
            0.25f,
            0.30f,
            1.45d,
            false,
            true
    ),
    LURKER(
            "老六",
            2100,
            List.of("m4", "ak", "aug"),
            0.98d,
            0.90f,
            0.04f,
            0.40f,
            0.75f,
            1.25d,
            false,
            false
    ),
    BREACHER(
            "冲锋手",
            1500,
            List.of("shotgun", "霰弹", "ak", "m4"),
            0.90d,
            1.20f,
            -0.05f,
            0.95f,
            0.05f,
            0.65d,
            true,
            false
    ),
    SUPPORT(
            "辅助",
            2300,
            List.of("m4", "aug", "ak"),
            1.05d,
            1.00f,
            0.00f,
            0.45f,
            0.35f,
            1.15d,
            false,
            false
    );

    private final String displayName;
    private final int ecoThreshold;
    private final List<String> preferredWeaponKeywords;
    private final double reactionMultiplier;
    private final float aimNoiseMultiplier;
    private final float headshotBiasDelta;
    private final float aggression;
    private final float stealthBias;
    private final double holdTimeMultiplier;
    private final boolean preferCloseAnchor;
    private final boolean saveForAwp;

    BotPersonality(
            final String displayName,
            final int ecoThreshold,
            final List<String> preferredWeaponKeywords,
            final double reactionMultiplier,
            final float aimNoiseMultiplier,
            final float headshotBiasDelta,
            final float aggression,
            final float stealthBias,
            final double holdTimeMultiplier,
            final boolean preferCloseAnchor,
            final boolean saveForAwp
    ) {
        this.displayName = displayName;
        this.ecoThreshold = ecoThreshold;
        this.preferredWeaponKeywords = preferredWeaponKeywords;
        this.reactionMultiplier = reactionMultiplier;
        this.aimNoiseMultiplier = aimNoiseMultiplier;
        this.headshotBiasDelta = headshotBiasDelta;
        this.aggression = aggression;
        this.stealthBias = stealthBias;
        this.holdTimeMultiplier = holdTimeMultiplier;
        this.preferCloseAnchor = preferCloseAnchor;
        this.saveForAwp = saveForAwp;
    }

    public String displayName() {
        return this.displayName;
    }

    public int ecoThreshold() {
        return this.ecoThreshold;
    }

    public List<String> preferredWeaponKeywords() {
        return this.preferredWeaponKeywords;
    }

    public double reactionMultiplier() {
        return this.reactionMultiplier;
    }

    public float aimNoiseMultiplier() {
        return this.aimNoiseMultiplier;
    }

    public float headshotBiasDelta() {
        return this.headshotBiasDelta;
    }

    public float aggression() {
        return this.aggression;
    }

    public float stealthBias() {
        return this.stealthBias;
    }

    public double holdTimeMultiplier() {
        return this.holdTimeMultiplier;
    }

    public boolean preferCloseAnchor() {
        return this.preferCloseAnchor;
    }

    public boolean saveForAwp() {
        return this.saveForAwp;
    }

    public static BotPersonality random(final Random rng) {
        final BotPersonality[] all = values();
        return all[rng.nextInt(all.length)];
    }
}
