package org.openbeans.claude.netbeans.terminal;

import com.jediterm.core.Color;
import com.jediterm.terminal.HyperlinkStyle;
import com.jediterm.terminal.TerminalColor;
import com.jediterm.terminal.TextStyle;
import com.jediterm.terminal.model.TerminalLine;
import com.jediterm.terminal.model.TerminalTextBuffer;

/**
 * Recognizes inline code in the CLI's output by its color. Prose has the
 * default color or a shade of gray, code has a real hue.
 */
final class CodeColor {

    private static final int MIN_HUE_SPREAD = 40;

    private CodeColor() {
    }

    /**
     * Checks the screen row with the given text.
     */
    static boolean isCodeOnScreen(TerminalTextBuffer buffer, String text, int start, int end) {
        buffer.lock();
        try {
            for (int row = 0; row < buffer.getHeight(); row++) {
                TerminalLine line = buffer.getLine(row);
                if (text.equals(line.getText()) && isCode(line, start, end)) {
                    return true;
                }
            }
            return false;
        } finally {
            buffer.unlock();
        }
    }

    /**
     * True if the whole range has one color with a hue. Cells already
     * linked count too, as the link replaced their color.
     */
    static boolean isCode(TerminalLine line, int start, int end) {
        TerminalColor color = null;
        for (int column = start; column < end; column++) {
            TextStyle style = line.getStyleAt(column);
            if (style instanceof HyperlinkStyle) {
                continue;
            }
            TerminalColor foreground = style == null ? null : style.getForeground();
            if (foreground == null || (color != null && !color.equals(foreground))) {
                return false;
            }
            color = foreground;
        }
        return color == null || hasHue(color);
    }

    private static boolean hasHue(TerminalColor color) {
        if (color.isIndexed()) {
            int base = color.getColorIndex() % 8;
            return base != 0 && base != 7;
        }
        Color rgb = color.toColor();
        int max = Math.max(rgb.getRed(), Math.max(rgb.getGreen(), rgb.getBlue()));
        int min = Math.min(rgb.getRed(), Math.min(rgb.getGreen(), rgb.getBlue()));
        return max - min >= MIN_HUE_SPREAD;
    }
}
