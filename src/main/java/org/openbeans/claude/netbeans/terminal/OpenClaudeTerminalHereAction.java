package org.openbeans.claude.netbeans.terminal;

import java.awt.event.ActionEvent;
import java.util.Collections;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.Action;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionReferences;
import org.openide.awt.ActionRegistration;
import org.openide.awt.StatusDisplayer;
import org.openide.util.ContextAwareAction;
import org.openide.util.Lookup;
import org.openide.util.NbBundle;
import org.openide.util.Utilities;

/**
 * Opens a Claude session (not a plain shell) at the selected folder.
 * Mirrors {@link OpenTerminalHereAction} but with
 * {@link ClaudeTerminalSession.Mode#CLAUDE}, and registers in the same
 * context menus -- Projects, Files/Loaders folder, and Favorites -- plus
 * a global Ctrl+Alt+Shift+K shortcut.
 */
@ActionID(category = "Project", id = "org.openbeans.claude.netbeans.terminal.OpenClaudeTerminalHere")
@ActionRegistration(displayName = "#CTL_OpenInClaudeCode", lazy = false)
@ActionReferences({
    @ActionReference(path = "Projects/Actions", position = 1750),
    @ActionReference(path = "Loaders/folder/any/Actions", position = 1750),
    @ActionReference(path = "Favorites/Actions", position = 1750),
    @ActionReference(path = "Shortcuts", name = "DAS-K")
})
public final class OpenClaudeTerminalHereAction extends AbstractAction implements ContextAwareAction {

    private final Lookup context;

    public OpenClaudeTerminalHereAction() {
        this(Utilities.actionsGlobalContext());
    }

    private OpenClaudeTerminalHereAction(Lookup context) {
        super(NbBundle.getMessage(OpenClaudeTerminalHereAction.class, "CTL_OpenInClaudeCode"));
        this.context = context;
        // The default instance backs the keyboard shortcut and stays enabled;
        // it resolves its target from the global context at invocation time.
        setEnabled(context == Utilities.actionsGlobalContext()
                || !TerminalTargets.resolve(context).isEmpty());
    }

    @Override
    public Action createContextAwareInstance(Lookup actionContext) {
        return new OpenClaudeTerminalHereAction(actionContext);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        for (TerminalTargets.Target target : resolveTargets()) {
            ClaudeTerminalTopComponent tc = ClaudeTerminalTopComponent.findInstance();
            if (tc == null) {
                return;
            }
            boolean wasOpened = tc.isOpened();
            tc.openSession(target.cwd, target.label, ClaudeTerminalSession.Mode.CLAUDE);
            if (!wasOpened) {
                tc.open();
            }
            tc.requestActive();
        }
    }

    /**
     * A folder node (Projects, Files, Favorites) wins. Otherwise -- a file
     * node, or the shortcut pressed with editor focus -- use the project
     * owning that file, falling back to its parent directory.
     */
    private List<TerminalTargets.Target> resolveTargets() {
        List<TerminalTargets.Target> folders = TerminalTargets.resolveFolders(context);
        if (!folders.isEmpty()) {
            return folders;
        }
        TerminalTargets.Target owner = TerminalTargets.projectOfActiveFile(context);
        if (owner != null) {
            return Collections.singletonList(owner);
        }
        List<TerminalTargets.Target> parents = TerminalTargets.resolve(context);
        if (parents.isEmpty()) {
            StatusDisplayer.getDefault().setStatusText(
                    NbBundle.getMessage(OpenClaudeTerminalHereAction.class, "MSG_NoProjectForClaude"));
        }
        return parents;
    }
}
