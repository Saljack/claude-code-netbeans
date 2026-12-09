package org.openbeans.claude.netbeans.terminal;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Tabs of the Claude Terminal window as stored in its window-system
 * properties, so they come back after an IDE restart.
 */
final class SavedTabs {

    record SavedTab(File cwd, ClaudeTerminalSession.Mode mode, String label, String sessionId) {
    }

    private static final String COUNT = "tabs";
    private static final String SELECTED = "selected";

    private SavedTabs() {
    }

    static void write(Properties p, List<SavedTab> tabs, int selected) {
        p.setProperty(COUNT, String.valueOf(tabs.size()));
        p.setProperty(SELECTED, String.valueOf(selected));
        for (int i = 0; i < tabs.size(); i++) {
            SavedTab tab = tabs.get(i);
            p.setProperty(key(i, "cwd"), tab.cwd().getPath());
            p.setProperty(key(i, "mode"), tab.mode().name());
            if (tab.label() != null) {
                p.setProperty(key(i, "label"), tab.label());
            }
            if (tab.sessionId() != null) {
                p.setProperty(key(i, "session"), tab.sessionId());
            }
        }
    }

    static List<SavedTab> read(Properties p) {
        int count = parse(p.getProperty(COUNT), 0);
        List<SavedTab> tabs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String cwd = p.getProperty(key(i, "cwd"));
            if (cwd == null) {
                continue;
            }
            ClaudeTerminalSession.Mode mode;
            try {
                mode = ClaudeTerminalSession.Mode.valueOf(p.getProperty(key(i, "mode"), "CLAUDE"));
            } catch (IllegalArgumentException ex) {
                mode = ClaudeTerminalSession.Mode.CLAUDE;
            }
            tabs.add(new SavedTab(new File(cwd), mode, p.getProperty(key(i, "label")),
                    p.getProperty(key(i, "session"))));
        }
        return tabs;
    }

    static int selected(Properties p) {
        return parse(p.getProperty(SELECTED), 0);
    }

    private static String key(int index, String name) {
        return "tab." + index + "." + name;
    }

    private static int parse(String value, int fallback) {
        try {
            return value != null ? Integer.parseInt(value) : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
