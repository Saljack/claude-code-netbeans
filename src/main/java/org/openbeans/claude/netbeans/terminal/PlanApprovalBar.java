package org.openbeans.claude.netbeans.terminal;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.io.File;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.Timer;
import org.openide.loaders.DataObject;
import org.openide.util.ImageUtilities;
import org.openide.util.NbBundle;
import org.openide.windows.TopComponent;

/**
 * Approval buttons under a plan's editor, like the diff view's. They answer
 * the CLI's pending plan approval ({@link PlanApprovals}).
 */
final class PlanApprovalBar {

    private static final String BAR_KEY = "claude.planApprovalBar";
    private static final String OK_ICON = "org/netbeans/modules/javadoc/comments/resources/ok.svg";
    private static final String CANCEL_ICON = "org/netbeans/modules/refactoring/java/resources/cancel.svg";
    private static final int FIND_ATTEMPTS = 20;
    private static final int FIND_DELAY_MS = 100;

    private PlanApprovalBar() {
    }

    /** Adds the bar under the plan's editor once it is open. Call on the EDT. */
    static void show(File plan, String sessionId) {
        show(plan, sessionId, FIND_ATTEMPTS);
    }

    private static void show(File plan, String sessionId, int attempts) {
        if (!PlanApprovals.isPending(sessionId)) {
            return;
        }
        TopComponent tc = MarkdownPreview.findEditor(plan);
        if (tc == null) {
            if (attempts > 1) {
                Timer retry = new Timer(FIND_DELAY_MS, e -> show(plan, sessionId, attempts - 1));
                retry.setRepeats(false);
                retry.start();
            }
            return;
        }
        hide(tc);
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        bar.add(button(tc, sessionId, PlanApprovals.Choice.AUTO, "BTN_PlanAuto", OK_ICON));
        bar.add(button(tc, sessionId, PlanApprovals.Choice.MANUAL, "BTN_PlanManual", OK_ICON));
        bar.add(button(tc, sessionId, PlanApprovals.Choice.KEEP_PLANNING, "BTN_PlanKeepPlanning", CANCEL_ICON));
        JCheckBox closeCheck = new JCheckBox(NbBundle.getMessage(PlanApprovalBar.class, "CHK_PlanCloseAfterAnswer"),
                ClaudeTerminalSettings.isPlanClosedAfterAnswer());
        closeCheck.addActionListener(e -> ClaudeTerminalSettings.setPlanClosedAfterAnswer(closeCheck.isSelected()));
        bar.add(closeCheck);
        tc.putClientProperty(BAR_KEY, bar);
        tc.add(bar, BorderLayout.SOUTH);
        tc.revalidate();
        tc.repaint();
    }

    /** Removes the bar from the plan's editor, if any. Call on the EDT. */
    static void hide(File plan) {
        TopComponent tc = MarkdownPreview.findEditor(plan);
        if (tc != null) {
            hide(tc);
        }
    }

    /** Closes the plan's editor, if open and closing is enabled. Call on the EDT. */
    static void close(File plan) {
        TopComponent tc = MarkdownPreview.findEditor(plan);
        if (tc != null && ClaudeTerminalSettings.isPlanClosedAfterAnswer()) {
            hide(tc);
            tc.close();
        }
    }

    private static void hide(TopComponent tc) {
        Object bar = tc.getClientProperty(BAR_KEY);
        if (bar instanceof JComponent component) {
            tc.remove(component);
            tc.putClientProperty(BAR_KEY, null);
            tc.revalidate();
            tc.repaint();
        }
    }

    private static JButton button(TopComponent tc, String sessionId, PlanApprovals.Choice choice,
            String labelKey, String iconPath) {

        String label = NbBundle.getMessage(PlanApprovalBar.class, labelKey);
        Icon icon = ImageUtilities.loadImageIcon(iconPath, false);
        JButton button = icon != null ? new JButton(label, icon) : new JButton(label);
        button.addActionListener(e -> {
            DataObject plan = tc.getLookup().lookup(DataObject.class);
            boolean discard = false;
            if (plan != null && plan.isModified()) {
                // Claude reads the plan from disk; the editor's own save prompt.
                if (!tc.canClose()) {
                    return;
                }
                discard = plan.isModified();
            }
            hide(tc);
            if (PlanApprovals.answer(sessionId, choice) && ClaudeTerminalSettings.isPlanClosedAfterAnswer()) {
                if (discard) {
                    plan.setModified(false);
                }
                tc.close();
            }
            ClaudeTerminalSession tab = SessionsMenu.running().get(sessionId);
            if (tab != null) {
                ClaudeTerminalTopComponent.selectSession(tab);
            }
        });
        return button;
    }
}
