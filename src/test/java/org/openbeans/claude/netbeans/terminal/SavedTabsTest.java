package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class SavedTabsTest {

    @Test
    void roundTripsTabsAndSelection() {
        // given
        List<SavedTabs.SavedTab> tabs = List.of(
                new SavedTabs.SavedTab(new File("/work/a"), ClaudeTerminalSession.Mode.CLAUDE, "Test sessions", "id-1"),
                new SavedTabs.SavedTab(new File("/work/b"), ClaudeTerminalSession.Mode.SHELL, "b", null),
                new SavedTabs.SavedTab(new File("/work/c"), ClaudeTerminalSession.Mode.CLAUDE, null, null));
        Properties p = new Properties();

        // when
        SavedTabs.write(p, tabs, 1);

        // then
        assertEquals(tabs, SavedTabs.read(p));
        assertEquals(1, SavedTabs.selected(p));
    }

    @Test
    void readsNothingFromEmptyProperties() {
        // when
        List<SavedTabs.SavedTab> tabs = SavedTabs.read(new Properties());

        // then
        assertEquals(List.of(), tabs);
    }

    @Test
    void fallsBackToClaudeForUnknownMode() {
        // given
        Properties p = new Properties();
        p.setProperty("tabs", "1");
        p.setProperty("tab.0.cwd", "/work/a");
        p.setProperty("tab.0.mode", "BOGUS");

        // when
        List<SavedTabs.SavedTab> tabs = SavedTabs.read(p);

        // then
        assertEquals(ClaudeTerminalSession.Mode.CLAUDE, tabs.get(0).mode());
    }
}
