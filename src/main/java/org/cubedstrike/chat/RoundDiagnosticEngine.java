// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.chat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/**
 * End-of-round highlight / diagnostic generator powered by {@link WeightedMessageSelector}
 * ({@code applicable + priority + dramatic}).
 */
public final class RoundDiagnosticEngine {
    private static final int CLUTCH_DEFUSE_MAX_SECONDS = 3;
    private static final int ALL_HEADSHOT_MIN_KILLS = 2;
    private static final int STOLEN_KILL_MIN_COUNT = 2;

    private final List<WeightedMessageSelector.Entry<RoundStats>> rules = new ArrayList<>();

    public RoundDiagnosticEngine() {
        this.registerDefaults();
    }

    public void registerRule(final WeightedMessageSelector.Entry<RoundStats> rule) {
        this.rules.add(Objects.requireNonNull(rule, "rule"));
    }

    public List<Component> evaluate(final RoundStats stats, final int maxEntries) {
        return this.evaluate(stats, maxEntries, ThreadLocalRandom.current());
    }

    public List<Component> evaluate(
            final RoundStats stats,
            final int maxEntries,
            final RandomGenerator random
    ) {
        return WeightedMessageSelector.selectTop(this.rules, stats, maxEntries, random);
    }

    private void registerDefaults() {
        this.registerRule(rule(
                "clutch_defuse", 95, 15,
                stats -> stats.clutchDefuse(CLUTCH_DEFUSE_MAX_SECONDS).isPresent(),
                stats -> {
                    final RoundStats.DefuseEvent defuse =
                            stats.clutchDefuse(CLUTCH_DEFUSE_MAX_SECONDS).orElseThrow();
                    return prefix().append(Component.text(
                            defuse.defuserName() + " 距离极限拆弹时间只剩下 "
                                    + defuse.remainingSeconds() + " 秒！",
                            NamedTextColor.AQUA));
                }));

        this.registerRule(rule(
                "all_headshots", 85, 20,
                stats -> stats.allHeadshotPlayer(ALL_HEADSHOT_MIN_KILLS).isPresent(),
                stats -> prefix().append(Component.text(
                        stats.allHeadshotPlayer(ALL_HEADSHOT_MIN_KILLS).orElseThrow()
                                + " 这个回合次次爆头！",
                        NamedTextColor.GOLD))));

        this.registerRule(rule(
                "one_hp_clutch_kill", 80, 20,
                stats -> stats.lowHealthKill().isPresent(),
                stats -> {
                    final RoundStats.LowHealthKill kill = stats.lowHealthKill().orElseThrow();
                    return prefix().append(Component.text(
                            kill.killerName() + " 在只剩下一滴血时杀死了 "
                                    + kill.victimName() + "！",
                            NamedTextColor.YELLOW));
                }));

        this.registerRule(rule(
                "knife_in_gunfight", 75, 25,
                stats -> stats.knifeInGunfightVictim().isPresent(),
                stats -> prefix().append(Component.text(
                        stats.knifeInGunfightVictim().orElseThrow()
                                + " 在枪战时错误的拿出了一把刀！",
                        NamedTextColor.LIGHT_PURPLE))));

        this.registerRule(rule(
                "kill_stolen", 70, 25,
                stats -> stats.stolenKills(STOLEN_KILL_MIN_COUNT).isPresent(),
                stats -> {
                    final RoundStats.StolenKillSummary stolen =
                            stats.stolenKills(STOLEN_KILL_MIN_COUNT).orElseThrow();
                    return prefix().append(Component.text(
                            stolen.ownerName() + " 的人头都被 "
                                    + stolen.thiefName() + " 抢走了！",
                            NamedTextColor.GRAY));
                }));
    }

    private static Component prefix() {
        return Component.text("[回合结算] ", NamedTextColor.GOLD);
    }

    private static WeightedMessageSelector.Entry<RoundStats> rule(
            final String id,
            final int priority,
            final int dramatic,
            final Predicate<RoundStats> applicable,
            final Function<RoundStats, Component> renderer
    ) {
        return new WeightedMessageSelector.Entry<>() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public int dramatic() {
                return dramatic;
            }

            @Override
            public boolean applicable(final RoundStats stats) {
                return applicable.test(stats);
            }

            @Override
            public Component render(final RoundStats stats) {
                return renderer.apply(stats);
            }
        };
    }
}
