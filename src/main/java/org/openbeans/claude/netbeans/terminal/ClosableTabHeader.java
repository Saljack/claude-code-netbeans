package org.openbeans.claude.netbeans.terminal;

import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.JToolTip;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import org.netbeans.api.project.Project;
import org.netbeans.api.project.ProjectUtils;
import org.netbeans.libs.git.GitBranch;
import org.openide.util.ImageUtilities;
import org.openide.util.NbBundle;
import org.openide.util.RequestProcessor;

final class ClosableTabHeader extends JPanel {

    static final int MAX_LABEL_LENGTH = 40;
    private static final String FOLDER_ICON = "org/openide/loaders/defaultFolder.gif";
    private static final String GIT_ICONS = "org/netbeans/modules/git/resources/icons/";
    private static final long GIT_REFRESH_MILLIS = 3000;
    private static final RequestProcessor GIT_RP = new RequestProcessor("ClaudeTabGitStatus", 1);

    private final ClaudeTerminalTopComponent owner;
    private final JTabbedPane tabs;
    private final ClaudeTerminalSession session;
    private volatile GitSummary gitStatus;
    private volatile long gitQueriedAt;

    ClosableTabHeader(ClaudeTerminalTopComponent owner, JTabbedPane tabs, ClaudeTerminalSession session, String label) {
        super(new FlowLayout(FlowLayout.LEFT, 4, 0));
        this.owner = owner;
        this.tabs = tabs;
        this.session = session;
        setOpaque(false);

        // Status dot that reflects the session's ActivityState:
        //  - IDLE  (green) -- prompt is idle, waiting for user input
        //  - BUSY  (amber) -- CLI is producing output / processing
        //  - DEAD  (gray)  -- PTY process has exited
        final JLabel statusDot = new JLabel(new StatusDotIcon(session));
        statusDot.setToolTipText(statusTooltip(session.getActivityState()));
        session.addStateListener(state -> SwingUtilities.invokeLater(() -> {
            statusDot.setToolTipText(statusTooltip(state));
            statusDot.repaint();
        }));
        add(statusDot);

        JLabel labelComp = new JLabel(shorten(label, MAX_LABEL_LENGTH)) {
            @Override
            public String getToolTipText() {
                return tabTooltip(label);
            }

            @Override
            public JToolTip createToolTip() {
                return new TabInfoToolTip(this, () -> tooltipContent(label));
            }
        };
        ToolTipManager.sharedInstance().registerComponent(labelComp);
        labelComp.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                refreshGitStatus();
            }
        });
        add(labelComp);

        JButton close = new JButton("×");
        close.setMargin(new Insets(0, 4, 0, 4));
        close.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        close.setContentAreaFilled(false);
        close.setOpaque(false);
        close.setFocusable(false);
        close.setRolloverEnabled(true);
        close.setToolTipText(NbBundle.getMessage(ClosableTabHeader.class, "TT_CloseTab"));
        close.addActionListener(e -> closeThisTab());
        // Mimic the editor tab close button: red rounded square on hover,
        // transparent otherwise. JButton's rolloverEnabled + getModel() is
        // a more reliable hover signal than a MouseListener since it also
        // tracks pressed/released transitions correctly.
        installCloseButtonHoverPaint(close);
        add(close);

        JPopupMenu popup = buildPopupMenu();
        MouseAdapter handler = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    selectThisTab();
                    popup.show(e.getComponent(), e.getX(), e.getY());
                } else if (SwingUtilities.isMiddleMouseButton(e)) {
                    closeThisTab();
                } else if (SwingUtilities.isLeftMouseButton(e)) {
                    selectThisTab();
                    if (e.getClickCount() == 2) {
                        // Match NetBeans' standard editor-tab behaviour:
                        // double-click toggles maximize on the owning
                        // TopComponent.
                        toggleMaximize();
                    }
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    selectThisTab();
                    popup.show(e.getComponent(), e.getX(), e.getY());
                }
            }
        };
        addMouseListener(handler);
        labelComp.addMouseListener(handler);
    }

    private JPopupMenu buildPopupMenu() {
        JPopupMenu popup = new JPopupMenu();
        popup.add(new JMenuItem(new AbstractAction(
                NbBundle.getMessage(ClosableTabHeader.class, "MENU_DuplicateTab")) {
            @Override
            public void actionPerformed(ActionEvent e) {
                selectThisTab();
                owner.duplicateCurrent();
            }
        }));
        popup.add(new JMenuItem(new AbstractAction(
                NbBundle.getMessage(ClosableTabHeader.class, "MENU_NewShellHere")) {
            @Override
            public void actionPerformed(ActionEvent e) {
                owner.openShellLike(session);
            }
        }));
        popup.addSeparator();
        popup.add(new SessionsMenu(session.getCwd()));
        popup.addSeparator();
        popup.add(new JMenuItem(new AbstractAction(
                NbBundle.getMessage(ClosableTabHeader.class, "MENU_CloseTab")) {
            @Override
            public void actionPerformed(ActionEvent e) {
                closeThisTab();
            }
        }));
        popup.add(new JMenuItem(new AbstractAction(
                NbBundle.getMessage(ClosableTabHeader.class, "MENU_CloseAllTabs")) {
            @Override
            public void actionPerformed(ActionEvent e) {
                owner.close();
            }
        }));
        JMenuItem closeOthers = new JMenuItem(new AbstractAction(
                NbBundle.getMessage(ClosableTabHeader.class, "MENU_CloseOtherTabs")) {
            @Override
            public void actionPerformed(ActionEvent e) {
                owner.closeOtherSessions(session);
            }
        });
        popup.add(closeOthers);
        popup.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                closeOthers.setEnabled(owner.sessionCount() > 1);
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
            }
        });
        return popup;
    }

    private void selectThisTab() {
        int idx = tabs.indexOfComponent(session);
        if (idx >= 0 && tabs.getSelectedIndex() != idx) {
            tabs.setSelectedIndex(idx);
        }
    }

    private void closeThisTab() {
        owner.closeSession(session);
    }

    /**
     * Toggle maximize on the owning Claude Terminal TopComponent --
     * same effect as pressing Shift+Esc in NetBeans. We don't depend on
     * any non-API maximize method; instead we look up the standard
     * MaximizeWindowAction via {@link org.openide.awt.Actions#forID}
     * and fire it once the TC is active.
     */
    private void toggleMaximize() {
        owner.requestActive();
        javax.swing.Action max = org.openide.awt.Actions.forID(
                "Window", "org.netbeans.core.windows.actions.MaximizeWindowAction");
        if (max != null) {
            max.actionPerformed(new java.awt.event.ActionEvent(
                    owner, java.awt.event.ActionEvent.ACTION_PERFORMED, ""));
        }
    }

    /**
     * Paint a soft red rounded square behind the "x" glyph and flip its
     * foreground to white whenever the JButton's model reports rollover
     * (or pressed). Matches the editor-tab close button style.
     */
    private static void installCloseButtonHoverPaint(JButton button) {
        java.awt.Color defaultFg = button.getForeground();
        java.awt.Color hoverBg = new java.awt.Color(0xE8, 0x1C, 0x2A);
        java.awt.Color pressedBg = new java.awt.Color(0xB7, 0x14, 0x20);
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI() {
            @Override
            public void paint(java.awt.Graphics g, javax.swing.JComponent c) {
                JButton b = (JButton) c;
                javax.swing.ButtonModel m = b.getModel();
                if (m.isRollover() || m.isPressed()) {
                    java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
                    try {
                        g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                                java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                        g2.setColor(m.isPressed() ? pressedBg : hoverBg);
                        int arc = Math.min(b.getWidth(), b.getHeight()) / 2;
                        g2.fillRoundRect(0, 0, b.getWidth(), b.getHeight(), arc, arc);
                    } finally {
                        g2.dispose();
                    }
                    b.setForeground(java.awt.Color.WHITE);
                } else {
                    b.setForeground(defaultFg);
                }
                super.paint(g, c);
            }
        });
    }

    /** Cuts the label to {@code max} characters, ending it with an ellipsis. */
    static String shorten(String label, int max) {
        if (label.length() <= max) {
            return label;
        }
        return label.substring(0, max - 1).stripTrailing() + "\u2026";
    }

    private String tabTooltip(String label) {
        File cwd = session.getCwd();
        StringBuilder html = new StringBuilder("<html><b>").append(escape(label)).append("</b>");
        String project = TerminalTargets.projectDisplayName(cwd);
        if (project != null) {
            appendRow(html, "TT_TabProject", project);
        }
        appendRow(html, "TT_TabFolder", cwd.getPath());
        GitSummary git = gitStatus;
        if (git != null) {
            appendRow(html, "TT_TabGit", git.summary());
        }
        if (session.getMode() == ClaudeTerminalSession.Mode.CLAUDE) {
            String id = session.sessionIdForRestore();
            if (id != null) {
                appendRow(html, "TT_TabSession", id);
            }
        }
        appendRow(html, "TT_TabStatus", statusTooltip(session.getActivityState()));
        return html.append("</html>").toString();
    }

    /** Rows of the tab tooltip: the same facts as {@link #tabTooltip}, with icons. */
    private JComponent tooltipContent(String label) {
        File cwd = session.getCwd();
        Project project = TerminalTargets.owningProject(cwd);
        JPanel rows = new JPanel(new GridBagLayout());
        rows.setOpaque(false);
        JLabel title = tipLabel(label, project != null ? ProjectUtils.getInformation(project).getIcon() : null);
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = 0;
        c.gridwidth = 2;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(0, 0, 4, 0);
        rows.add(title, c);
        if (project != null) {
            addRow(rows, "TT_TabProject", tipLabel(ProjectUtils.getInformation(project).getDisplayName(), null));
        }
        addRow(rows, "TT_TabFolder", tipLabel(cwd.getPath(), icon(FOLDER_ICON)));
        GitSummary git = gitStatus;
        if (git != null) {
            addRow(rows, "TT_TabGit", gitComponent(git));
        }
        if (session.getMode() == ClaudeTerminalSession.Mode.CLAUDE) {
            String id = session.sessionIdForRestore();
            if (id != null) {
                addRow(rows, "TT_TabSession", tipLabel(id, null));
            }
        }
        addRow(rows, "TT_TabStatus",
                tipLabel(statusTooltip(session.getActivityState()), new StatusDotIcon(session)));
        return rows;
    }

    private static JComponent gitComponent(GitSummary git) {
        JPanel parts = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        parts.setOpaque(false);
        String branch = git.branch() != null && !GitBranch.NO_BRANCH.equals(git.branch())
                ? git.branch() : "detached HEAD";
        parts.add(tipLabel(branch, icon(GIT_ICONS + "branch.png")));
        if (git.ahead() > 0) {
            parts.add(tipLabel(NbBundle.getMessage(ClosableTabHeader.class, "TT_GitAhead", git.ahead()),
                    icon(GIT_ICONS + "push.png")));
        }
        if (git.behind() > 0) {
            parts.add(tipLabel(NbBundle.getMessage(ClosableTabHeader.class, "TT_GitBehind", git.behind()),
                    icon(GIT_ICONS + "pull.png")));
        }
        if (git.conflicted() > 0) {
            parts.add(tipLabel(NbBundle.getMessage(ClosableTabHeader.class, "TT_GitConflicted", git.conflicted()),
                    icon(GIT_ICONS + "conflicts-badge.png")));
        }
        if (git.changed() > 0) {
            parts.add(tipLabel(NbBundle.getMessage(ClosableTabHeader.class, "TT_GitChanged", git.changed()),
                    icon(GIT_ICONS + "modified-badge.png")));
        }
        if (git.untracked() > 0) {
            parts.add(tipLabel(NbBundle.getMessage(ClosableTabHeader.class, "TT_GitUntracked", git.untracked()),
                    icon(GIT_ICONS + "add.png")));
        }
        if (git.changed() == 0 && git.untracked() == 0 && git.conflicted() == 0) {
            parts.add(tipLabel(NbBundle.getMessage(ClosableTabHeader.class, "TT_GitClean"), null));
        }
        return parts;
    }

    private static void addRow(JPanel rows, String key, JComponent value) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = (rows.getComponentCount() + 1) / 2;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(1, 0, 1, 8);
        rows.add(tipLabel(NbBundle.getMessage(ClosableTabHeader.class, key), null), c);
        c.gridx = 1;
        c.insets = new Insets(1, 0, 1, 0);
        rows.add(value, c);
    }

    private static JLabel tipLabel(String text, Icon icon) {
        JLabel l = new JLabel(text, icon, SwingConstants.LEFT);
        l.setForeground(UIManager.getColor("ToolTip.foreground"));
        Font font = UIManager.getFont("ToolTip.font");
        if (font != null) {
            l.setFont(font);
        }
        return l;
    }

    private static Icon icon(String resource) {
        return ImageUtilities.loadImageIcon(resource, false);
    }

    private void refreshGitStatus() {
        long now = System.currentTimeMillis();
        if (now - gitQueriedAt < GIT_REFRESH_MILLIS) {
            return;
        }
        gitQueriedAt = now;
        File cwd = session.getCwd();
        GIT_RP.post(() -> gitStatus = GitSummary.query(cwd));
    }

    private static void appendRow(StringBuilder html, String key, String value) {
        html.append("<br>").append(escape(NbBundle.getMessage(ClosableTabHeader.class, key)))
                .append(' ').append(escape(value));
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String statusTooltip(ClaudeTerminalSession.ActivityState state) {
        switch (state) {
            case BUSY:
                return "Working...";
            case DEAD:
                return "Process exited";
            case IDLE:
            default:
                return "Idle - waiting for input";
        }
    }
}
