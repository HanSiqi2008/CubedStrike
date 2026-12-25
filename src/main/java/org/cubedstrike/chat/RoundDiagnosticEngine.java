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
    private static final int FAST_ROUND_MAX_SECONDS = 25;
    private static final int EARLY_DEATH_MAX_SECONDS = 8;
    private static final double ZERO_KILL_MIN_DAMAGE = 150.0d;
    private static final int ZERO_DAMAGE_MIN_SHOTS = 20;
    private static final int C4_MULTI_KILL_MIN = 2;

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
        // --- Legendary Easter Egg ---
        this.registerRule(rule(
                "c4_manual_void", 1000, 100,
                stats -> stats.c4ManualVoid().isPresent(),
                stats -> {
                    final RoundStats.C4ManualVoid info = stats.c4ManualVoid().orElseThrow();
                    return prefix().append(Component.text(
                            "在本回合开始后的第 " + info.dropSeconds() + " 秒，"
                                    + info.dropperName()
                                    + " 把 C4 丢了出去，也许他本来是打算传给队友的，可是好巧不巧，在第 "
                                    + info.voidSeconds()
                                    + " 秒的时候，C4 永远地离开了他们。CT 方购买的拆弹器在这个回合没有任何意义。",
                            NamedTextColor.RED));
                }));

        // --- Highlights ---
        this.registerRule(rule(
                "ace", 98, 10,
                stats -> stats.acePlayer().isPresent(),
                stats -> prefix().append(Component.text(
                        stats.acePlayer().orElseThrow() + " 一个人把对面全收了！",
                        NamedTextColor.LIGHT_PURPLE))));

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
                "clutch_1vn", 95, 15,
                stats -> stats.winningClutch().isPresent(),
                stats -> {
                    final RoundStats.ClutchCandidate clutch = stats.winningClutch().orElseThrow();
                    return prefix().append(Component.text(
                            clutch.playerName() + " 以一敌" + clutch.enemiesAlive()
                                    + " 完成了残局翻盘！",
                            NamedTextColor.GOLD));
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
                "flawless_round", 72, 15,
                stats -> stats.flawlessWinner().isPresent(),
                stats -> prefix()
                        .append(stats.flawlessWinner().orElseThrow().label())
                        .append(Component.text(" 零阵亡完美拿下本回合！", NamedTextColor.GREEN))));

        this.registerRule(rule(
                "fast_round", 70, 20,
                stats -> stats.fastRoundSeconds(FAST_ROUND_MAX_SECONDS).isPresent(),
                stats -> prefix().append(Component.text(
                        "本回合只打了 " + stats.fastRoundSeconds(FAST_ROUND_MAX_SECONDS).orElseThrow()
                                + " 秒！",
                        NamedTextColor.AQUA))));

        // --- Comedy / Dramatic moments ---
        this.registerRule(rule(
                "team_kill", 88, 20,
                stats -> stats.teamKill().isPresent(),
                stats -> {
                    final RoundStats.TeamKill tk = stats.teamKill().orElseThrow();
                    final String matchup = (stats.initialCtCount() > 0 && stats.initialTCount() > 0)
                            ? stats.initialCtCount() + "v" + stats.initialTCount()
                            : "5v5";
                    return prefix().append(Component.text(
                            tk.killerName() + " 觉得 " + matchup + " 太轻松，于是先干掉了队友 "
                                    + tk.victimName() + "！",
                            NamedTextColor.RED));
                }));

        this.registerRule(rule(
                "team_flash", 85, 25,
                stats -> stats.worstTeamFlash().isPresent(),
                stats -> {
                    final RoundStats.TeamFlashSummary flash = stats.worstTeamFlash().orElseThrow();
                    return prefix().append(Component.text(
                            flash.playerName() + " 一颗闪光弹精准致盲了 "
                                    + flash.count() + " 名队友！",
                            NamedTextColor.WHITE));
                }));

        this.registerRule(rule(
                "c4_multi_kill", 80, 20,
                stats -> stats.c4MultiKill(C4_MULTI_KILL_MIN).isPresent(),
                stats -> prefix().append(Component.text(
                        "C4 带走了 " + stats.c4MultiKill(C4_MULTI_KILL_MIN).orElseThrow()
                                + " 位舍不得离开现场的玩家！",
                        NamedTextColor.RED))));

        this.registerRule(rule(
                "knife_in_gunfight", 75, 25,
                stats -> stats.knifeInGunfightVictim().isPresent(),
                stats -> prefix().append(Component.text(
                        stats.knifeInGunfightVictim().orElseThrow()
                                + " 在枪战时错误的拿出了一把刀！",
                        NamedTextColor.LIGHT_PURPLE))));

        this.registerRule(rule(
                "reload_caught", 75, 25,
                stats -> stats.reloadCaughtVictim().isPresent(),
                stats -> prefix().append(Component.text(
                        stats.reloadCaughtVictim().orElseThrow()
                                + " 在最不该换弹的时候按下了 R！",
                        NamedTextColor.YELLOW))));

        this.registerRule(rule(
                "forgot_c4_plant", 75, 20,
                RoundStats::forgotToPlantC4,
                stats -> prefix().append(Component.text(
                        "T 方带着 C4 逛了一整局街，直到时间耗尽！",
                        NamedTextColor.RED))));

        this.registerRule(rule(
                "zero_kill_damage_leader", 72, 25,
                stats -> stats.zeroKillDamageLeader(ZERO_KILL_MIN_DAMAGE).isPresent(),
                stats -> {
                    final RoundStats.ZeroKillDamageLeader leader =
                            stats.zeroKillDamageLeader(ZERO_KILL_MIN_DAMAGE).orElseThrow();
                    return prefix().append(Component.text(
                            leader.playerName() + " 打出了 " + leader.damage()
                                    + " 点伤害，但一个头也没拿到！",
                            NamedTextColor.GRAY));
                }));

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

        this.registerRule(rule(
                "zero_damage_shooter", 68, 30,
                stats -> stats.zeroDamageShooter(ZERO_DAMAGE_MIN_SHOTS).isPresent(),
                stats -> {
                    final RoundStats.ZeroDamageShooter shooter =
                            stats.zeroDamageShooter(ZERO_DAMAGE_MIN_SHOTS).orElseThrow();
                    return prefix().append(Component.text(
                            shooter.playerName() + " 打空了 " + shooter.shots()
                                    + " 发子弹，成功威慑了空气！",
                            NamedTextColor.GRAY));
                }));

        this.registerRule(rule(
                "early_first_death", 65, 30,
                stats -> stats.earlyFirstDeath(EARLY_DEATH_MAX_SECONDS).isPresent(),
                stats -> {
                    final RoundStats.EarlyDeath early =
                            stats.earlyFirstDeath(EARLY_DEATH_MAX_SECONDS).orElseThrow();
                    return prefix().append(Component.text(
                            early.victimName() + " 开局 " + early.elapsedSeconds()
                                    + " 秒就领了盒饭，成为本回合首位观众！",
                            NamedTextColor.GRAY));
                }));
    }

    private static Component prefix() {
        return Component.text("[系统] ", NamedTextColor.GOLD);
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
