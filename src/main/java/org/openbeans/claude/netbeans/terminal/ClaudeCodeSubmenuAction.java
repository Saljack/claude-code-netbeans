package org.openbeans.claude.netbeans.terminal;

import java.awt.event.ActionEvent;
import java.io.File;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionReferences;
import org.openide.awt.ActionRegistration;
import org.openide.awt.Actions;
import org.openide.util.ContextAwareAction;
import org.openide.util.Lookup;
import org.openide.util.NbBundle;
import org.openide.util.Utilities;
import org.openide.util.actions.Presenter;

/**
 * "Claude Code" submenu in the project, folder and favorites menus:
 * Open in Claude Code, Reference in Claude Code and Sessions.
 */
@ActionID(category = "Project", id = "org.openbeans.claude.netbeans.terminal.ClaudeCodeSubmenu")
@ActionRegistration(displayName = "#CTL_ClaudeCodeMenu", lazy = false)
@ActionReferences({
    @ActionReference(path = "Projects/Actions", position = 1750),
    @ActionReference(path = "Loaders/folder/any/Actions", position = 1750),
    @ActionReference(path = "Favorites/Actions", position = 1750)
})
public final class ClaudeCodeSubmenuAction extends AbstractAction implements ContextAwareAction, Presenter.Popup {

    private final Lookup context;

    public ClaudeCodeSubmenuAction() {
        this(Utilities.actionsGlobalContext());
    }

    private ClaudeCodeSubmenuAction(Lookup context) {
        super(NbBundle.getMessage(ClaudeCodeSubmenuAction.class, "CTL_ClaudeCodeMenu"));
        this.context = context;
    }

    @Override
    public Action createContextAwareInstance(Lookup actionContext) {
        return new ClaudeCodeSubmenuAction(actionContext);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        // Only shown as a submenu.
    }

    @Override
    public JMenuItem getPopupPresenter() {
        JMenu menu = new JMenu(NbBundle.getMessage(ClaudeCodeSubmenuAction.class, "CTL_ClaudeCodeMenu"));
        menu.add(popupItem(new OpenClaudeTerminalHereAction().createContextAwareInstance(context)));
        File cwd = sessionsFolder(context);
        JMenuItem resume = new JMenuItem(NbBundle.getMessage(ClaudeCodeSubmenuAction.class, "MENU_ResumeLastSession"));
        resume.setEnabled(cwd != null && ClaudeSessions.hasSessions(cwd));
        resume.addActionListener(e -> ClaudeTerminalTopComponent.openClaude(cwd, "--continue"));
        menu.add(resume);
        menu.add(popupItem(new ReferenceInClaudeAction().createContextAwareInstance(context)));
        if (cwd != null) {
            menu.addSeparator();
            menu.add(new SessionsMenu(cwd));
        }
        return menu;
    }

    private static JMenuItem popupItem(Action action) {
        JMenuItem item = new JMenuItem();
        Actions.connect(item, action, true);
        return item;
    }

    private static File sessionsFolder(Lookup context) {
        List<TerminalTargets.Target> folders = TerminalTargets.resolveFolders(context);
        if (!folders.isEmpty()) {
            return folders.get(0).cwd;
        }
        TerminalTargets.Target owner = TerminalTargets.projectOfActiveFile(context);
        return owner != null ? owner.cwd : null;
    }
}
