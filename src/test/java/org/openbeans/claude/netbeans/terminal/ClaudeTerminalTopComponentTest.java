package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import org.junit.jupiter.api.Test;
import org.openide.windows.TopComponent.SubComponent;

class ClaudeTerminalTopComponentTest {

    private final JTabbedPane tabs = new JTabbedPane();

    @Test
    void listsSessionTabsInOrderWithoutPlusTab() {
        // given
        addSession("demo-app", ClaudeTerminalSession.Mode.CLAUDE);
        addSession("demo-app (sh)", ClaudeTerminalSession.Mode.SHELL);
        addSession("sample-library", ClaudeTerminalSession.Mode.CLAUDE);
        tabs.addTab("", new JPanel());
        tabs.setSelectedIndex(1);

        // when
        List<SubComponent> subComponents = Arrays.asList(ClaudeTerminalTopComponent.subComponents(tabs));

        // then
        assertEquals(List.of("demo-app", "demo-app (sh)", "sample-library"),
                subComponents.stream().map(SubComponent::getDisplayName).toList());
        assertEquals(List.of(false, true, false),
                subComponents.stream().map(SubComponent::isActive).toList());
        assertEquals(new File("/repo").getPath(), subComponents.get(0).getDescription());
    }

    @Test
    void listsNothingForSingleTab() {
        // given
        addSession("demo-app", ClaudeTerminalSession.Mode.CLAUDE);
        tabs.addTab("", new JPanel());

        // when
        SubComponent[] subComponents = ClaudeTerminalTopComponent.subComponents(tabs);

        // then
        assertEquals(0, subComponents.length);
    }

    private void addSession(String title, ClaudeTerminalSession.Mode mode) {
        tabs.addTab(title, new ClaudeTerminalSession(new File("/repo"), mode));
    }
}
