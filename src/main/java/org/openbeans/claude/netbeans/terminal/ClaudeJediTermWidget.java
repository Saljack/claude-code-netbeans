package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.model.StyleState;
import com.jediterm.terminal.model.TerminalTextBuffer;
import com.jediterm.terminal.model.hyperlinks.HyperlinkFilter;
import com.jediterm.terminal.ui.JediTermWidget;
import com.jediterm.terminal.ui.TerminalPanel;
import com.jediterm.terminal.ui.settings.SettingsProvider;

/**
 * JediTermWidget that uses {@link ClaudeTerminalPanel} so we get per-glyph
 * font fallback for characters the primary font can't render.
 */
public class ClaudeJediTermWidget extends JediTermWidget {

    public ClaudeJediTermWidget(int columns, int lines, SettingsProvider settingsProvider) {
        super(columns, lines, settingsProvider);
    }

    @Override
    protected TerminalPanel createTerminalPanel(SettingsProvider settings, StyleState state, TerminalTextBuffer buffer) {
        return new ClaudeTerminalPanel(settings, buffer, state);
    }

    @Override
    public void addHyperlinkFilter(HyperlinkFilter filter) {
        super.addHyperlinkFilter(filter);
        if (getTerminalPanel() instanceof ClaudeTerminalPanel panel) {
            panel.addLinkFilter(filter);
        }
    }
}
