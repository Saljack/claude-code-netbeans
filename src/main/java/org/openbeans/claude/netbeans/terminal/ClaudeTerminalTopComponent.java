package org.openbeans.claude.netbeans.terminal;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Insets;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import org.netbeans.api.settings.ConvertAsProperties;
import org.openide.util.ImageUtilities;
import org.openide.util.NbBundle;
import org.openide.windows.Mode;
import org.openide.windows.TopComponent;
import org.openide.windows.WindowManager;

@ConvertAsProperties(dtd = "-//org.openbeans.claude.netbeans.terminal//ClaudeTerminal//EN", autostore = false)
@TopComponent.Description(
        preferredID = ClaudeTerminalTopComponent.PREFERRED_ID,
        persistenceType = TopComponent.PERSISTENCE_ONLY_OPENED
)
@TopComponent.Registration(mode = ClaudeTerminalTopComponent.OUTPUT_MODE, openAtStartup = false)
public final class ClaudeTerminalTopComponent extends TopComponent {

    public static final String PREFERRED_ID = "ClaudeTerminalTC";

    static final String OUTPUT_MODE = "output";

    private final JTabbedPane tabs = new JTabbedPane();
    private JPanel pseudoTabPlaceholder;

    /** Set while opening the window for a specific tab, so no default tab is added. */
    private boolean openEmpty;

    /** Tabs read from the saved window state, reopened by componentOpened. */
    private List<SavedTabs.SavedTab> savedTabs = List.of();
    private int savedSelected;

    public ClaudeTerminalTopComponent() {
        setLayout(new BorderLayout());
        setName(NbBundle.getMessage(ClaudeTerminalTopComponent.class, "CTL_ClaudeTerminalTC"));
        setToolTipText(NbBundle.getMessage(ClaudeTerminalTopComponent.class, "HINT_ClaudeTerminalTC"));
        setIcon(ImageUtilities.loadImage("org/openbeans/claude/netbeans/terminal/claudeTerminal.png"));
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.addChangeListener(e -> {
            int sel = tabs.getSelectedIndex();
            if (sel < 0 || pseudoTabPlaceholder == null) {
                return;
            }
            // Never let the "+" pseudo-tab become the selected tab: revert to the
            // last real tab.
            if (tabs.getComponentAt(sel) == pseudoTabPlaceholder) {
                int prev = sel - 1;
                tabs.setSelectedIndex(prev >= 0 ? prev : -1);
            }
        });
        add(tabs, BorderLayout.CENTER);
    }

    private void ensurePseudoTab() {
        if (pseudoTabPlaceholder != null && tabs.indexOfComponent(pseudoTabPlaceholder) >= 0) {
            return;
        }
        pseudoTabPlaceholder = new JPanel();
        int idx = tabs.getTabCount();
        tabs.addTab("", pseudoTabPlaceholder);
        tabs.setTabComponentAt(idx, buildNewTabButton());
    }

    private int pseudoTabIndex() {
        return pseudoTabPlaceholder != null ? tabs.indexOfComponent(pseudoTabPlaceholder) : -1;
    }

    private int realTabCount() {
        int n = tabs.getTabCount();
        return pseudoTabIndex() >= 0 ? n - 1 : n;
    }

    private JButton buildNewTabButton() {
        JButton newTab = new JButton(new GreenPlusIcon(12));
        newTab.setMargin(new Insets(0, 6, 0, 6));
        newTab.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        newTab.setFocusable(false);
        newTab.setContentAreaFilled(false);
        newTab.setToolTipText(NbBundle.getMessage(ClaudeTerminalTopComponent.class, "TT_NewClaudeTab"));
        newTab.addActionListener(e -> duplicateCurrent());
        return newTab;
    }

    /**
     * Opens a new tab using the currently selected tab's cwd and mode (claude
     * stays claude, shell stays shell). If no tab is selected, opens a default
     * claude tab.
     */
    void duplicateCurrent() {
        Component sel = tabs.getSelectedComponent();
        if (sel instanceof ClaudeTerminalSession session) {
            openSession(session.getCwd(), null, session.getMode());
        } else {
            openSession(ClaudeProcessLauncher.resolveCwd(), null, ClaudeTerminalSession.Mode.CLAUDE);
        }
    }

    /**
     * Opens a new shell tab using the given session's cwd. Used by the tab
     * popup menu.
     */
    void openShellLike(ClaudeTerminalSession session) {
        openSession(session.getCwd(), null, ClaudeTerminalSession.Mode.SHELL);
    }

    /**
     * Closes the tab hosting the given session and disposes its child process.
     */
    void closeSession(ClaudeTerminalSession session) {
        int idx = tabs.indexOfComponent(session);
        if (idx >= 0) {
            tabs.remove(idx);
            session.dispose();
        }
    }

    /** Closes every tab except the one hosting {@code keep}. */
    void closeOtherSessions(ClaudeTerminalSession keep) {
        for (int i = tabs.getTabCount() - 1; i >= 0; i--) {
            if (tabs.getComponentAt(i) instanceof ClaudeTerminalSession session && session != keep) {
                closeSession(session);
            }
        }
        tabs.setSelectedComponent(keep);
    }

