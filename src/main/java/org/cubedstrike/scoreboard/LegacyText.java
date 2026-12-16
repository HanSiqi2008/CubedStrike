// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.scoreboard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;

/**
 * 把配置里 {@code &0-&9}/{@code &a-&f}/{@code &r} 形式的颜色代码解析成
 * Adventure {@link Component}。用于计分板逐行多色文本。
 */
final class LegacyText {
    private LegacyText() {
    }

    static Component render(final String text) {
        if (text.indexOf('&') < 0) {
            return Component.text(text);
        }
        final TextComponent.Builder builder = Component.text();
        Style style = Style.empty();
        final StringBuilder buffer = new StringBuilder();
        for (int index = 0; index < text.length(); index++) {
            final char current = text.charAt(index);
            if (current == '&' && index + 1 < text.length()) {
                final char code = Character.toLowerCase(text.charAt(index + 1));
                final NamedTextColor color = colorOf(code);
                if (color != null || code == 'r') {
                    append(builder, buffer, style);
                    style = Style.empty().color(color == null
                            ? NamedTextColor.WHITE : color);
                    index++;
                    continue;
                }
            }
            buffer.append(current);
        }
        append(builder, buffer, style);
        return builder.build();
    }

    private static void append(final TextComponent.Builder builder,
            final StringBuilder buffer, final Style style) {
        if (buffer.length() > 0) {
            builder.append(Component.text(buffer.toString(), style));
            buffer.setLength(0);
        }
    }

    private static NamedTextColor colorOf(final char code) {
        return switch (code) {
            case '0' -> NamedTextColor.BLACK;
            case '1' -> NamedTextColor.DARK_BLUE;
            case '2' -> NamedTextColor.DARK_GREEN;
            case '3' -> NamedTextColor.DARK_AQUA;
            case '4' -> NamedTextColor.DARK_RED;
            case '5' -> NamedTextColor.DARK_PURPLE;
            case '6' -> NamedTextColor.GOLD;
            case '7' -> NamedTextColor.GRAY;
            case '8' -> NamedTextColor.DARK_GRAY;
            case '9' -> NamedTextColor.BLUE;
            case 'a' -> NamedTextColor.GREEN;
            case 'b' -> NamedTextColor.AQUA;
            case 'c' -> NamedTextColor.RED;
            case 'd' -> NamedTextColor.LIGHT_PURPLE;
            case 'e' -> NamedTextColor.YELLOW;
            case 'f' -> NamedTextColor.WHITE;
            default -> null;
        };
    }
}
