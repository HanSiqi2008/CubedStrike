package org.cubedstrike.scoreboard;

import net.kyori.adventure.text.Component;
import org.cubedstrike.config.ArenaConfig;
import org.cubedstrike.config.MainConfig;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.GamePhase;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.scoreboard.Score;
import org.spongepowered.api.scoreboard.ScoreFormat;
import org.spongepowered.api.scoreboard.Scoreboard;
import org.spongepowered.api.scoreboard.criteria.Criteria;
import org.spongepowered.api.scoreboard.displayslot.DisplaySlots;
import org.spongepowered.api.scoreboard.objective.Objective;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Per-player sidebar used by every arena phase.
 */
public final class MatchScoreboard {
    private static final String OBJECTIVE_NAME = "cubedstrike";
    private static final int MAX_LINES = 15;

    private final Map<UUID, Scoreboard> original = new HashMap<>();
    private final Map<UUID, Scoreboard> boards = new HashMap<>();
    private final java.util.Set<UUID> applied = new java.util.HashSet<>();

    public void update(final ServerPlayer player, final ArenaRuntime arena,
            final MainConfig main) {
        final UUID playerId = player.uniqueId();
        final Scoreboard scoreboard = this.boards.computeIfAbsent(playerId, ignored -> {
            this.original.putIfAbsent(playerId, player.scoreboard());
            return Scoreboard.builder().build();
        });
        Objective objective = scoreboard.objective(OBJECTIVE_NAME).orElse(null);
        if (objective == null) {
            objective = Objective.builder()
                    .name(OBJECTIVE_NAME)
                    .criterion(Criteria.DUMMY)
                    .displayName(Component.text("警匪大战"))
                    .build();
            scoreboard.addObjective(objective);
        }
        scoreboard.updateDisplaySlot(objective, DisplaySlots.SIDEBAR);

        final List<String> lines = this.lines(player, arena, main);
        for (int index = 0; index < MAX_LINES; index++) {
            final String entry = "cs_line_" + index;
            final String text = index < lines.size() ? lines.get(index) : "";
            final Score score = objective.findOrCreateScore(entry);
            score.setScore(MAX_LINES - index);
            score.setDisplay(Component.text(text.isEmpty() ? " " : text));
            score.setNumberFormat(ScoreFormat.blank());
        }
        if (this.applied.add(playerId)) {
            // 只在首次挂上侧栏；之后每秒只更新分数，避免重复 setScoreboard。
            player.setScoreboard(scoreboard);
        }
    }

    public void clear(final ServerPlayer player) {
        final UUID playerId = player.uniqueId();
        this.applied.remove(playerId);
        final Scoreboard previous = this.original.remove(playerId);
        final Scoreboard board = this.boards.remove(playerId);
        if (!player.isOnline()) {
            return;
        }
        if (previous != null) {
            player.setScoreboard(previous);
        }
        if (board != null) {
            board.clearSlot(DisplaySlots.SIDEBAR);
            board.objective(OBJECTIVE_NAME).ifPresent(board::removeObjective);
        }
    }

    private List<String> lines(final ServerPlayer player, final ArenaRuntime arena,
            final MainConfig main) {
        final ArenaConfig config = arena.config();
        final String scoreLine =
                "⭐ ${cs-sponge:ct-win} / 💣 ${cs-sponge:t-win}";
        final String server = "${cs-sponge:server-address}";
        final java.util.function.UnaryOperator<String> resolve =
                line -> CubedStrikePlaceholders.render(line, player, arena, main);
        return switch (arena.phase()) {
            case LOBBY -> {
                final boolean ready = arena.players().size() >= config.rule().minPlayer();
                yield List.of(
                        "警匪大战",
                        "",
                        "地图: ${cs-sponge:display-name}",
                        "玩家: ${cs-sponge:arena-player}/${cs-sponge:max-player}",
                        "",
                        ready
                                ? "游戏在${cs-sponge:cd_lobby-waiting-time}秒后开始"
                                : "需要至少${cs-sponge:min-player}玩家",
                        "",
                        server).stream().map(resolve).toList();
            }
            case PREPARE -> lines(
                    scoreLine,
                    "",
                    "准备时间: ${cs-sponge:cd_prepare-time}",
                    "",
                    "存活:",
                    "⭐ ${cs-sponge:ct-live}",
                    "💣 ${cs-sponge:t-live}",
                    "",
                    "金钱: ${cs-sponge:eco}",
                    "你是: ${cs-sponge:player-team}",
                    "",
                    server).stream().map(resolve).toList();
            case LIVE -> arena.c4() == null
                    ? lines(
                            scoreLine,
                            "",
                            "回合时间: ${cs-sponge:cd_round-time}",
                            "",
                            "存活:",
                            "⭐ ${cs-sponge:ct-live}",
                            "💣 ${cs-sponge:t-live}",
                            "",
                            "金钱: ${cs-sponge:eco}",
                            "你是: ${cs-sponge:player-team}",
                            "",
                            server).stream().map(resolve).toList()
                    : lines(
                            scoreLine,
                            "",
                            "爆炸时间: ${cs-sponge:cd_c4-time}",
                            "",
                            "存活:",
                            "⭐ ${cs-sponge:ct-live}",
                            "💣 ${cs-sponge:t-live}",
                            "",
                            "金钱: ${cs-sponge:eco}",
                            "你是: ${cs-sponge:player-team}",
                            "",
                            server).stream().map(resolve).toList();
            case CHECK -> lines(
                    scoreLine,
                    "",
                    "",
                    "",
                    "存活:",
                    "⭐ ${cs-sponge:ct-live}",
                    "💣 ${cs-sponge:t-live}",
                    "",
                    "金钱: ${cs-sponge:eco}",
                    "你是: ${cs-sponge:player-team}",
                    "",
                    server).stream().map(resolve).toList();
            case FINAL -> lines(
                    scoreLine,
                    "",
                    "胜利队伍: ${cs-sponge:winner}",
                    "",
                    "存活:",
                    "⭐ ${cs-sponge:ct-live}",
                    "💣 ${cs-sponge:t-live}",
                    "",
                    "金钱: ${cs-sponge:eco}",
                    "你是: ${cs-sponge:player-team}",
                    "",
                    server).stream().map(resolve).toList();
        };
    }

    private static List<String> lines(final String... values) {
        return List.of(values);
    }
}
