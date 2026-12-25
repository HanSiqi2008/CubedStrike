// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.chat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.config.ChatSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/**
 * Renders arena death broadcasts in either {@code basic} or {@code enhanced} mode.
 * Enhanced mode uses {@link WeightedMessageSelector} ({@code applicable + priority + dramatic})
 * for the base kill/death template and appends structured badges
 * ({@code [HEADSHOT]}, {@code [WALLBANG]}, {@code [BLIND]}, {@code [1 HP]},
 * {@code [ACE]} / {@code [COMBO N]}).
 */
public final class DeathMessageFormatter {
    private final List<WeightedMessageSelector.Entry<DeathMessageContext>> entries =
            new ArrayList<>();

    public DeathMessageFormatter() {
        this.registerDefaults();
    }

    public void registerEntry(
            final WeightedMessageSelector.Entry<DeathMessageContext> entry
    ) {
        this.entries.add(Objects.requireNonNull(entry, "entry"));
    }

    public Component format(
            final ChatSettings.DeathMessageMode mode,
            final DeathMessageContext context
    ) {
        return this.format(mode, context, ThreadLocalRandom.current());
    }

    public Component format(
            final ChatSettings.DeathMessageMode mode,
            final DeathMessageContext context,
            final RandomGenerator random
    ) {
        if (mode == ChatSettings.DeathMessageMode.BASIC) {
            return formatBasic(context);
        }
        final Component base = WeightedMessageSelector
                .selectBest(this.entries, context, random)
                .orElseGet(() -> formatBasic(context));
        return appendBadges(base, context);
    }

