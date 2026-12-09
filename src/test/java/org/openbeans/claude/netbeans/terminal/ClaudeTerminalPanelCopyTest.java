package org.openbeans.claude.netbeans.terminal;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ClaudeTerminalPanelCopyTest {

    @Test
    void stripsTrailingSpacesOnEveryLine() {
        // given
        String copied = "first line    \nsecond line\t \nlast line   ";

        // when
        String result = ClaudeTerminalPanel.stripTrailingWhitespace(copied);

        // then
        assertEquals("first line\nsecond line\nlast line", result);
    }

    @Test
    void keepsLeadingIndentation() {
        // given
        String copied = "  if (x) {   \n      return y;  \n  }";

        // when
        String result = ClaudeTerminalPanel.stripTrailingWhitespace(copied);

        // then
        assertEquals("  if (x) {\n      return y;\n  }", result);
    }

    @Test
    void keepsEmptyLines() {
        // given
        String copied = "paragraph one  \n        \nparagraph two";

        // when
        String result = ClaudeTerminalPanel.stripTrailingWhitespace(copied);

        // then
        assertEquals("paragraph one\n\nparagraph two", result);
    }

    @Test
    void keepsTextWithoutTrailingSpaces() {
        // given
        String copied = "nothing to strip\nhere";

        // when
        String result = ClaudeTerminalPanel.stripTrailingWhitespace(copied);

        // then
        assertEquals(copied, result);
    }
}
