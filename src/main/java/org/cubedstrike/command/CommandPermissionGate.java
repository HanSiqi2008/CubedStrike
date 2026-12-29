// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.command;

import org.spongepowered.api.Sponge;
import org.spongepowered.api.SystemSubject;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.Cause;
import org.spongepowered.api.service.permission.Subject;
import org.spongepowered.api.service.permission.SubjectData;

import java.util.Optional;

/**
 * Implements CubedStrike's documented permission fallback policy.
 *
 * <p>控制台与 RCON 的主体不同：stdin 控制台是 {@link SystemSubject}，RCON 是
 * 原版 {@code RconConsoleSource}（属于 system 主体集合，但权限默认值为 FALSE，
 * 不能用 {@code hasPermission} 判断授权）。因此无外部权限插件时，非玩家发送者
 * 一律按控制台授权处理，只有玩家才走 OP 等级判定。</p>
 */
public final class CommandPermissionGate {
    private static final String VANILLA_PERMISSION_SERVICE =
            "org.spongepowered.common.service.server.permission.SpongePermissionService";

    private CommandPermissionGate() {
    }

    public static void requireUser(final CommandCause cause, final String node) {
        if (usesExternalPermissionProvider() && !cause.hasPermission(node)) {
            throw denied();
        }
    }

    /**
     * Menu clicks only carry a plain {@link Cause}; permission checks still use
     * the player subject when an external provider is present.
     */
    public static void requireUser(final Cause cause, final String node) {
        if (!usesExternalPermissionProvider()) {
            return;
        }
        final Subject subject = cause.first(Subject.class).orElse(null);
        if (subject == null || !subject.hasPermission(node)) {
            throw denied();
        }
    }

    static void requireAdmin(final CommandCause cause, final String node) {
        if (cause.subject() instanceof SystemSubject) {
            return;
        }
        if (usesExternalPermissionProvider()) {
            if (!cause.hasPermission(node)) {
                throw denied();
            }
            return;
        }

        final Optional<ServerPlayer> sender = cause.first(ServerPlayer.class);
        if (sender.isEmpty()) {
            // 控制台、RCON 与命令方块等非玩家发送者视为系统权限。
            return;
        }
        final ServerPlayer player = sender.get();
        if (!hasOpLevelThree(player)) {
            throw denied();
        }
    }

    /**
     * Checks whether a player holds an administrative permission node by UUID.
     *
     * <p>During login ({@code PlayerList#placeNewPlayer -> Commands#sendCommands}), the player is
     * not yet registered in {@code Sponge.server().player(uuid)}, so falling back to
     * {@code PermissionService#userSubjects().subject(uuid)} ensures external providers such as
     * LuckPerms (which preload users in {@code Auth}) return the true permission immediately.</p>
     */
    public static boolean hasAdminPermission(final java.util.UUID playerId, final String node) {
        if (playerId == null || node == null || node.isBlank()) {
            return false;
        }
        final Optional<ServerPlayer> online = Sponge.server().player(playerId);
        if (online.isPresent()) {
            return hasAdminPermission(online.get(), node);
        }
        final Optional<? extends Subject> subjectOpt = Sponge.server()
                .serviceProvider()
                .permissionService()
                .userSubjects()
                .subject(playerId.toString());
        if (subjectOpt.isEmpty()) {
            return false;
        }
        final Subject subject = subjectOpt.get();
        if (usesExternalPermissionProvider()) {
            return subject.hasPermission(node);
        }
        return subject.subjectData()
                .parents(SubjectData.GLOBAL_CONTEXT)
                .stream()
                .map(parent -> parent.subjectIdentifier())
                .anyMatch(identifier -> identifier.equals("op_3")
                        || identifier.equals("op_4"));
    }

    /**
     * Checks whether an online player holds an administrative permission node, using the active
     * external permission provider (e.g. LuckPerms) when installed or vanilla OP level 3+ otherwise.
     */
    public static boolean hasAdminPermission(final ServerPlayer player, final String node) {
        if (player == null || node == null || node.isBlank()) {
            return false;
        }
        if (usesExternalPermissionProvider()) {
            return player.hasPermission(node);
        }
        return hasOpLevelThree(player);
    }

    private static boolean hasOpLevelThree(final ServerPlayer player) {
        return player
                .subjectData()
                .parents(SubjectData.GLOBAL_CONTEXT)
                .stream()
                .map(parent -> parent.subjectIdentifier())
                .anyMatch(identifier -> identifier.equals("op_3")
                        || identifier.equals("op_4"));
    }

    static boolean usesExternalPermissionProvider() {
        return !Sponge.server()
                .serviceProvider()
                .permissionService()
                .getClass()
                .getName()
                .equals(VANILLA_PERMISSION_SERVICE);
    }

    private static IllegalStateException denied() {
        return new IllegalStateException("你没有权限执行该命令。");
    }
}
