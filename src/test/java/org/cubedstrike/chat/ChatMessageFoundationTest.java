// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.chat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionType;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.HitZone;
import org.cubedstrike.config.ChatSettings;
import org.cubedstrike.game.RoundActionTracker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ChatMessageFoundationTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @Test
    void formatsBasicAndEnhancedDeathMessagesWithBadges() {
        final DeathMessageFormatter formatter = new DeathMessageFormatter();
        final UUID victim = UUID.randomUUID();
        final UUID killer = UUID.randomUUID();

        final DamageInfo smokeHeadshot = DamageInfo.builder("neoforge", victim)
                .attackerId(killer)
                .hitZone(HitZone.HEAD)
                .tag(DeathMessageContext.TAG_ATTACKER_IN_SMOKE)
                .build();
        final DeathMessageContext ctx = new DeathMessageContext(
                "foo", NamedTextColor.BLUE,
                "bar", NamedTextColor.RED,
                smokeHeadshot, 2);

        assertEquals("foo 击败了 bar",
                PLAIN.serialize(formatter.format(ChatSettings.DeathMessageMode.BASIC, ctx)));
        assertEquals("foo 在烟雾中打死了 bar [HEADSHOT] [COMBO 2]",
                PLAIN.serialize(formatter.format(ChatSettings.DeathMessageMode.ENHANCED,
                        ctx, new Random(1L))));

        final DamageInfo explosion = DamageInfo.builder("neoforge", victim)
                .attackerId(killer)
                .explosion(true)
                .build();
        final DeathMessageContext boomCtx = new DeathMessageContext(
                "foo", NamedTextColor.BLUE,
                "bar", NamedTextColor.RED,
                explosion, 1);
        assertEquals("foo 炸死了 bar",
                PLAIN.serialize(formatter.format(ChatSettings.DeathMessageMode.ENHANCED,
                        boomCtx, new Random(1L))));
    }

    @Test
    void evaluatesRoundDiagnosticsWithPriorityAndMaxEntries() {
        final RoundStats stats = new RoundStats();
        final UUID foo = UUID.randomUUID();
        final UUID bar = UUID.randomUUID();
        final UUID zoo = UUID.randomUUID();
        final UUID boo = UUID.randomUUID();
        final UUID target1 = UUID.randomUUID();
        final UUID target2 = UUID.randomUUID();

        stats.recordDefuse(foo, "foo", 2);
        stats.recordDamage(target1, "t1", boo, "boo", 80.0, 1000L);
        stats.recordDamage(target1, "t1", zoo, "zoo", 20.0, 1100L);
        stats.recordKill(zoo, "zoo", target1, "t1", true, 1.5, false);

        stats.recordDamage(target2, "t2", boo, "boo", 75.0, 2000L);
        stats.recordDamage(target2, "t2", zoo, "zoo", 25.0, 2100L);
        stats.recordKill(zoo, "zoo", target2, "t2", true, 18.0, true);

        final RoundDiagnosticEngine engine = new RoundDiagnosticEngine();
        final List<Component> lines = engine.evaluate(stats, 2, new Random(42L));
        assertEquals(2, lines.size());

        final List<String> all = engine.evaluate(stats, 10, new Random(42L)).stream()
                .map(PLAIN::serialize)
                .toList();
        assertTrue(all.stream().anyMatch(s -> s.contains("foo 距离极限拆弹时间只剩下 2 秒！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("zoo 这个回合次次爆头！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("zoo 在只剩下一滴血时杀死了 t1！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("t2 在枪战时错误的拿出了一把刀！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("boo 的人头都被 zoo 抢走了！")));
    }

    @Test
    void tracksSmokeZoneAndClearsAtRoundEnd() {
        final RoundActionTracker tracker = new RoundActionTracker();
        tracker.record(ExtraGameActionEvent.builder("neoforge", ExtraGameActionType.SMOKE_DEPLOYED)
                .position(10.0, 64.0, 20.0)
                .radius(4.0)
                .durationMs(18_000L)
                .timestampMs(1_000L)
                .build());

        assertTrue(tracker.isInActiveSmoke(11.0, 64.0, 21.0, 5_000L));
        assertFalse(tracker.isInActiveSmoke(20.0, 64.0, 20.0, 5_000L));
        assertFalse(tracker.isInActiveSmoke(11.0, 64.0, 21.0, 25_000L));

        tracker.clear();
        assertTrue(tracker.actions().isEmpty());
        assertFalse(tracker.isInActiveSmoke(11.0, 64.0, 21.0, 5_000L));
    }
}
