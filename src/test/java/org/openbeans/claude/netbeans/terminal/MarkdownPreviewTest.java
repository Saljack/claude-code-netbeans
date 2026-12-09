package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import org.junit.jupiter.api.Test;

class MarkdownPreviewTest {

    @Test
    void recognizesMarkdownExtensionsIgnoringCase() {
        // when
        boolean md = MarkdownPreview.isMarkdown(new File("/plans/plan.md"));
        boolean upper = MarkdownPreview.isMarkdown(new File("README.MD"));
        boolean longForm = MarkdownPreview.isMarkdown(new File("notes.markdown"));
        boolean java = MarkdownPreview.isMarkdown(new File("Main.java"));
        boolean mdInName = MarkdownPreview.isMarkdown(new File("md.txt"));

        // then
        assertTrue(md);
        assertTrue(upper);
        assertTrue(longForm);
        assertFalse(java);
        assertFalse(mdInName);
    }
}
