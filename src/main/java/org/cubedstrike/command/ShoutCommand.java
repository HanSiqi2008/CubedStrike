// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.cubedstrike.game.GameManager;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.command.CommandCompletion;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.command.exception.CommandException;
import org.spongepowered.api.command.parameter.ArgumentReader;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;

import java.util.List;
import java.util.Optional;

public final class ShoutCommand implements Command.Raw {
    private final GameManager games;

    public ShoutCommand(final GameManager games) {
        this.games = games;
    }

    @Override
    public CommandResult process(final CommandCause cause,
            final ArgumentReader.Mutable arguments) throws CommandException {
        final ServerPlayer player = cause.first(ServerPlayer.class)
                .orElse(null);
        final String message = arguments.remaining().trim();
        if (player == null) {
            return CommandResult.error(Component.text("该命令只能由玩家执行。"));
        }
        if (message.isEmpty()) {
            return CommandResult.error(Component.text("用法: /shout <message>"));
        }
        try {
            CommandPermissionGate.requireUser(cause, "cs.shout");
        } catch (final IllegalStateException error) {
            return CommandResult.error(Component.text(
                    error.getMessage(), NamedTextColor.RED));
        }
        final String problem = this.games.shout(player, message).orElse(null);
        if (problem != null) {
            return CommandResult.error(Component.text(problem, NamedTextColor.RED));
        }
        return CommandResult.success();
    }

    @Override
    public List<CommandCompletion> complete(final CommandCause cause,
            final ArgumentReader.Mutable arguments) {
        return List.of();
    }

    @Override
    public boolean canExecute(final CommandCause cause) {
        return cause.first(ServerPlayer.class).isPresent();
    }

    @Override
    public Optional<Component> shortDescription(final CommandCause cause) {
        return Optional.of(Component.text("竞技场全体发言"));
    }

    @Override
    public Optional<Component> extendedDescription(final CommandCause cause) {
        return Optional.empty();
    }

    @Override
    public Component usage(final CommandCause cause) {
        return Component.text("<message>");
    }
}
