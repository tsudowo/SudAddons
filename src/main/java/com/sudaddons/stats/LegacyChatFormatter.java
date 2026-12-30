package com.sudaddons.stats;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

public final class LegacyChatFormatter {
    private LegacyChatFormatter() {}

    public static MutableComponent parse(String formatted) {
        MutableComponent result = Component.empty();
        StringBuilder text = new StringBuilder();
        Style style = Style.EMPTY;

        for (int index = 0; index < formatted.length(); index++) {
            char current = formatted.charAt(index);
            if (current != '&' || index + 1 >= formatted.length()) {
                text.append(current);
                continue;
            }

            char code = Character.toLowerCase(formatted.charAt(index + 1));
            int color = color(code);
            if (color >= 0 || code == 'l' || code == 'm' || code == 'r') {
                append(result, text, style);
                index++;
                if (color >= 0) {
                    style = Style.EMPTY.withColor(TextColor.fromRgb(color));
                } else if (code == 'l') {
                    style = style.withBold(true);
                } else if (code == 'm') {
                    style = style.withStrikethrough(true);
                } else {
                    style = Style.EMPTY;
                }
            } else {
                text.append(current);
            }
        }
        append(result, text, style);
        return result;
    }

    private static void append(MutableComponent result, StringBuilder text, Style style) {
        if (text.isEmpty()) return;
        result.append(Component.literal(text.toString()).withStyle(style));
        text.setLength(0);
    }

    private static int color(char code) {
        return switch (code) {
            case '0' -> 0x000000;
            case '1' -> 0x0000AA;
            case '2' -> 0x00AA00;
            case '3' -> 0x00AAAA;
            case '4' -> 0xAA0000;
            case '5' -> 0xAA00AA;
            case '6' -> 0xFFAA00;
            case '7' -> 0xAAAAAA;
            case '8' -> 0x555555;
            case '9' -> 0x5555FF;
            case 'a' -> 0x55FF55;
            case 'b' -> 0x55FFFF;
            case 'c' -> 0xFF5555;
            case 'd' -> 0xFF55FF;
            case 'e' -> 0xFFFF55;
            case 'f' -> 0xFFFFFF;
            default -> -1;
        };
    }
}
