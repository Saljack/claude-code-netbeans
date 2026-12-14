package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import javax.swing.text.BadLocationException;
import javax.swing.text.PlainDocument;
import org.junit.jupiter.api.Test;

class ReferenceInClaudeActionTest {

    private static final String TEXT = "line 1\nline 2\nline 3\nline 4\n";

    @Test
    void coversLinesOfPartialSelection() throws Exception {
        // given
        PlainDocument doc = document();

        // when
        ReferenceInClaudeAction.LineRange range = ReferenceInClaudeAction.lineRange(doc, 9, 17);

        // then
        assertEquals(new ReferenceInClaudeAction.LineRange(2, 3), range);
        assertEquals("#L2-3", range.suffix());
    }

    @Test
    void excludesLineWhereWholeLineSelectionEnds() throws Exception {
        // given
        PlainDocument doc = document();

        // when
        ReferenceInClaudeAction.LineRange range = ReferenceInClaudeAction.lineRange(doc, 7, 21);

        // then
        assertEquals(new ReferenceInClaudeAction.LineRange(2, 3), range);
    }

    @Test
    void usesSingleLineSuffixForOneLine() throws Exception {
        // given
        PlainDocument doc = document();

        // when
        ReferenceInClaudeAction.LineRange range = ReferenceInClaudeAction.lineRange(doc, 22, 25);

        // then
        assertEquals("#L4", range.suffix());
    }

    @Test
    void returnsNullForEmptySelection() throws Exception {
        // given
        PlainDocument doc = document();

        // when
        ReferenceInClaudeAction.LineRange range = ReferenceInClaudeAction.lineRange(doc, 5, 5);

        // then
        assertNull(range);
    }

    private static PlainDocument document() throws BadLocationException {
        PlainDocument doc = new PlainDocument();
        doc.insertString(0, TEXT, null);
        return doc;
    }
}
