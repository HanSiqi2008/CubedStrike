// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.command;

import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

public final class BotMessages {
    private static final Pattern TOKEN = Pattern.compile(
            "§[0-9a-fr]|\\[(?:CSBot|BrainLink)]|SelectTool|SplitTool|InspectTool|已启用|已禁用|#[0-9]+|\\b[a-z]+=-?\\d+");

    private BotMessages() {}

    public static Component message(String text) {
        return format(text, ChatFormatting.WHITE);
    }

    public static Component error(String text) {
        return format(text, ChatFormatting.RED);
    }

    // AreaQuery shares its color codes with the in-world text displays.
    private static Component format(String text, ChatFormatting base) {
        var result = Component.empty();
        var matcher = TOKEN.matcher(text);
        var color = base;
        int start = 0;
        while (matcher.find()) {
            if (matcher.start() > start) {
                result.append(Component.literal(text.substring(start, matcher.start())).withStyle(color));
            }
            String token = matcher.group();
            if (token.startsWith("§")) {
                color = token.equals("§r") ? base : ChatFormatting.getByCode(token.charAt(1));
            } else {
                var highlight = switch (token) {
                    case "[CSBot]", "InspectTool" -> ChatFormatting.AQUA;
                    case "[BrainLink]" -> ChatFormatting.LIGHT_PURPLE;
                    case "已启用" -> ChatFormatting.GREEN;
                    case "已禁用" -> ChatFormatting.RED;
                    case "SplitTool" -> ChatFormatting.GOLD;
                    default -> ChatFormatting.YELLOW;
                };
                result.append(Component.literal(token).withStyle(highlight));
            }
            start = matcher.end();
        }
        if (start < text.length()) result.append(Component.literal(text.substring(start)).withStyle(color));
        return result;
    }
}