    /** Number of real tabs (Claude and shell). */
    int sessionCount() {
        return realTabCount();
    }

    /**
     * @return the currently selected Claude session in the tab pane, or
     *         {@code null} if no real tab is selected (only the
     *         placeholder "+" tab exists).
     */
    public ClaudeTerminalSession getCurrentSession() {
        Component selected = tabs.getSelectedComponent();
        return (selected instanceof ClaudeTerminalSession) ? (ClaudeTerminalSession) selected : null;
    }

    public static ClaudeTerminalTopComponent findInstance() {
        TopComponent win = WindowManager.getDefault().findTopComponent(PREFERRED_ID);
        if (win instanceof ClaudeTerminalTopComponent) {
            return (ClaudeTerminalTopComponent) win;
        }
        return null;
    }

    @Override
    public void open() {
        // The @TopComponent.Registration(mode = "output") declaration only
        // controls the initial placement. NetBeans then persists the actual
        // mode in its window-system XML, independent of PERSISTENCE_NEVER --
        // so once the TC has been associated with another mode (accidental
        // drag, layout migration, corrupted state) it keeps reopening there,
        // sometimes inside the editor area. Force-dock into "output" on every
        // closed -> open transition so the terminal reliably lands in the
        // bottom panel.
        if (!isOpened()) {
            Mode output = WindowManager.getDefault().findMode(OUTPUT_MODE);
            if (output != null) {
                output.dockInto(this);
            }
        }
        super.open();
    }

    @Override
    protected void componentOpened() {
        ensurePseudoTab();
        List<SavedTabs.SavedTab> restore = savedTabs;
        savedTabs = List.of();
        if (!restore.isEmpty() && realTabCount() == 0) {
            restoreTabs(restore, savedSelected);
        } else if (realTabCount() == 0 && !openEmpty) {
            openSession(ClaudeProcessLauncher.resolveCwd(), null);
        }
    }

