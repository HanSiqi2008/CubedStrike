// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

public enum GameTeam {
    CT("反恐精英", "⭐", NamedTextColor.BLUE),
    T("恐怖分子", "💣", NamedTextColor.RED);

    private final String displayName;
    private final String symbol;
    private final NamedTextColor color;

    GameTeam(final String displayName, final String symbol, final NamedTextColor color) {
        this.displayName = displayName;
        this.symbol = symbol;
        this.color = color;
    }

    public String displayName() {
        return this.displayName;
    }

    public String symbol() {
        return this.symbol;
    }

    public NamedTextColor color() {
        return this.color;
    }

    public Component label() {
        return Component.text(this.symbol + " " + this.displayName, this.color);
    }

    public GameTeam opposite() {
        return this == CT ? T : CT;
    }
}
