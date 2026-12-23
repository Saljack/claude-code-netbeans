package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jediterm.terminal.HyperlinkStyle;
import com.jediterm.terminal.TerminalColor;
import com.jediterm.terminal.TextStyle;
import com.jediterm.terminal.model.CharBuffer;
import com.jediterm.terminal.model.StyleState;
import com.jediterm.terminal.model.TerminalTextBuffer;
import com.jediterm.terminal.model.hyperlinks.LinkInfo;
import org.junit.jupiter.api.Test;

class CodeColorTest {

    private static final String ROW = "The Foo here";
    private static final int START = 4;
    private static final int END = 7;

    @Test
    void acceptsInlineCodeOfDarkAndLightTheme() {
        assertTrue(isCode(rgb(177, 185, 249)));
        assertTrue(isCode(rgb(76, 76, 238)));
    }

    @Test
    void acceptsAnsiBlue() {
        assertTrue(isCode(new TextStyle(TerminalColor.index(4), null)));
    }

    @Test
    void rejectsProse() {
        assertFalse(isCode(TextStyle.EMPTY));
        assertFalse(isCode(rgb(255, 255, 255)));
        assertFalse(isCode(rgb(0, 0, 0)));
        assertFalse(isCode(rgb(168, 168, 168)));
        assertFalse(isCode(new TextStyle(TerminalColor.index(7), null)));
    }

    @Test
    void acceptsAlreadyLinkedText() {
        assertTrue(isCode(new HyperlinkStyle(rgb(0, 0, 0), new LinkInfo(() -> { }))));
    }

    @Test
    void rejectsPartlyColoredRange() {
        // given
        TerminalTextBuffer buffer = buffer(rgb(76, 76, 238));

        // when
        boolean code = CodeColor.isCodeOnScreen(buffer, ROW, START - 2, END);

        // then
        assertFalse(code);
    }

    @Test
    void rejectsRowMissingOnScreen() {
        // given
        TerminalTextBuffer buffer = buffer(rgb(76, 76, 238));

        // when
        boolean code = CodeColor.isCodeOnScreen(buffer, "Any Foo here", START, END);

        // then
        assertFalse(code);
    }

    private static boolean isCode(TextStyle style) {
        return CodeColor.isCodeOnScreen(buffer(style), ROW, START, END);
    }

    private static TerminalTextBuffer buffer(TextStyle codeStyle) {
        StyleState state = new StyleState();
        TerminalTextBuffer buffer = new TerminalTextBuffer(40, 5, state);
        buffer.writeString(0, 2, new CharBuffer(ROW));
        state.setCurrent(codeStyle);
        buffer.writeString(START, 2, new CharBuffer("Foo"));
        return buffer;
    }

    private static TextStyle rgb(int red, int green, int blue) {
        return new TextStyle(TerminalColor.rgb(red, green, blue), null);
    }
}
