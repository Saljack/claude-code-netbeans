package org.openbeans.claude.netbeans.terminal;

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionRegistration;

@ActionID(category = "Tools", id = "org.openbeans.claude.netbeans.terminal.OpenClaudeTerminal")
@ActionRegistration(displayName = "#CTL_OpenClaudeTerminal")
@ActionReference(path = "Menu/Tools", position = 1250)
public final class OpenClaudeTerminalAction implements ActionListener {

    @Override
    public void actionPerformed(ActionEvent e) {
        ClaudeTerminalTopComponent tc = ClaudeTerminalTopComponent.findInstance();
        if (tc == null) {
            return;
        }
        boolean wasOpened = tc.isOpened();
        if (!wasOpened) {
            tc.open();
        } else {
            tc.openSession(ClaudeProcessLauncher.resolveCwd(), null, ClaudeTerminalSession.Mode.CLAUDE);
        }
        tc.requestActive();
    }
}
