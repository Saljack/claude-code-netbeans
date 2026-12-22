package org.openbeans.claude.netbeans.terminal;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.prefs.Preferences;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JToolBar;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import org.netbeans.api.project.Project;
import org.netbeans.api.project.ProjectManager;
import org.netbeans.api.project.ProjectUtils;
import org.netbeans.api.project.ui.OpenProjects;
import org.netbeans.api.settings.ConvertAsProperties;
import org.openide.DialogDisplayer;
import org.openide.NotifyDescriptor;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.cookies.OpenCookie;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.loaders.DataObject;
import org.openide.loaders.DataObjectNotFoundException;
import org.openide.util.ImageUtilities;
import org.openide.util.NbBundle;
import org.openide.util.NbPreferences;
import org.openide.util.RequestProcessor;
import org.openide.util.Utilities;
import org.openide.windows.TopComponent;

/**
 * Navigator-like window listing the Claude Code sessions of the selected
 * project, or of all open projects.
 */
@ConvertAsProperties(dtd = "-//org.openbeans.claude.netbeans.terminal//ClaudeSessions//EN", autostore = false)
@TopComponent.Description(
        preferredID = ClaudeSessionsTopComponent.PREFERRED_ID,
        persistenceType = TopComponent.PERSISTENCE_ALWAYS
)
@TopComponent.Registration(mode = "navigator", openAtStartup = false)
@ActionID(category = "Window", id = "org.openbeans.claude.netbeans.terminal.ClaudeSessionsTopComponent")
@ActionReference(path = "Menu/Window/Tools", position = 1450)
@TopComponent.OpenActionRegistration(
        displayName = "#CTL_ClaudeSessionsAction",
        preferredID = ClaudeSessionsTopComponent.PREFERRED_ID
)
public final class ClaudeSessionsTopComponent extends TopComponent {

    static final String PREFERRED_ID = "ClaudeSessionsTC";

    private static final String PREF_ALL_PROJECTS = "sessions.allProjects";
    private static final int REFRESH_MS = 10_000;
    static final int MAX_SWITCHER_SESSIONS = 15;
    private static final RequestProcessor RP = new RequestProcessor("ClaudeSessions", 1);

    private record Group(String label, File cwd, Icon icon, List<ClaudeSessions.SessionInfo> sessions) {
    }

    record SessionNode(File cwd, ClaudeSessions.SessionInfo info) {
        @Override
        public String toString() {
            return info.title();
        }
    }

    private record GroupNode(String label, File cwd) {
        @Override
        public String toString() {
            return label;
        }
    }

    private final JTree tree = new JTree(new DefaultTreeModel(new DefaultMutableTreeNode()));
    private final JTextField filter = new JTextField();
    private final JToggleButton allProjects = new JToggleButton();
    private final JLabel emptyLabel = new JLabel();
    private final Timer refreshTimer = new Timer(REFRESH_MS, e -> refreshIfChanged());
    private final JScrollPane scroll = new JScrollPane(tree);

    /** Folders currently shown, with their display names. */
    private List<TerminalTargets.Target> scope = List.of();
    private List<Group> groups = List.of();
    private Map<String, ClaudeTerminalSession> running = Map.of();
    private final Map<File, Icon> groupIcons = new HashMap<>();
    /** Status listeners on the tabs of running sessions; they repaint the dots. */
    private final Map<ClaudeTerminalSession, Consumer<ClaudeTerminalSession.ActivityState>> watched = new HashMap<>();
    private final Map<File, Long> stamps = new HashMap<>();
    private boolean loading;

    private final PropertyChangeListener registryListener = this::registryChanged;
    private final PropertyChangeListener openProjectsListener = e -> {
        if (OpenProjects.PROPERTY_OPEN_PROJECTS.equals(e.getPropertyName())) {
            SwingUtilities.invokeLater(this::updateScope);
        }
    };

