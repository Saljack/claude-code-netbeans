package org.openbeans.claude.netbeans.terminal;

import java.awt.FlowLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import org.openide.util.NbBundle;

final class ClosableTabHeader extends JPanel {

    private final ClaudeTerminalTopComponent owner;
    private final JTabbedPane tabs;
    private final ClaudeTerminalSession session;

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

        JLabel labelComp = new JLabel(label);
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
