// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

/**
 * Outcome of a controlled action invoked by a bot against the CubedStrike host.
 */
public record BotActionResult(boolean success, String message) {
    public static BotActionResult ok() {
        return new BotActionResult(true, "");
    }

    public static BotActionResult ok(final String message) {
        return new BotActionResult(true, message == null ? "" : message);
    }

    public static BotActionResult fail(final String message) {
        return new BotActionResult(false, message == null ? "unknown error" : message);
    }
}
