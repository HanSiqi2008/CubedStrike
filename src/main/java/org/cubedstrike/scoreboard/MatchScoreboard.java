// SPDX-License-Identifier: GPL-3.0-only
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
                    .displayName(Component.text("警匪大战", NamedTextColor.GOLD))
                    .build();
            scoreboard.addObjective(objective);
        } else {
            objective.setDisplayName(Component.text("警匪大战", NamedTextColor.GOLD));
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
            final String raw = lines.get(index);
            score.setDisplay(raw.isEmpty()
                    ? Component.text(" ")
                    : LegacyText.render(CubedStrikePlaceholders.render(raw,
                            player, arena, main)));
            score.setNumberFormat(ScoreFormat.blank());
        }
        // 每次更新都重新挂载：断线回调可能跳过 clear，单次挂载会让侧栏
        // 在重连后永远不显示。但已挂载同一块板时不要重复 setScoreboard，
        // 否则每秒都会重发 team/objective 包，名牌会闪。
        this.syncTeams(scoreboard, arena, main.game().friendlyFire());
        this.syncTabList(player, arena);
        if (player.scoreboard() != scoreboard) {
            player.setScoreboard(scoreboard);
        }
    }

    /** 每块板注册 CT/T 两队，设置“敌方看不到头顶名”，并同步友伤开关。 */
    private void syncTeams(final Scoreboard scoreboard, final ArenaRuntime arena,
            final boolean friendlyFire) {
        final Team ct = this.team(scoreboard, "cs_ct", NamedTextColor.BLUE, friendlyFire);
        final Team t = this.team(scoreboard, "cs_t", NamedTextColor.RED, friendlyFire);
        if (ct.allowFriendlyFire() != friendlyFire) {
            ct.setAllowFriendlyFire(friendlyFire);
        }
        if (t.allowFriendlyFire() != friendlyFire) {
            t.setAllowFriendlyFire(friendlyFire);
        }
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
            final NamedTextColor color, final boolean friendlyFire) {
        return scoreboard.team(name).orElseGet(() -> {
            final Team created = Team.builder()
                    .name(name)
                    .color(color)
                    .allowFriendlyFire(friendlyFire)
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

    /** Tab 列表按观看者隐藏敌方与旁观者条目（不 removeEntry，避免丢皮肤）。 */
    private void syncTabList(final ServerPlayer viewer, final ArenaRuntime arena) {
        final PlayerMatchState viewerState = arena.player(viewer.uniqueId());
        if (viewerState == null) {
            return;
        }
        final TabList tab = viewer.tabList();
        for (final TabListEntry entry : tab.entries()) {
            final UUID entryId = entry.profile().uniqueId();
            if (arena.spectators().contains(entryId)) {
                if (entry.listed()) {
                    entry.setListed(false);
                }
                continue;
            }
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
                "&9⭐ ${cs-sponge:ct-win} &7/ &4💣 ${cs-sponge:t-win}";
        final String server = "&e${cs-sponge:server-address}";
        return switch (arena.phase()) {
            case LOBBY -> {
                int ctPreferred = 0;
                int tPreferred = 0;
                int randomPreferred = 0;
                for (final PlayerMatchState member : arena.players().values()) {
                    if (member.preferredTeam() == org.cubedstrike.game.GameTeam.CT) {
                        ctPreferred++;
                    } else if (member.preferredTeam() == org.cubedstrike.game.GameTeam.T) {
                        tPreferred++;
                    } else {
                        randomPreferred++;
                    }
                }
                final String teamLine = "&7阵营: &9⭐ " + ctPreferred
                        + " &7/ &4💣 " + tPreferred
                        + " &7/ &f随机 " + randomPreferred;
                final boolean ready = arena.players().size() >= config.rule().minPlayer();
                yield ready
                        ? List.of(
                                "&7地图: &2${cs-sponge:display-name}",
                                "&7玩家: &e${cs-sponge:arena-player}&f/&2${cs-sponge:max-player}",
                                teamLine,
                                "",
                                "&e游戏在&2${cs-sponge:cd_lobby-waiting-time}&e秒后开始",
                                "",
                                server)
                        : List.of(
                                "&7地图: &2${cs-sponge:display-name}",
                                "&7玩家: &e${cs-sponge:arena-player}&f/&2${cs-sponge:max-player}",
                                teamLine,
                                "",
                                "&e需要至少&c${cs-sponge:min-player}&e名玩家",
                                "",
                                server);
            }
            case PREPARE -> List.of(
                    scoreLine,
                    "",
                    "&7准备时间: &f${cs-sponge:cd_prepare-time}",
                    "",
                    "&7存活:",
                    "&9⭐ ${cs-sponge:ct-live}",
                    "&4💣 ${cs-sponge:t-live}",
                    "",
                    "&7金钱: &f${cs-sponge:eco}",
                    "&7你是: &f${cs-sponge:player-team}",
                    "",
                    server);
            case LIVE -> arena.c4() == null
                    ? List.of(
                            scoreLine,
                            "",
                            "&7回合时间: &f${cs-sponge:cd_round-time}",
                            "",
                            "&7存活:",
                            "&9⭐ ${cs-sponge:ct-live}",
                            "&4💣 ${cs-sponge:t-live}",
                            "",
                            "&7金钱: &f${cs-sponge:eco}",
                            "&7你是: &f${cs-sponge:player-team}",
                            "",
                            server)
                    : List.of(
                            scoreLine,
                            "",
                            "&e爆炸时间: &c${cs-sponge:cd_c4-time}",
                            "",
                            "&7存活:",
                            "&9⭐ ${cs-sponge:ct-live}",
                            "&4💣 ${cs-sponge:t-live}",
                            "",
                            "&7金钱: &f${cs-sponge:eco}",
                            "&7你是: &f${cs-sponge:player-team}",
                            "",
                            server);
            case CHECK -> List.of(
                    scoreLine,
                    "",
                    "",
                    "",
                    "&7存活:",
                    "&9⭐ ${cs-sponge:ct-live}",
                    "&4💣 ${cs-sponge:t-live}",
                    "",
                    "&7金钱: &f${cs-sponge:eco}",
                    "&7你是: &f${cs-sponge:player-team}",
                    "",
                    server);
            case FINAL -> List.of(
                    scoreLine,
                    "",
                    "&7胜利队伍: &f${cs-sponge:winner}",
                    "",
                    "&7存活:",
                    "&9⭐ ${cs-sponge:ct-live}",
                    "&4💣 ${cs-sponge:t-live}",
                    "",
                    "&7金钱: &f${cs-sponge:eco}",
                    "&7你是: &f${cs-sponge:player-team}",
                    "",
                    server);
        };
    }

    private static List<String> lines(final String... values) {
        return List.of(values);
    }
}
