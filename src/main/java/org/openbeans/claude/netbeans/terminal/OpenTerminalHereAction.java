package org.openbeans.claude.netbeans.terminal;

import java.awt.event.ActionEvent;
import javax.swing.AbstractAction;
import javax.swing.Action;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionReferences;
import org.openide.awt.ActionRegistration;
import org.openide.util.ContextAwareAction;
import org.openide.util.Lookup;
import org.openide.util.NbBundle;
import org.openide.util.Utilities;

/**
 * Right-click action that opens a Claude terminal at the selected
 * folder. Available in:
 *   - Projects view (on a project node) -- uses the project root.
 *   - Files / Favorites views (on a folder or file node) -- uses the
 *     folder itself, or the file's parent directory.
 */
@ActionID(category = "Project", id = "org.openbeans.claude.netbeans.terminal.OpenTerminalHere")
@ActionRegistration(displayName = "#CTL_OpenTerminalHere", lazy = false)
@ActionReferences({
    @ActionReference(path = "Projects/Actions", position = 1751),
    @ActionReference(path = "Loaders/folder/any/Actions", position = 1751),
    @ActionReference(path = "Favorites/Actions", position = 1751)
})
public final class OpenTerminalHereAction extends AbstractAction implements ContextAwareAction {

    private final Lookup context;

    public OpenTerminalHereAction() {
        this(Utilities.actionsGlobalContext());
    }

    private OpenTerminalHereAction(Lookup context) {
        super(NbBundle.getMessage(OpenTerminalHereAction.class, "CTL_OpenTerminalHere"));
        this.context = context;
        setEnabled(!TerminalTargets.resolve(context).isEmpty());
    }

    @Override
    public Action createContextAwareInstance(Lookup actionContext) {
        return new OpenTerminalHereAction(actionContext);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        for (TerminalTargets.Target target : TerminalTargets.resolve(context)) {
            ClaudeTerminalTopComponent tc = ClaudeTerminalTopComponent.findInstance();
            if (tc == null) {
                return;
            }
            boolean wasOpened = tc.isOpened();
            tc.openSession(target.cwd, target.cwd.getName(), ClaudeTerminalSession.Mode.SHELL);
            if (!wasOpened) {
                tc.open();
            }
            tc.requestActive();
        }
    }
}