    public ClaudeSessionsTopComponent() {
        setName(NbBundle.getMessage(ClaudeSessionsTopComponent.class, "CTL_ClaudeSessionsTC"));
        setToolTipText(NbBundle.getMessage(ClaudeSessionsTopComponent.class, "HINT_ClaudeSessionsTC"));
        setIcon(ImageUtilities.loadImage("org/openbeans/claude/netbeans/terminal/claudeSessions.png"));
        setLayout(new BorderLayout());
        add(buildToolbar(), BorderLayout.NORTH);

        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setCellRenderer(new SessionRenderer());
        ToolTipManager.sharedInstance().registerComponent(tree);
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2) {
                    SessionNode node = sessionAt(e);
                    if (node != null) {
                        ClaudeTerminalTopComponent.resumeSession(node.cwd(), node.info());
                    }
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                maybePopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybePopup(e);
            }
        });
        tree.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "resume");
        tree.getActionMap().put("resume", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                SessionNode node = selectedSession();
                if (node != null) {
                    ClaudeTerminalTopComponent.resumeSession(node.cwd(), node.info());
                }
            }
        });

        JPanel center = new JPanel(new BorderLayout());
        center.add(scroll, BorderLayout.CENTER);
        emptyLabel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        emptyLabel.setEnabled(false);
        center.add(emptyLabel, BorderLayout.SOUTH);
        add(center, BorderLayout.CENTER);
    }

    private JToolBar buildToolbar() {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        allProjects.setIcon(ImageUtilities.loadImageIcon("org/netbeans/modules/project/ui/resources/openProject.png", false));
        if (allProjects.getIcon() == null) {
            allProjects.setText("All");
        }
        allProjects.setToolTipText(NbBundle.getMessage(ClaudeSessionsTopComponent.class, "TT_SessionsAllProjects"));
        allProjects.setFocusable(false);
        allProjects.setSelected(prefs().getBoolean(PREF_ALL_PROJECTS, false));
        allProjects.addActionListener(e -> {
            prefs().putBoolean(PREF_ALL_PROJECTS, allProjects.isSelected());
            updateScope();
        });
        bar.add(allProjects);

        filter.setToolTipText(NbBundle.getMessage(ClaudeSessionsTopComponent.class, "TT_SessionsFilter"));
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                rebuildTree();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                rebuildTree();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                rebuildTree();
            }
        });
        bar.add(filter);

        JButton refresh = new JButton(ImageUtilities.loadImageIcon("org/openide/resources/html/refresh.png", false));
        if (refresh.getIcon() == null) {
            refresh.setText("Refresh");
        }
        refresh.setToolTipText(NbBundle.getMessage(ClaudeSessionsTopComponent.class, "TT_SessionsRefresh"));
        refresh.setFocusable(false);
        refresh.addActionListener(e -> reload());
        bar.add(refresh);
        return bar;
    }

    @Override
    protected void componentOpened() {
        TopComponent.getRegistry().addPropertyChangeListener(registryListener);
        OpenProjects.getDefault().addPropertyChangeListener(openProjectsListener);
        updateScope();
    }

    @Override
    protected void componentClosed() {
        TopComponent.getRegistry().removePropertyChangeListener(registryListener);
        OpenProjects.getDefault().removePropertyChangeListener(openProjectsListener);
        refreshTimer.stop();
        unwatchAll();
    }

    @Override
    protected void componentShowing() {
        refreshTimer.start();
        reload();
    }

    @Override
    protected void componentHidden() {
        refreshTimer.stop();
        unwatchAll();
    }

    private void registryChanged(PropertyChangeEvent e) {
        String name = e.getPropertyName();
        if (TopComponent.Registry.PROP_ACTIVATED.equals(name)
                || TopComponent.Registry.PROP_ACTIVATED_NODES.equals(name)) {
            SwingUtilities.invokeLater(this::updateScope);
        }
    }

    /** Recomputes which folders to show; keeps the scope while this window is focused. */
    private void updateScope() {
        if (!isOpened()) {
            return;
        }
        TopComponent active = TopComponent.getRegistry().getActivated();
        if (active == this && !scope.isEmpty() && !allProjects.isSelected()) {
            return;
        }
        List<TerminalTargets.Target> next = allProjects.isSelected() ? openProjects() : selectedProject(active);
        if (!sameFolders(next, scope)) {
            scope = next;
            stamps.clear();
            reload();
        }
    }

    private List<TerminalTargets.Target> selectedProject(TopComponent active) {
        if (active instanceof ClaudeTerminalTopComponent terminal) {
            ClaudeTerminalSession session = terminal.getCurrentSession();
            if (session != null) {
                return List.of(new TerminalTargets.Target(session.getCwd(), session.getCwd().getName()));
            }
        }
        TerminalTargets.Target target = TerminalTargets.projectOf(Utilities.actionsGlobalContext());
        if (target == null && active != null) {
            target = TerminalTargets.projectOf(active.getLookup());
        }
        if (target != null) {
            return List.of(target);
        }
        if (active == this) {
            return scope;
        }
        return openProjects();
    }

    private static List<TerminalTargets.Target> openProjects() {
        List<TerminalTargets.Target> targets = new ArrayList<>();
        for (Project p : OpenProjects.getDefault().getOpenProjects()) {
            TerminalTargets.Target t = TerminalTargets.toTarget(p);
            if (t != null) {
                targets.add(t);
            }
        }
        return targets;
    }

    private static boolean sameFolders(List<TerminalTargets.Target> a, List<TerminalTargets.Target> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!Objects.equals(a.get(i).cwd, b.get(i).cwd)) {
                return false;
            }
        }
        return true;
    }

    /** Reloads the session lists off the EDT. */
    private void reload() {
        if (loading) {
            return;
        }
        loading = true;
        List<TerminalTargets.Target> folders = scope;
        List<TabPid> tabs = claudeTabs();
        RP.post(() -> {
            Map<String, ClaudeTerminalSession> nowRunning = resolveRunning(tabs);
            List<Group> loaded = new ArrayList<>();
            Map<File, Long> newStamps = new HashMap<>();
            for (TerminalTargets.Target t : folders) {
                newStamps.put(t.cwd, ClaudeSessions.stamp(t.cwd));
                List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(t.cwd, Integer.MAX_VALUE);
                for (ClaudeSessions.SessionInfo s : sessions) {
                    ClaudeSessions.firstPrompt(s.file());
                }
                loaded.add(new Group(t.label, t.cwd, folderIcon(t.cwd), sessions));
            }
            SwingUtilities.invokeLater(() -> {
                loading = false;
                if (folders != scope) {
                    reload();
                    return;
                }
                groups = loaded;
                stamps.clear();
                stamps.putAll(newStamps);
                setRunning(nowRunning);
                rebuildTree();
            });
        });
    }

    private record TabPid(ClaudeTerminalSession session, long pid) {
    }

    /** Pids of the open Claude tabs; collected on the EDT, files read later off it. */
    private static List<TabPid> claudeTabs() {
        ClaudeTerminalTopComponent tc = ClaudeTerminalTopComponent.findInstance();
        if (tc == null || !tc.isOpened()) {
            return List.of();
        }
        List<TabPid> tabs = new ArrayList<>();
        for (ClaudeTerminalSession session : tc.claudeSessions()) {
            long pid = session.pid();
            if (pid > 0) {
                tabs.add(new TabPid(session, pid));
            }
        }
        return tabs;
    }

    private static Map<String, ClaudeTerminalSession> resolveRunning(List<TabPid> tabs) {
        Map<String, ClaudeTerminalSession> result = new HashMap<>();
        for (TabPid tab : tabs) {
            String id = tab.session().currentSessionId();
            if (id != null) {
                result.put(id, tab.session());
            }
        }
        return result;
    }

    private void refreshIfChanged() {
        List<TerminalTargets.Target> folders = scope;
        Map<File, Long> known = new HashMap<>(stamps);
        List<TabPid> tabs = claudeTabs();
        RP.post(() -> {
            Map<String, ClaudeTerminalSession> nowRunning = resolveRunning(tabs);
            boolean changed = false;
            for (TerminalTargets.Target t : folders) {
                if (ClaudeSessions.stamp(t.cwd) != known.getOrDefault(t.cwd, -1L)) {
                    changed = true;
                    break;
                }
            }
            boolean reloadNeeded = changed;
            SwingUtilities.invokeLater(() -> {
                setRunning(nowRunning);
                if (reloadNeeded) {
                    reload();
                }
            });
        });
    }

    /** Swaps the running-session map and keeps one status listener per running tab. */
    private void setRunning(Map<String, ClaudeTerminalSession> next) {
        for (ClaudeTerminalSession session : new ArrayList<>(watched.keySet())) {
            if (!next.containsValue(session)) {
                session.removeStateListener(watched.remove(session));
            }
        }
        for (ClaudeTerminalSession session : next.values()) {
            watched.computeIfAbsent(session, s -> {
                Consumer<ClaudeTerminalSession.ActivityState> listener = state -> SwingUtilities.invokeLater(() -> {
                    tree.repaint();
                    if (state == ClaudeTerminalSession.ActivityState.DEAD) {
                        refreshIfChanged();
                    }
                });
                s.addStateListener(listener);
                return listener;
            });
        }
        if (!next.equals(running)) {
            running = next;
            tree.repaint();
        }
    }

    private void unwatchAll() {
        for (Map.Entry<ClaudeTerminalSession, Consumer<ClaudeTerminalSession.ActivityState>> e : watched.entrySet()) {
            e.getKey().removeStateListener(e.getValue());
        }
        watched.clear();
    }

    private String displayTitle(ClaudeSessions.SessionInfo info) {
        ClaudeTerminalSession tab = running.get(info.id());
        return tab != null ? tab.displayTitle(info.title()) : info.title();
    }

    /** Lists the latest shown sessions in the Ctrl+Tab window switcher. */
    @Override
    public SubComponent[] getSubComponents() {
        List<SessionNode> shown = new ArrayList<>();
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) tree.getModel().getRoot();
        for (int g = 0; g < root.getChildCount(); g++) {
            for (int i = 0; i < root.getChildAt(g).getChildCount(); i++) {
                if (((DefaultMutableTreeNode) root.getChildAt(g).getChildAt(i)).getUserObject() instanceof SessionNode node) {
                    shown.add(node);
                }
            }
        }
        return subComponents(shown, this::displayTitle,
                node -> ClaudeTerminalTopComponent.resumeSession(node.cwd(), node.info()));
    }

    static SubComponent[] subComponents(List<SessionNode> sessions,
            Function<ClaudeSessions.SessionInfo, String> title, Consumer<SessionNode> open) {

        return sessions.stream()
                .sorted(Comparator.comparingLong((SessionNode node) -> node.info().lastModified()).reversed())
                .limit(MAX_SWITCHER_SESSIONS)
                .map(node -> new SubComponent(title.apply(node.info()),
                        TerminalTargets.sessionLabel(node.cwd(), title.apply(node.info())),
                        e -> open.accept(node), false))
                .toArray(SubComponent[]::new);
    }

    private void rebuildTree() {
        String text = filter.getText().trim().toLowerCase(Locale.ROOT);
        List<GroupNode> groupNodes = new ArrayList<>();
        List<List<SessionNode>> children = new ArrayList<>();
        int shown = 0;
        for (Group g : groups) {
            List<SessionNode> nodes = new ArrayList<>();
            for (ClaudeSessions.SessionInfo s : g.sessions()) {
                if (text.isEmpty() || displayTitle(s).toLowerCase(Locale.ROOT).contains(text)) {
                    nodes.add(new SessionNode(g.cwd(), s));
                }
            }
            if (!nodes.isEmpty() || text.isEmpty()) {
                groupNodes.add(new GroupNode(g.label(), g.cwd()));
                groupIcons.put(g.cwd(), g.icon());
                children.add(nodes);
                shown += nodes.size();
            }
        }
        DefaultTreeModel model = (DefaultTreeModel) tree.getModel();
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) model.getRoot();
        if (sameShape(root, groupNodes, children)) {
            updateInPlace(model, root, children);
        } else {
            replaceModel(groupNodes, children);
        }
        if (scope.isEmpty()) {
            emptyLabel.setText(NbBundle.getMessage(ClaudeSessionsTopComponent.class, "LBL_SessionsNoProject"));
        } else if (shown == 0) {
            emptyLabel.setText(NbBundle.getMessage(ClaudeSessionsTopComponent.class, "MENU_NoSessions"));
        } else {
            emptyLabel.setText(" ");
        }
    }

    /** Same groups and the same sessions in the same order: only titles or times changed. */
    private static boolean sameShape(DefaultMutableTreeNode root, List<GroupNode> groupNodes,
            List<List<SessionNode>> children) {

        if (root.getChildCount() != groupNodes.size()) {
            return false;
        }
        for (int g = 0; g < groupNodes.size(); g++) {
            DefaultMutableTreeNode groupNode = (DefaultMutableTreeNode) root.getChildAt(g);
            if (!groupNodes.get(g).equals(groupNode.getUserObject())
                    || groupNode.getChildCount() != children.get(g).size()) {
                return false;
            }
            for (int i = 0; i < children.get(g).size(); i++) {
                Object old = ((DefaultMutableTreeNode) groupNode.getChildAt(i)).getUserObject();
                if (!(old instanceof SessionNode oldNode)
                        || !oldNode.info().id().equals(children.get(g).get(i).info().id())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void updateInPlace(DefaultTreeModel model, DefaultMutableTreeNode root,
            List<List<SessionNode>> children) {

        for (int g = 0; g < children.size(); g++) {
            DefaultMutableTreeNode groupNode = (DefaultMutableTreeNode) root.getChildAt(g);
            for (int i = 0; i < children.get(g).size(); i++) {
                DefaultMutableTreeNode node = (DefaultMutableTreeNode) groupNode.getChildAt(i);
                node.setUserObject(children.get(g).get(i));
                model.nodeChanged(node);
            }
        }
    }

    /** New model, keeping selection, collapsed groups and scroll position. */
    private void replaceModel(List<GroupNode> groupNodes, List<List<SessionNode>> children) {
        SessionNode selected = selectedSession();
        java.util.Set<GroupNode> collapsed = new java.util.HashSet<>();
        DefaultMutableTreeNode oldRoot = (DefaultMutableTreeNode) tree.getModel().getRoot();
        for (int g = 0; g < oldRoot.getChildCount(); g++) {
            DefaultMutableTreeNode groupNode = (DefaultMutableTreeNode) oldRoot.getChildAt(g);
            if (!tree.isExpanded(new TreePath(groupNode.getPath()))
                    && groupNode.getUserObject() instanceof GroupNode label) {
                collapsed.add(label);
            }
        }
        java.awt.Point view = scroll.getViewport().getViewPosition();

        DefaultMutableTreeNode root = new DefaultMutableTreeNode();
        TreePath select = null;
        for (int g = 0; g < groupNodes.size(); g++) {
            DefaultMutableTreeNode groupNode = new DefaultMutableTreeNode(groupNodes.get(g));
            for (SessionNode s : children.get(g)) {
                DefaultMutableTreeNode node = new DefaultMutableTreeNode(s, false);
                groupNode.add(node);
                if (selected != null && selected.info().id().equals(s.info().id())) {
                    select = new TreePath(node.getPath());
                }
            }
            root.add(groupNode);
        }
        tree.setModel(new DefaultTreeModel(root));
        for (int g = 0; g < root.getChildCount(); g++) {
            DefaultMutableTreeNode groupNode = (DefaultMutableTreeNode) root.getChildAt(g);
            if (!collapsed.contains(groupNode.getUserObject())) {
                tree.expandPath(new TreePath(groupNode.getPath()));
            }
        }
        if (select != null) {
            tree.setSelectionPath(select);
        }
        scroll.getViewport().setViewPosition(view);
    }

    private SessionNode sessionAt(MouseEvent e) {
        TreePath path = tree.getPathForLocation(e.getX(), e.getY());
        if (path == null) {
            return null;
        }
        tree.setSelectionPath(path);
        Object value = ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
        return value instanceof SessionNode node ? node : null;
    }

    private SessionNode selectedSession() {
        TreePath path = tree.getSelectionPath();
        if (path == null) {
            return null;
        }
        Object value = ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
        return value instanceof SessionNode node ? node : null;
    }

    /** Project icon for a project folder, the folder icon otherwise. Off the EDT. */
    private static Icon folderIcon(File cwd) {
        FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(cwd));
        if (fo != null && fo.isFolder()) {
            try {
                Project project = ProjectManager.getDefault().findProject(fo);
                if (project != null) {
                    return ProjectUtils.getInformation(project).getIcon();
                }
            } catch (IOException | IllegalArgumentException ex) {
                // not a project
            }
        }
        return UIManager.getIcon("Tree.closedIcon");
    }

    private void maybeGroupPopup(MouseEvent e, GroupNode group) {
        JPopupMenu popup = new JPopupMenu();
        JMenuItem create = item("MENU_GroupNewSession", true, () -> ClaudeTerminalTopComponent.openClaude(group.cwd()));
        create.setFont(create.getFont().deriveFont(Font.BOLD));
        popup.add(create);
        popup.add(item("MENU_ResumeLastSession", true, () -> ClaudeTerminalTopComponent.openClaude(group.cwd(), "--continue")));
        popup.add(item("MENU_ResumePicker", true, () -> ClaudeTerminalTopComponent.openResumePicker(group.cwd())));
        popup.addSeparator();
        popup.add(item("TT_SessionsRefresh", true, () -> {
            stamps.clear();
            reload();
        }));
        popup.show(tree, e.getX(), e.getY());
    }

    private void maybePopup(MouseEvent e) {
        if (!e.isPopupTrigger()) {
            return;
        }
        TreePath path = tree.getPathForLocation(e.getX(), e.getY());
        if (path != null
                && ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject() instanceof GroupNode group) {
            tree.setSelectionPath(path);
            maybeGroupPopup(e, group);
            return;
        }
        SessionNode node = sessionAt(e);
        if (node == null) {
            return;
        }
        boolean isRunning = running.containsKey(node.info().id());
        JPopupMenu popup = new JPopupMenu();
        JMenuItem open = item("MENU_SessionOpen", true,
                () -> ClaudeTerminalTopComponent.resumeSession(node.cwd(), node.info()));
        open.setFont(open.getFont().deriveFont(Font.BOLD));
        popup.add(open);
        popup.add(item("MENU_SessionFork", true,
                () -> ClaudeTerminalTopComponent.forkSession(node.cwd(), node.info())));
        popup.add(item("MENU_SessionRename", true, () -> rename(node)));
        popup.add(item("MENU_SessionCopyId", true, () -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(node.info().id()), null)));
        popup.add(item("MENU_SessionOpenTranscript", true, () -> openTranscript(node.info())));
        popup.addSeparator();
        popup.add(item("MENU_SessionDelete", !isRunning, () -> delete(node.info())));
        popup.show(tree, e.getX(), e.getY());
    }

    private static JMenuItem item(String key, boolean enabled, Runnable action) {
        JMenuItem item = new JMenuItem(NbBundle.getMessage(ClaudeSessionsTopComponent.class, key));
        item.setEnabled(enabled);
        item.addActionListener(e -> action.run());
        return item;
    }

    private static void openTranscript(ClaudeSessions.SessionInfo info) {
        FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(info.file().toFile()));
        if (fo == null) {
            return;
        }
        try {
            OpenCookie open = DataObject.find(fo).getLookup().lookup(OpenCookie.class);
            if (open != null) {
                open.open();
            }
        } catch (DataObjectNotFoundException ex) {
            // File vanished meanwhile; nothing to open.
        }
    }

    private void rename(SessionNode node) {
        ClaudeSessions.SessionInfo info = node.info();
        NotifyDescriptor.InputLine input = new NotifyDescriptor.InputLine(
                NbBundle.getMessage(ClaudeSessionsTopComponent.class, "LBL_SessionRenameTitle"),
                NbBundle.getMessage(ClaudeSessionsTopComponent.class, "MENU_SessionRename"));
        input.setInputText(info.title());
        if (DialogDisplayer.getDefault().notify(input) != NotifyDescriptor.OK_OPTION) {
            return;
        }
        String name = ClaudeSessions.oneLine(input.getInputText());
        if (name.isEmpty() || name.equals(info.title())) {
            return;
        }
        ClaudeTerminalSession tab = running.get(info.id());
        if (tab != null) {
            // A running CLI keeps re-writing its own title, so rename through it.
            if (tab.getActivityState() != ClaudeTerminalSession.ActivityState.IDLE) {
                DialogDisplayer.getDefault().notify(new NotifyDescriptor.Message(
                        NbBundle.getMessage(ClaudeSessionsTopComponent.class, "MSG_SessionRenameBusy"),
                        NotifyDescriptor.WARNING_MESSAGE));
                return;
            }
            ClaudeTerminalTopComponent.selectSession(tab);
            tab.pasteText("/rename " + name);
            // Enter in the same write would be read as part of a paste, not as submit.
            Timer submit = new Timer(150, e -> tab.pasteText("\r"));
            submit.setRepeats(false);
            submit.start();
            return;
        }
        RP.post(() -> {
            ClaudeSessions.rename(info, name);
            SwingUtilities.invokeLater(this::reload);
        });
    }

    private void delete(ClaudeSessions.SessionInfo info) {
        NotifyDescriptor confirm = new NotifyDescriptor.Confirmation(
                NbBundle.getMessage(ClaudeSessionsTopComponent.class, "MSG_SessionDeleteConfirm", info.title()),
                NotifyDescriptor.OK_CANCEL_OPTION, NotifyDescriptor.WARNING_MESSAGE);
        if (DialogDisplayer.getDefault().notify(confirm) == NotifyDescriptor.OK_OPTION) {
            RP.post(() -> {
                ClaudeSessions.delete(info);
                SwingUtilities.invokeLater(this::reload);
            });
        }
    }

    private static Preferences prefs() {
        return NbPreferences.forModule(ClaudeSessionsTopComponent.class);
    }

    void writeProperties(Properties p) {
        p.setProperty("version", "1.0");
    }

    void readProperties(Properties p) {
        // Nothing beyond the window state; the toggle lives in NbPreferences.
    }

    private final class SessionRenderer extends DefaultTreeCellRenderer {

        @Override
        public Component getTreeCellRendererComponent(JTree t, Object value, boolean selected,
                boolean expanded, boolean leaf, int row, boolean hasFocus) {

            Component c = super.getTreeCellRendererComponent(t, value, selected, expanded, leaf, row, hasFocus);
            setToolTipText(null);
            Object user = ((DefaultMutableTreeNode) value).getUserObject();
            if (user instanceof SessionNode node) {
                ClaudeSessions.SessionInfo info = node.info();
                ClaudeTerminalSession tab = running.get(info.id());
                setText(displayTitle(info) + "  "
                        + ClaudeSessions.relativeTime(info.lastModified(), System.currentTimeMillis()));
                setIcon(tab != null ? new StatusDotIcon(tab) : StatusDotIcon.NOT_RUNNING);
                boolean isRunning = tab != null;
                setFont(getFont().deriveFont(isRunning ? Font.BOLD : Font.PLAIN));
                String prompt = ClaudeSessions.firstPrompt(info.file());
                setToolTipText(prompt != null ? prompt + " (" + info.id() + ")" : info.id());
            } else if (user instanceof GroupNode group) {
                setFont(getFont().deriveFont(Font.BOLD));
                Icon icon = groupIcons.get(group.cwd());
                if (icon != null) {
                    setIcon(icon);
                }
                setToolTipText(group.cwd().getPath());
            }
            return c;
        }
    }
}
