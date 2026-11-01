package org.cubedstrike.command;

import org.spongepowered.api.Sponge;
import org.spongepowered.api.SystemSubject;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.service.permission.SubjectData;

/**
 * Implements CubedStrike's documented permission fallback policy.
 */
final class CommandPermissionGate {
    private static final String VANILLA_PERMISSION_SERVICE =
            "org.spongepowered.common.service.server.permission.SpongePermissionService";

    private CommandPermissionGate() {
    }

    static void requireUser(final CommandCause cause, final String node) {
        if (usesExternalPermissionProvider() && !cause.hasPermission(node)) {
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

        final ServerPlayer player = cause.first(ServerPlayer.class).orElseThrow(
                CommandPermissionGate::denied);
        final boolean opLevelThree = player
                .subjectData()
                .parents(SubjectData.GLOBAL_CONTEXT)
                .stream()
                .map(parent -> parent.subjectIdentifier())
                .anyMatch(identifier -> identifier.equals("op_3")
                        || identifier.equals("op_4"));
        if (!opLevelThree) {
            throw denied();
        }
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
