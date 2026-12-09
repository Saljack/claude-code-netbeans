package org.openbeans.claude.netbeans.terminal;

import java.io.File;
import java.util.List;
import java.util.Map;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import org.openide.util.NbBundle;
import org.openide.windows.TopComponent;
import org.openide.windows.WindowManager;

/**
 * "Sessions" submenu listing the latest Claude conversations of a folder.
 * Filled each time it is opened, so it never reads transcripts up front.
 */
final class SessionsMenu extends JMenu {

    static final int LIMIT = 10;

    private final File cwd;

    SessionsMenu(File cwd) {
        super(NbBundle.getMessage(SessionsMenu.class, "MENU_Sessions"));
        this.cwd = cwd;
        addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent e) {
                fill();
            }

            @Override
            public void menuDeselected(MenuEvent e) {
            }

            @Override
            public void menuCanceled(MenuEvent e) {
            }
        });
    }

    private void fill() {
        removeAll();
        List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(cwd, LIMIT);
        Map<String, ClaudeTerminalSession> running = running();
        long now = System.currentTimeMillis();
        if (sessions.isEmpty()) {
            JMenuItem none = new JMenuItem(NbBundle.getMessage(SessionsMenu.class, "MENU_NoSessions"));
            none.setEnabled(false);
            add(none);
        }
        for (ClaudeSessions.SessionInfo session : sessions) {
            ClaudeTerminalSession tab = running.get(session.id());
            String title = tab != null ? tab.displayTitle(session.title()) : session.title();
            String text = title + " - " + ClaudeSessions.relativeTime(session.lastModified(), now);
            JMenuItem item = new JMenuItem(text, tab != null ? new StatusDotIcon(tab) : StatusDotIcon.NOT_RUNNING);
            String prompt = ClaudeSessions.firstPrompt(session.file());
            item.setToolTipText(prompt != null ? prompt + " (" + session.id() + ")" : session.id());
            item.addActionListener(e -> ClaudeTerminalTopComponent.resumeSession(cwd, session));
            add(item);
        }
        addSeparator();
        JMenuItem picker = new JMenuItem(NbBundle.getMessage(SessionsMenu.class, "MENU_ResumePicker"));
        picker.addActionListener(e -> ClaudeTerminalTopComponent.openResumePicker(cwd));
        add(picker);
        JMenuItem more = new JMenuItem(NbBundle.getMessage(SessionsMenu.class, "MENU_ShowMore"));
        more.addActionListener(e -> openSessionsWindow());
        add(more);
    }

    private static void openSessionsWindow() {
        TopComponent tc = WindowManager.getDefault().findTopComponent(ClaudeSessionsTopComponent.PREFERRED_ID);
        if (tc != null) {
            tc.open();
            tc.requestActive();
        }
    }

    /** Open Claude tabs by session id. Call on the EDT. */
    static Map<String, ClaudeTerminalSession> running() {
        ClaudeTerminalTopComponent tc = ClaudeTerminalTopComponent.findInstance();
        return tc != null && tc.isOpened() ? tc.runningSessions() : Map.of();
    }
}