    private void registerDefaults() {
        this.registerEntry(simple(
                "friendly_fire_kill", 95, 10,
                ctx -> ctx.hasKiller() && ctx.friendlyFire(),
                ctx -> killer(ctx)
                        .append(Component.text(" 背刺了队友 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "blind_kill", 92, 15,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.attackerFlashed(),
                ctx -> Component.text("全白的 ", NamedTextColor.GRAY)
                        .append(killer(ctx))
                        .append(Component.text(" 居然蒙死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "knife_kill", 90, 15,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.knifeKill(),
                ctx -> killer(ctx)
                        .append(Component.text(" 羞辱性地刀死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "explosion_kill", 90, 10,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.isExplosion(),
                ctx -> killer(ctx)
                        .append(Component.text(" 炸死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "both_in_smoke_kill", 88, 15,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire()
                        && ctx.attackerInSmoke() && ctx.victimInSmoke(),
                ctx -> killer(ctx)
                        .append(Component.text(" 和 ", NamedTextColor.GRAY))
                        .append(victim(ctx))
                        .append(Component.text(" 在烟雾里撞了个满怀，结果 ", NamedTextColor.GRAY))
                        .append(victim(ctx))
                        .append(Component.text(" 倒了", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "wallbang_kill", 85, 15,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.isWallbang(),
                ctx -> killer(ctx)
                        .append(Component.text(" 隔墙穿死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "reload_caught_kill", 82, 20,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.victimReloading(),
                ctx -> victim(ctx)
                        .append(Component.text(" 换弹癌发作，被 ", NamedTextColor.GRAY))
                        .append(killer(ctx))
                        .append(Component.text(" 抓了个正着", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "fire_kill", 82, 10,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.isFireDamage(),
                ctx -> killer(ctx)
                        .append(Component.text(" 把 ", NamedTextColor.GRAY))
                        .append(victim(ctx))
                        .append(Component.text(" 烤成了焦炭", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "attacker_in_smoke_kill", 80, 15,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.attackerInSmoke(),
                ctx -> killer(ctx)
                        .append(Component.text(" 在烟雾中打死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "victim_in_smoke_kill", 80, 15,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.victimInSmoke(),
                ctx -> killer(ctx)
                        .append(Component.text(" 混烟带走了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "victim_flashed_kill", 78, 12,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.victimFlashed(),
                ctx -> killer(ctx)
                        .append(Component.text(" 趁着 ", NamedTextColor.GRAY))
                        .append(victim(ctx))
                        .append(Component.text(" 致盲将其带走", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "low_hp_kill", 75, 20,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.isLowHpKill(),
                ctx -> Component.text("丝血的 ", NamedTextColor.GRAY)
                        .append(killer(ctx))
                        .append(Component.text(" 反杀了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "long_range_kill", 65, 20,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.isLongRange(),
                ctx -> killer(ctx)
                        .append(Component.text(" 在千里之外点掉了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "point_blank_kill", 55, 20,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire() && ctx.isPointBlank(),
                ctx -> killer(ctx)
                        .append(Component.text(" 贴脸送走了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "default_kill", 10, 0,
                ctx -> ctx.hasKiller() && !ctx.friendlyFire(),
                ctx -> killer(ctx)
                        .append(Component.text(" 打死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "explosion_death", 65, 10,
                ctx -> !ctx.hasKiller() && ctx.isExplosion(),
                ctx -> victim(ctx)
                        .append(Component.text(" 被炸死了", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "fall_death", 60, 15,
                ctx -> !ctx.hasKiller() && ctx.isFallDamage(),
                ctx -> victim(ctx)
                        .append(Component.text(" 以为自己会飞", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "suicide_death", 55, 15,
                ctx -> !ctx.hasKiller() && ctx.suicide(),
                ctx -> victim(ctx)
                        .append(Component.text(" 自己把自己送走了", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "default_death", 10, 0,
                ctx -> !ctx.hasKiller(),
                ctx -> victim(ctx)
                        .append(Component.text(" 阵亡", NamedTextColor.GRAY))));
    }

    private static Component formatBasic(final DeathMessageContext context) {
        if (context.hasKiller() && !context.friendlyFire()) {
            return killer(context)
                    .append(Component.text(" 击败了 ", NamedTextColor.GRAY))
                    .append(victim(context));
        }
        return victim(context).append(Component.text(" 阵亡", NamedTextColor.GRAY));
    }

    private static Component appendBadges(
            final Component base,
            final DeathMessageContext context
    ) {
        if (!context.hasKiller() || context.friendlyFire()) {
            return base;
        }
        Component result = base;
        if (context.isHeadshot()) {
            result = result.append(Component.text(" [HEADSHOT]", NamedTextColor.RED));
        }
        if (context.isWallbang()) {
            result = result.append(Component.text(" [WALLBANG]", NamedTextColor.AQUA));
        }
        if (context.attackerFlashed()) {
            result = result.append(Component.text(" [BLIND]", NamedTextColor.WHITE));
        }
        if (context.isLowHpKill()) {
            result = result.append(Component.text(" [1 HP]", NamedTextColor.YELLOW));
        }
        if (context.ace()) {
            result = result.append(Component.text(" [ACE]", NamedTextColor.LIGHT_PURPLE));
        } else if (context.combo() >= 2) {
            result = result.append(Component.text(
                    " [COMBO " + context.combo() + "]", NamedTextColor.GOLD));
        }
        return result;
    }

    private static Component killer(final DeathMessageContext ctx) {
        return Component.text(ctx.killerName(), ctx.killerColor());
    }

    private static Component victim(final DeathMessageContext ctx) {
        return Component.text(ctx.victimName(), ctx.victimColor());
    }

    private static WeightedMessageSelector.Entry<DeathMessageContext> simple(
            final String id,
            final int priority,
            final int dramatic,
            final Predicate<DeathMessageContext> applicable,
            final Function<DeathMessageContext, Component> renderer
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
            public boolean applicable(final DeathMessageContext context) {
                return applicable.test(context);
            }

            @Override
            public Component render(final DeathMessageContext context) {
                return renderer.apply(context);
            }
        };
    }
}
