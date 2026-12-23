package org.openbeans.claude.netbeans.terminal;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;

/**
 * Popup at the mouse pointer to pick one of several targets of a terminal link.
 */
final class LinkChooser {

    private static final int MAX_ITEMS = 25;

    private LinkChooser() {
    }

    /**
     * Opens the first candidate when there is no place to show the popup.
     * Must be called on the EDT.
     */
    static <T> void show(List<T> candidates, Function<T, String> label, Consumer<T> opener) {
        Component invoker = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        PointerInfo pointer = MouseInfo.getPointerInfo();
        if (invoker == null || !invoker.isShowing() || pointer == null) {
            opener.accept(candidates.get(0));
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        for (T candidate : candidates.subList(0, Math.min(MAX_ITEMS, candidates.size()))) {
            JMenuItem item = new JMenuItem(label.apply(candidate));
            item.addActionListener(e -> opener.accept(candidate));
            menu.add(item);
        }
        if (candidates.size() > MAX_ITEMS) {
            JMenuItem more = new JMenuItem((candidates.size() - MAX_ITEMS) + " more not shown");
            more.setEnabled(false);
            menu.add(more);
        }
        Point location = pointer.getLocation();
        SwingUtilities.convertPointFromScreen(location, invoker);
        menu.show(invoker, location.x, location.y);
    }
}
