// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.util.Locale;
import java.util.Objects;

public record ChatSettings(
        DeathMessageMode deathMessages,
        RoundDiagnosticSettings roundDiagnostic
) {
    public ChatSettings {
        deathMessages = Objects.requireNonNull(deathMessages, "deathMessages");
        roundDiagnostic = Objects.requireNonNull(roundDiagnostic, "roundDiagnostic");
    }

    public static ChatSettings defaults() {
        return new ChatSettings(
                DeathMessageMode.BASIC,
                new RoundDiagnosticSettings(true, 2)
        );
    }

    public enum DeathMessageMode {
        BASIC("basic"),
        ENHANCED("enhanced");

        private final String configName;

        DeathMessageMode(final String configName) {
            this.configName = configName;
        }

        public String configName() {
            return this.configName;
        }

        public static DeathMessageMode parse(final String raw) {
            if (raw == null) {
                throw new IllegalArgumentException("chat.death_messages must be 'basic' or 'enhanced'");
            }
            final String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (final DeathMessageMode mode : values()) {
                if (mode.configName.equals(normalized)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException(
                    "Invalid chat.death_messages '" + raw + "': expected 'basic' or 'enhanced'");
        }
    }

    public record RoundDiagnosticSettings(boolean enable, int maxEntries) {
        public RoundDiagnosticSettings {
            if (maxEntries < 0) {
                throw new IllegalArgumentException("chat.round_diagnostic.max_entries must be >= 0");
            }
        }
    }
}
