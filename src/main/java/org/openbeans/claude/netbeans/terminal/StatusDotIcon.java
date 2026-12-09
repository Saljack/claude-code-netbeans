package org.openbeans.claude.netbeans.terminal;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.function.Supplier;
import javax.swing.Icon;

/**
 * Small filled circle colored by a terminal session's
 * {@link ClaudeTerminalSession.ActivityState}: green idle, amber busy,
 * gray exited (or not running at all).
 */
final class StatusDotIcon implements Icon {

    private static final int SIZE = 8;
    private static final Color IDLE_COLOR = new Color(0x4c, 0xaf, 0x50);
    private static final Color BUSY_COLOR = new Color(0xff, 0xa7, 0x26);
    private static final Color DEAD_COLOR = new Color(0x9e, 0x9e, 0x9e);

    static final StatusDotIcon NOT_RUNNING = new StatusDotIcon(() -> ClaudeTerminalSession.ActivityState.DEAD);

    private final Supplier<ClaudeTerminalSession.ActivityState> state;

    StatusDotIcon(ClaudeTerminalSession session) {
        this(session::getActivityState);
    }

    StatusDotIcon(Supplier<ClaudeTerminalSession.ActivityState> state) {
        this.state = state;
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Color color = switch (state.get()) {
            case BUSY -> BUSY_COLOR;
            case DEAD -> DEAD_COLOR;
            case IDLE -> IDLE_COLOR;
        };
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.fillOval(x, y, SIZE, SIZE);
        } finally {
            g2.dispose();
        }
    }

    @Override
    public int getIconWidth() {
        return SIZE;
    }

    @Override
    public int getIconHeight() {
        return SIZE;
    }
}
