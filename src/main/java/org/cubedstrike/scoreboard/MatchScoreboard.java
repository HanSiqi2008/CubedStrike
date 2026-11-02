package org.cubedstrike.scoreboard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.config.ArenaConfig;
import org.cubedstrike.config.MainConfig;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.GamePhase;
import org.cubedstrike.game.GameTeam;
import org.cubedstrike.game.PlayerMatchState;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.entity.living.player.tab.TabList;
import org.spongepowered.api.entity.living.player.tab.TabListEntry;
import org.spongepowered.api.scoreboard.Score;
import org.spongepowered.api.scoreboard.ScoreFormat;
import org.spongepowered.api.scoreboard.Scoreboard;
import org.spongepowered.api.scoreboard.Team;
import org.spongepowered.api.scoreboard.Visibilities;
import org.spongepowered.api.scoreboard.criteria.Criteria;
import org.spongepowered.api.scoreboard.displayslot.DisplaySlots;
import org.spongepowered.api.scoreboard.objective.Objective;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-player sidebar used by every arena phase.
 */
public final class MatchScoreboard {
    private static final String OBJECTIVE_NAME = "cubedstrike";
    private static final int MAX_LINES = 15;

    private final Map<UUID, Scoreboard> original = new HashMap<>();
    private final Map<UUID, Scoreboard> boards = new HashMap<>();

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
            if (index >= lines.size()) {
                // 本状态没有这么多行：移除多余的分数行，否则会在
                // server-address 下方留下空白行。
                objective.removeScore(entry);
                continue;
            }
            final Score score = objective.findOrCreateScore(entry);
            score.setScore(MAX_LINES - index);
            score.setDisplay(Component.text(lines.get(index).isEmpty()
                    ? " " : lines.get(index)));
            score.setNumberFormat(ScoreFormat.blank());
        }
        // 每次更新都重新挂载：断线回调可能跳过 clear，单次挂载会让侧栏
        // 在重连后永远不显示。但已挂载同一块板时不要重复 setScoreboard，
        // 否则每秒都会重发 team/objective 包，名牌会闪。
        this.syncTeams(scoreboard, arena);
        this.syncTabList(player, arena);
        if (player.scoreboard() != scoreboard) {
            player.setScoreboard(scoreboard);
        }
    }

    /** 每块板注册 CT/T 两队，并设置“敌方看不到头顶名”。 */
    private void syncTeams(final Scoreboard scoreboard, final ArenaRuntime arena) {
        final Team ct = this.team(scoreboard, "cs_ct", NamedTextColor.BLUE);
        final Team t = this.team(scoreboard, "cs_t", NamedTextColor.RED);
        final Set<Component> ctMembers = new HashSet<>();
        final Set<Component> tMembers = new HashSet<>();
        for (final PlayerMatchState state : arena.players().values()) {
            Sponge.server().player(state.playerId()).ifPresent(online -> {
                final Component member = online.teamRepresentation();
                if (state.team() == GameTeam.CT) {
                    ctMembers.add(member);
                } else {
                    tMembers.add(member);
                }
            });
        }
        this.syncMembers(ct, ctMembers);
        this.syncMembers(t, tMembers);
    }

    private Team team(final Scoreboard scoreboard, final String name,
            final NamedTextColor color) {
        return scoreboard.team(name).orElseGet(() -> {
            final Team created = Team.builder()
                    .name(name)
                    .color(color)
                    .nameTagVisibility(Visibilities.HIDE_FOR_OTHER_TEAMS)
                    .build();
            scoreboard.registerTeam(created);
            return created;
        });
    }

    private void syncMembers(final Team team, final Set<Component> wanted) {
        for (final Component member : List.copyOf(team.members())) {
            if (!wanted.contains(member)) {
                team.removeMember(member);
            }
        }
        for (final Component member : wanted) {
            if (!team.members().contains(member)) {
                team.addMember(member);
            }
        }
    }

    /** Tab 列表按观看者隐藏敌方条目（不 removeEntry，避免丢皮肤）。 */
    private void syncTabList(final ServerPlayer viewer, final ArenaRuntime arena) {
        final PlayerMatchState viewerState = arena.player(viewer.uniqueId());
        if (viewerState == null) {
            return;
        }
        final TabList tab = viewer.tabList();
        for (final TabListEntry entry : tab.entries()) {
            final UUID entryId = entry.profile().uniqueId();
            final PlayerMatchState target = arena.player(entryId);
            final boolean listed = target == null
                    || target.team() == viewerState.team();
            if (entry.listed() != listed) {
                entry.setListed(listed);
            }
        }
    }

    public void clear(final ServerPlayer player) {
        final UUID playerId = player.uniqueId();
        final Scoreboard previous = this.original.remove(playerId);
        final Scoreboard board = this.boards.remove(playerId);
        if (!player.isOnline()) {
            return;
        }
        // 恢复被隐藏的 Tab 条目，避免离场后仍看不到其他玩家。
        for (final TabListEntry entry : player.tabList().entries()) {
            if (!entry.listed()) {
                entry.setListed(true);
            }
        }
        if (previous != null) {
            player.setScoreboard(previous);
        }
        if (board != null) {
            // 不要调用 board.clearSlot(...): SpongeNeo 12 的
            // ServerScoreboard.updateDisplaySlot(null) 会抛 NPE。这个记分板
            // 已经从玩家身上摘下，只需移除本插件的 objective。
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
