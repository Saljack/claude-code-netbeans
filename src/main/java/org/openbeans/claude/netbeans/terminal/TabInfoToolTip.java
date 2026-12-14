package org.openbeans.claude.netbeans.terminal;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JToolTip;

/** Tooltip that shows a component (rows with icons) instead of the tip text. */
final class TabInfoToolTip extends JToolTip {

    private final Supplier<JComponent> content;

    TabInfoToolTip(JComponent owner, Supplier<JComponent> content) {
        this.content = content;
        setComponent(owner);
        setLayout(new BorderLayout());
    }

    @Override
    public void setTipText(String tipText) {
        super.setTipText(tipText);
        removeAll();
        add(content.get(), BorderLayout.CENTER);
        revalidate();
    }

    @Override
    public Dimension getPreferredSize() {
        return getLayout().preferredLayoutSize(this);
    }

    @Override
    protected void paintComponent(Graphics g) {
        g.setColor(getBackground());
        g.fillRect(0, 0, getWidth(), getHeight());
    }
}
