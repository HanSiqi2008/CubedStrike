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
import org.cubedstrike.game.GameTeam;
import org.cubedstrike.game.RoundActionTracker;
import org.cubedstrike.game.RoundEndReason;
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

        final DamageInfo wallbang = DamageInfo.builder("neoforge", victim)
                .attackerId(killer)
                .hitZone(HitZone.HEAD)
                .tag(DeathMessageContext.TAG_WALLBANG)
                .build();
        final DeathMessageContext blindAce = new DeathMessageContext(
                "foo", NamedTextColor.BLUE,
                "bar", NamedTextColor.RED,
                wallbang, 3,
                false, false, false,
                true, false, false,
                1.0, 20.0, true);
        final String blindText = PLAIN.serialize(formatter.format(
                ChatSettings.DeathMessageMode.ENHANCED, blindAce, new Random(1L)));
        assertTrue(blindText.contains("全白的 foo 居然蒙死了 bar"));
        assertTrue(blindText.contains("[HEADSHOT]"));
        assertTrue(blindText.contains("[WALLBANG]"));
        assertTrue(blindText.contains("[BLIND]"));
        assertTrue(blindText.contains("[1 HP]"));
        assertFalse(blindText.contains("[ACE]"));
        assertTrue(blindText.contains("[COMBO 3]"));

        final DeathMessageContext tk = new DeathMessageContext(
                "foo", NamedTextColor.BLUE,
                "ally", NamedTextColor.BLUE,
                null, 0,
                true, false, false,
                false, false, false,
                20.0, 5.0, false);
        assertEquals("foo 背刺了队友 ally",
                PLAIN.serialize(formatter.format(ChatSettings.DeathMessageMode.ENHANCED,
                        tk, new Random(1L))));

        final DamageInfo fall = DamageInfo.builder("sponge", victim)
                .damageTypeId("minecraft:fall")
                .build();
        final DeathMessageContext fallCtx = new DeathMessageContext(
                null, null, "bar", NamedTextColor.RED, fall, 0);
        assertEquals("bar 以为自己会飞",
                PLAIN.serialize(formatter.format(ChatSettings.DeathMessageMode.ENHANCED,
                        fallCtx, new Random(1L))));
    }

    @Test
    void evaluatesAllRoundDiagnosticRules() {
        final RoundStats stats = new RoundStats();
        final UUID foo = UUID.randomUUID();
        final UUID zoo = UUID.randomUUID();
        final UUID boo = UUID.randomUUID();
        final UUID air = UUID.randomUUID();
        final UUID t1 = UUID.randomUUID();
        final UUID t2 = UUID.randomUUID();
        final UUID t3 = UUID.randomUUID();

        stats.markLiveStart(1_000L, 3, 3);
        stats.recordDefuse(foo, "foo", 2);
        stats.recordDeathTiming("t1", 5_000L);
        stats.recordTeamKill("boo", "ally");
        stats.recordTeamFlash(foo, "foo", boo, 6_000L);
        stats.recordTeamFlash(foo, "foo", air, 6_100L);
        stats.recordC4ExplosionDeath();
        stats.recordC4ExplosionDeath();
        stats.recordPotentialClutch(zoo, "zoo", GameTeam.CT, 3);
        for (int i = 0; i < 22; i++) {
            stats.recordShotFired(air, "air");
        }

        stats.recordDamage(t1, "t1", boo, "boo", 90.0, 2_000L);
        stats.recordDamage(t1, "t1", zoo, "zoo", 10.0, 2_100L);
        stats.recordKill(zoo, "zoo", GameTeam.CT, t1, "t1", true, 1.5, false, false);

        stats.recordDamage(t2, "t2", boo, "boo", 85.0, 3_000L);
        stats.recordDamage(t2, "t2", zoo, "zoo", 15.0, 3_100L);
        stats.recordKill(zoo, "zoo", GameTeam.CT, t2, "t2", true, 18.0, true, true);

        stats.recordKill(zoo, "zoo", GameTeam.CT, t3, "t3", true, 18.0, false, false);
        stats.markRoundEnd(GameTeam.CT, RoundEndReason.TIME_EXPIRED, 19_000L, 3, 1);

        final RoundDiagnosticEngine engine = new RoundDiagnosticEngine();
        final List<Component> capped = engine.evaluate(stats, 2, new Random(42L));
        assertEquals(2, capped.size());

        final List<String> all = engine.evaluate(stats, 20, new Random(42L)).stream()
                .map(PLAIN::serialize)
                .toList();
        assertTrue(all.stream().anyMatch(s -> s.contains("zoo 一个人把对面全收了！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("foo 距离极限拆弹时间只剩下 2 秒！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("zoo 以一敌3 完成了残局翻盘！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("zoo 这个回合次次爆头！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("zoo 在只剩下一滴血时杀死了 t1！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("零阵亡完美拿下本回合！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("本回合只打了 18 秒")));
        assertTrue(all.stream().anyMatch(s -> s.contains("boo 觉得 3v3 太轻松")));
        assertTrue(all.stream().anyMatch(s -> s.contains("foo 一颗闪光弹精准致盲了 2 名队友！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("C4 带走了 2 位舍不得离开现场的玩家！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("t2 在枪战时错误的拿出了一把刀！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("t2 在最不该换弹的时候按下了 R！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("T 方带着 C4 逛了一整局街")));
        assertTrue(all.stream().anyMatch(s -> s.contains("boo 打出了 175 点伤害，但一个头也没拿到！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("boo 的人头都被 zoo 抢走了！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("air 打空了 22 发子弹，成功威慑了空气！")));
        assertTrue(all.stream().anyMatch(s -> s.contains("t1 开局 4 秒就领了盒饭")));
    }

    @Test
    void tracksSmokeFlashReloadAndClearsAtRoundEnd() {
        final RoundActionTracker tracker = new RoundActionTracker();
        final UUID player = UUID.randomUUID();
        tracker.record(ExtraGameActionEvent.builder("neoforge", ExtraGameActionType.SMOKE_DEPLOYED)
                .position(10.0, 64.0, 20.0)
                .radius(4.0)
                .durationMs(18_000L)
                .timestampMs(1_000L)
                .build());
        tracker.record(ExtraGameActionEvent.builder("neoforge", ExtraGameActionType.PLAYER_FLASHED)
                .targetId(player)
                .durationMs(3_000L)
                .timestampMs(2_000L)
                .build());
        tracker.record(ExtraGameActionEvent.builder("neoforge", ExtraGameActionType.GUN_RELOADED)
                .actorId(player)
                .timestampMs(4_000L)
                .build());
        tracker.record(ExtraGameActionEvent.builder("neoforge", ExtraGameActionType.GUN_FIRED)
                .actorId(player)
                .timestampMs(4_500L)
                .build());

        assertTrue(tracker.isInActiveSmoke(11.0, 64.0, 21.0, 5_000L));
        assertTrue(tracker.isPlayerFlashed(player, 4_000L));
        assertFalse(tracker.isPlayerFlashed(player, 6_000L));
        assertTrue(tracker.reloadedRecently(player, 5_500L, 2_000L));
        assertFalse(tracker.reloadedRecently(player, 7_000L, 2_000L));
        assertEquals(1, tracker.shotsFired(player));

        tracker.clear();
        assertTrue(tracker.actions().isEmpty());
        assertFalse(tracker.isInActiveSmoke(11.0, 64.0, 21.0, 5_000L));
        assertEquals(0, tracker.shotsFired(player));
    }

    @Test
    void c4ManualVoidDiagnosticOutranksAllOthers() {
        final RoundStats stats = new RoundStats();
        final long start = 100_000L;
        stats.markLiveStart(start, 2, 2);
        stats.recordC4Dropped("foo", start + 10_000L);
        stats.recordC4ManualVoid(start + 14_000L);
        stats.recordDefuse(UUID.randomUUID(), "bar", 1);

        final RoundDiagnosticEngine engine = new RoundDiagnosticEngine();
        final List<Component> lines = engine.evaluate(stats, 1, new java.util.Random(42L));
        assertEquals(1, lines.size());
        final String text = PlainTextComponentSerializer.plainText().serialize(lines.get(0));
        assertEquals(
                "[系统] 在本回合开始后的第 10 秒，foo 把 C4 丢了出去，也许他本来是打算传给队友的，可是好巧不巧，在第 14 秒的时候，C4 永远地离开了他们。CT 方购买的拆弹器在这个回合没有任何意义。",
                text);
    }
}
