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
 * for the base kill/death template and appends structured badges ({@code [HEADSHOT]}, {@code [COMBO N]}).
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
                "explosion_kill", 90, 10,
                ctx -> ctx.hasKiller() && ctx.isExplosion(),
                ctx -> killer(ctx)
                        .append(Component.text(" 炸死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "attacker_in_smoke_kill", 80, 15,
                ctx -> ctx.hasKiller() && ctx.attackerInSmoke(),
                ctx -> killer(ctx)
                        .append(Component.text(" 在烟雾中打死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "victim_in_smoke_kill", 80, 15,
                ctx -> ctx.hasKiller() && ctx.victimInSmoke(),
                ctx -> killer(ctx)
                        .append(Component.text(" 打死了烟雾中的 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "default_kill", 10, 0,
                DeathMessageContext::hasKiller,
                ctx -> killer(ctx)
                        .append(Component.text(" 打死了 ", NamedTextColor.GRAY))
                        .append(victim(ctx))));

        this.registerEntry(simple(
                "explosion_death", 50, 5,
                ctx -> !ctx.hasKiller() && ctx.isExplosion(),
                ctx -> victim(ctx)
                        .append(Component.text(" 被炸死了", NamedTextColor.GRAY))));

        this.registerEntry(simple(
                "default_death", 10, 0,
                ctx -> !ctx.hasKiller(),
                ctx -> victim(ctx)
                        .append(Component.text(" 阵亡", NamedTextColor.GRAY))));
    }

    private static Component formatBasic(final DeathMessageContext context) {
        if (context.hasKiller()) {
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
        Component result = base;
        if (context.hasKiller() && context.isHeadshot()) {
            result = result.append(Component.text(" [HEADSHOT]", NamedTextColor.RED));
        }
        if (context.hasKiller() && context.combo() >= 2) {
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
