package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ClosableTabHeaderTest {

    @Test
    void keepsShortLabel() {
        // when
        String label = ClosableTabHeader.shorten("demo-app - fix build", 40);

        // then
        assertEquals("demo-app - fix build", label);
    }

    @Test
    void shortensLongLabelWithEllipsis() {
        // when
        String label = ClosableTabHeader.shorten("sample-library-project - refactor the parser module", 40);

        // then
        assertEquals(40, label.length());
        assertEquals("sample-library-project - refactor the p\u2026", label);
    }
}