    void writeProperties(Properties p) {
        p.setProperty("version", "1.0");
        List<SavedTabs.SavedTab> saved = new ArrayList<>();
        int selected = 0;
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof ClaudeTerminalSession session) {
                if (session == tabs.getSelectedComponent()) {
                    selected = saved.size();
                }
                boolean claude = session.getMode() == ClaudeTerminalSession.Mode.CLAUDE;
                saved.add(new SavedTabs.SavedTab(session.getCwd(), session.getMode(),
                        baseLabel(tabs.getTitleAt(i), session.getMode()),
                        claude ? session.sessionIdForRestore() : null));
            }
        }
        SavedTabs.write(p, saved, selected);
    }

    void readProperties(Properties p) {
        savedTabs = SavedTabs.read(p);
        savedSelected = SavedTabs.selected(p);
    }

    private static String baseLabel(String title, ClaudeTerminalSession.Mode mode) {
        if (title != null && mode == ClaudeTerminalSession.Mode.SHELL && title.endsWith(" (sh)")) {
            return title.substring(0, title.length() - " (sh)".length());
        }
        return title;
    }

    /** Reopens saved tabs; Claude tabs resume their session if it has a transcript. */
    private void restoreTabs(List<SavedTabs.SavedTab> restore, int selected) {
        List<ClaudeTerminalSession> opened = new ArrayList<>();
        for (SavedTabs.SavedTab tab : restore) {
            File cwd = tab.cwd().isDirectory() ? tab.cwd() : ClaudeProcessLauncher.resolveCwd();
            String id = tab.sessionId();
            boolean resumable = tab.mode() == ClaudeTerminalSession.Mode.CLAUDE && id != null
                    && Files.isRegularFile(ClaudeSessions.projectDir(cwd).resolve(id + ".jsonl"));
            if (resumable) {
                openSession(cwd, tab.label(), tab.mode(), "--resume", id);
            } else {
                openSession(cwd, tab.label(), tab.mode());
            }
            opened.add(getCurrentSession());
        }
        if (selected >= 0 && selected < opened.size() && opened.get(selected) != null) {
            tabs.setSelectedComponent(opened.get(selected));
        }
    }

    @Override
    protected void componentClosed() {
        for (int i = 0; i < tabs.getTabCount(); i++) {
            Component c = tabs.getComponentAt(i);
            if (c instanceof ClaudeTerminalSession session) {
                session.dispose();
            }
        }
        tabs.removeAll();
        pseudoTabPlaceholder = null;
    }

    /**
     * Adds a new tab running claude in the given cwd. If label is null, uses
     * the cwd's basename. Selects the newly added tab.
     */
    public void openSession(File cwd, String label) {
        openSession(cwd, label, ClaudeTerminalSession.Mode.CLAUDE);
    }

    /**
     * Adds a new tab running either claude or the user's default shell in the given cwd.
     */
    public void openSession(File cwd, String label, ClaudeTerminalSession.Mode mode) {
        openSession(cwd, label, mode, new String[0]);
    }

    /**
     * Opens the Claude Terminal window (if needed) and resumes the given
     * session, or selects the tab that already has it loaded.
     */
    public static void resumeSession(File cwd, ClaudeSessions.SessionInfo info) {
        ClaudeTerminalTopComponent tc = showInstance();
        if (tc == null) {
            return;
        }
        ClaudeTerminalSession running = tc.findRunning(info.id());
        if (running != null) {
            selectSession(running);
            return;
        }
        tc.openSession(cwd, TerminalTargets.sessionLabel(cwd, info.title()),
                ClaudeTerminalSession.Mode.CLAUDE, "--resume", info.id());
        tc.requestActive();
    }

    /** Opens a new tab with a copy of the session under a new id (--fork-session). */
    public static void forkSession(File cwd, ClaudeSessions.SessionInfo info) {
        ClaudeTerminalTopComponent tc = showInstance();
        if (tc == null) {
            return;
        }
        tc.openSession(cwd, TerminalTargets.sessionLabel(cwd, ClaudeSessions.forkTitle(info.title())),
                ClaudeTerminalSession.Mode.CLAUDE, "--resume", info.id(), "--fork-session");
        tc.requestActive();
    }

    /** Claude tabs (not shell tabs). Call on the EDT. */
    public List<ClaudeTerminalSession> claudeSessions() {
        List<ClaudeTerminalSession> sessions = new ArrayList<>();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof ClaudeTerminalSession session
                    && session.getMode() == ClaudeTerminalSession.Mode.CLAUDE) {
                sessions.add(session);
            }
        }
        return sessions;
    }

    /** Opens a tab with the CLI's own interactive session picker. */
    public static void openResumePicker(File cwd) {
        openClaude(cwd, "--resume");
    }

    /** Opens a new Claude tab in {@code cwd} running claude with the given args. */
    public static void openClaude(File cwd, String... claudeArgs) {
        ClaudeTerminalTopComponent tc = showInstance();
        if (tc == null) {
            return;
        }
        tc.openSession(cwd, null, ClaudeTerminalSession.Mode.CLAUDE, claudeArgs);
        tc.requestActive();
    }

    /** Open Claude tabs by the session id their CLI has loaded. Call on the EDT. */
    public Map<String, ClaudeTerminalSession> runningSessions() {
        Map<String, ClaudeTerminalSession> running = new HashMap<>();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof ClaudeTerminalSession session) {
                String id = session.currentSessionId();
                if (id != null) {
                    running.put(id, session);
                }
            }
        }
        return running;
    }

    private ClaudeTerminalSession findRunning(String sessionId) {
        return runningSessions().get(sessionId);
    }

    /** Brings the given tab to front and focuses the terminal window. */
    public static void selectSession(ClaudeTerminalSession session) {
        ClaudeTerminalTopComponent tc = showInstance();
        if (tc != null && tc.tabs.indexOfComponent(session) >= 0) {
            tc.tabs.setSelectedComponent(session);
            tc.requestActive();
            session.focusTerminal();
        }
    }

    /** Lists the tabs in the Ctrl+Tab window switcher. */
    @Override
    public SubComponent[] getSubComponents() {
        return subComponents(tabs);
    }

    static SubComponent[] subComponents(JTabbedPane tabs) {
        List<SubComponent> subComponents = new ArrayList<>();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof ClaudeTerminalSession session) {
                subComponents.add(new SubComponent(tabs.getTitleAt(i), session.getCwd().getPath(),
                        e -> selectSession(session), session == tabs.getSelectedComponent()));
            }
        }
        // The switcher hides the active tab, so a single one would leave an empty column.
        return subComponents.size() < 2 ? new SubComponent[0] : subComponents.toArray(SubComponent[]::new);
    }

    private static ClaudeTerminalTopComponent showInstance() {
        ClaudeTerminalTopComponent tc = findInstance();
        if (tc != null && !tc.isOpened()) {
            tc.openEmpty = true;
            try {
                tc.open();
            } finally {
                tc.openEmpty = false;
            }
        }
        return tc;
    }

    /**
     * Adds a new tab; {@code claudeArgs} go to every claude launch of the tab.
     */
    public void openSession(File cwd, String label, ClaudeTerminalSession.Mode mode, String... claudeArgs) {
        if (cwd == null) {
            cwd = ClaudeProcessLauncher.resolveCwd();
        }
        String title = label != null && !label.isEmpty() ? label : safeName(cwd);
        if (mode == ClaudeTerminalSession.Mode.SHELL) {
            title = title + " (sh)";
        }
        ClaudeTerminalSession session = new ClaudeTerminalSession(cwd, mode, claudeArgs);
        ensurePseudoTab();
        int pseudoIdx = pseudoTabIndex();
        int idx = pseudoIdx >= 0 ? pseudoIdx : tabs.getTabCount();
        tabs.insertTab(title, null, session, null, idx);
        tabs.setTabComponentAt(idx, new ClosableTabHeader(this, tabs, session, title));
        tabs.setSelectedIndex(idx);
        session.start();
    }

    private static String safeName(File cwd) {
        String name = cwd.getName();
        return name.isEmpty() ? "claude" : name;
    }
}
