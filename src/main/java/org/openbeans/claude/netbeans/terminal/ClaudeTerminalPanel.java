package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.DefaultTerminalCopyPasteHandler;
import com.jediterm.terminal.TerminalCopyPasteHandler;
import com.jediterm.terminal.TextStyle;
import com.jediterm.terminal.emulator.mouse.MouseMode;
import com.jediterm.terminal.model.SelectionUtil;
import com.jediterm.terminal.model.StyleState;
import com.jediterm.terminal.model.TerminalLine;
import com.jediterm.terminal.model.TerminalTextBuffer;
import com.jediterm.terminal.model.hyperlinks.HyperlinkFilter;
import com.jediterm.terminal.model.hyperlinks.LinkResult;
import com.jediterm.terminal.model.hyperlinks.LinkResultItem;
import com.jediterm.terminal.ui.TerminalAction;
import com.jediterm.terminal.ui.TerminalActionProvider;
import com.jediterm.terminal.ui.TerminalPanel;
import com.jediterm.terminal.ui.hyperlinks.LinkInfoEx;
import com.jediterm.terminal.ui.settings.SettingsProvider;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import javax.swing.Action;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.Keymap;
import org.openide.util.ContextAwareAction;
import org.openide.util.Lookup;
import org.openide.util.Utilities;

/**
 * TerminalPanel with a per-glyph font fallback. JediTerm asks
 * {@code getFontToDisplay(char[], start, end, style)} for the font to use on
 * a given run of characters; the default implementation always returns the
 * primary font, so any glyph that the primary can't render (e.g. an emoji
 * in "Hack Nerd Font") shows up as a tofu box. This override checks the
 * run against the primary font and falls back to the user-configured
 * fallback font (defaults to Symbola) when needed.
 */
public class ClaudeTerminalPanel extends TerminalPanel {

    private static final Logger LOGGER = Logger.getLogger(ClaudeTerminalPanel.class.getName());

    private static final Pattern TRAILING_WHITESPACE = Pattern.compile("[ \\t]+$", Pattern.MULTILINE);

    /**
     * Cache of derived fallback fonts keyed by "family|style|size", so we
     * don't allocate a new Font on every paint call.
     */
    private final ConcurrentMap<String, Font> fallbackCache = new ConcurrentHashMap<>();

    /**
     * Reflective handle on JediTerm's private {@code myCursorType} field.
     * The base class consults it inside its private
     * {@code isFollowLinkEvent} -- when the field equals
     * {@link Cursor#HAND_CURSOR} AND it's a left button event, JediTerm
     * navigates the hyperlink. Zeroing it during plain left-clicks gates
     * navigation behind Ctrl/Meta without disturbing other mouse logic.
     */
    private final Field myCursorTypeField;

    /**
     * The keystroke most recently handed to the IDE, so the KEY_TYPED and
     * KEY_RELEASED events that follow it get swallowed too -- otherwise
     * Ctrl+O would still send 0x0F down the PTY.
     */
    private KeyStroke handedToIde;

    /**
     * Reflective handle on JediTerm's private {@code panelToCharCoords},
     * used to find the buffer cell under a right-click.
     */
    private final Method panelToCharCoordsMethod;

    /**
     * Filters re-run on the right-clicked line. In the CLI's fullscreen
     * TUI JediTerm never attaches the filters' links to the cells, so its
     * popup would not offer the link actions otherwise.
     */
    private final List<HyperlinkFilter> linkFilters = new CopyOnWriteArrayList<>();

    private MouseEvent lastRightClick;

    private volatile boolean mouseReporting;

    private volatile boolean leftDragToApp;

    /** Cell where a left drag handed to the CLI started; null when none. */
    private com.jediterm.core.compatibility.Point cliDragStart;
    private boolean cliDragMoved;

    /** Text of the link under the last popup, or null. */
    private volatile String popupLinkText;

    private final SettingsProvider settings;

    public ClaudeTerminalPanel(SettingsProvider settings, TerminalTextBuffer buffer, StyleState state) {
        super(settings, buffer, state);
        this.settings = settings;
        Method m;
        try {
            m = TerminalPanel.class.getDeclaredMethod("panelToCharCoords", java.awt.Point.class);
            m.setAccessible(true);
        } catch (NoSuchMethodException | SecurityException ex) {
            LOGGER.log(Level.WARNING,
                    "JediTerm panelToCharCoords not accessible; "
                    + "link actions may be missing from the popup menu",
                    ex);
            m = null;
        }
        this.panelToCharCoordsMethod = m;
        Field f;
        try {
            f = TerminalPanel.class.getDeclaredField("myCursorType");
            f.setAccessible(true);
        } catch (NoSuchFieldException | SecurityException ex) {
            LOGGER.log(Level.WARNING,
                    "JediTerm myCursorType field not accessible; "
                    + "Ctrl-click-only hyperlink behaviour will fall back to default",
                    ex);
            f = null;
        }
        this.myCursorTypeField = f;
    }

    @Override
    protected Font getFontToDisplay(char[] text, int start, int end, TextStyle style) {
        Font primary = super.getFontToDisplay(text, start, end, style);
        if (primary == null) {
            return null;
        }
        for (int i = start; i < end; i++) {
            if (!primary.canDisplay(text[i])) {
                Font fallback = resolveFallback(primary);
                if (fallback != null) {
                    return fallback;
                }
                break;
            }
        }
        return primary;
    }

    /**
     * JediTerm's TerminalPanel consumes every key event and never calls
     * super, so Swing's key-binding chain -- where NetBeans' global
     * shortcuts live -- never runs and no IDE shortcut works while the
     * terminal has focus. Keystrokes the user listed in Options are
     * looked up in the global NetBeans keymap and invoked here instead
     * of being written to the PTY. Anything else falls through to
     * JediTerm unchanged.
     */
    @Override
    public void processKeyEvent(KeyEvent e) {
        if (handOffToIde(e)) {
            e.consume();
            return;
        }
        super.processKeyEvent(e);
    }

    private boolean handOffToIde(KeyEvent e) {
        switch (e.getID()) {
            case KeyEvent.KEY_PRESSED -> {
                KeyStroke ks = KeyStroke.getKeyStrokeForEvent(e);
                if (!ClaudeTerminalSettings.getIdeKeyStrokes().contains(ks)) {
                    // A fresh press means any pending hand-off is over, even
                    // if its KEY_RELEASED never arrived (the IDE action took
                    // focus away). Without this the stale keystroke would
                    // swallow every KEY_TYPED from here on.
                    handedToIde = null;
                    return false;
                }
                Action action = ideActionFor(ks);
                if (action == null) {
                    // Listed, but the IDE has nothing bound to it -- let
                    // the terminal have the key rather than eating it.
                    handedToIde = null;
                    return false;
                }
                handedToIde = ks;
                // Off the key-dispatch stack: these actions routinely open
                // modal dialogs (Go to Type) and move focus.
                SwingUtilities.invokeLater(() -> action.actionPerformed(
                        new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "")));
                return true;
            }
            case KeyEvent.KEY_TYPED -> {
                return handedToIde != null;
            }
            case KeyEvent.KEY_RELEASED -> {
                if (handedToIde != null && handedToIde.getKeyCode() == e.getKeyCode()) {
                    handedToIde = null;
                    return true;
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * Resolves the NetBeans action bound to a keystroke. NetBeans
     * publishes its global keymap in the default lookup, which is the
     * documented way to ask "what is this shortcut bound to?".
     */
    private static Action ideActionFor(KeyStroke ks) {
        Keymap keymap = Lookup.getDefault().lookup(Keymap.class);
        if (keymap == null) {
            return null;
        }
        Action action = keymap.getAction(ks);
        if (action instanceof ContextAwareAction) {
            action = ((ContextAwareAction) action).createContextAwareInstance(
                    Utilities.actionsGlobalContext());
        }
        return (action != null && action.isEnabled()) ? action : null;
    }

    /**
     * The IDE action a hand-off triggers usually moves focus (a modal
     * dialog, another window), so the matching KEY_RELEASED is delivered
     * elsewhere and never clears {@link #handedToIde}. Drop it when focus
     * leaves the terminal.
     */
    @Override
    protected void processFocusEvent(FocusEvent e) {
        if (e.getID() == FocusEvent.FOCUS_LOST) {
            handedToIde = null;
        }
        super.processFocusEvent(e);
    }

    void addLinkFilter(HyperlinkFilter filter) {
        linkFilters.add(filter);
    }

    /**
     * JediTerm passes {@code this} when it found no {@link LinkInfoEx}
     * under the click; in that case add the actions of a link our filters
     * find on the clicked line (JediTerm lists them after the defaults).
     */
    @Override
    protected JPopupMenu createPopupMenu(TerminalActionProvider provider) {
        MouseEvent click = lastRightClick;
        LinkHit hit = click == null ? null : linkAt(click);
        popupLinkText = hit == null ? null : hit.text();
        if (provider == this && hit != null) {
            LinkInfoEx.PopupMenuGroupProvider group =
                    LinkInfoEx.getPopupMenuGroupProvider(hit.item().getLinkInfo());
            if (group != null) {
                provider = new LinkActionProvider(group.getPopupMenuGroup(click), this);
            }
        }
        return super.createPopupMenu(provider);
    }

    /**
     * Makes the popup's Copy enabled on a right-clicked link even without
     * a selection -- it then copies the link text. Keyboard invocations
     * keep JediTerm's behaviour.
     */
    @Override
    public List<TerminalAction> getActions() {
        String copyName = settings.getCopyActionPresentation().getName();
        List<TerminalAction> actions = new ArrayList<>(super.getActions());
        for (int i = 0; i < actions.size(); i++) {
            TerminalAction action = actions.get(i);
            if (copyName.equals(action.getName())) {
                actions.set(i, new CopyOrLinkAction(action));
            }
        }
        return actions;
    }

    /**
     * The CLI pads its rows with spaces, so copied text would end every
     * line with them. Called from the super constructor: must not touch
     * instance fields.
     */
    @Override
    protected TerminalCopyPasteHandler createCopyPasteHandler() {
        return new TrimmingCopyPasteHandler(new DefaultTerminalCopyPasteHandler());
    }

    static String stripTrailingWhitespace(String text) {
        return TRAILING_WHITESPACE.matcher(text).replaceAll("");
    }

    private static final class TrimmingCopyPasteHandler implements TerminalCopyPasteHandler {

        private final TerminalCopyPasteHandler delegate;

        TrimmingCopyPasteHandler(TerminalCopyPasteHandler delegate) {
            this.delegate = delegate;
        }

        @Override
        public void setContents(String text, boolean useSystemSelectionClipboardIfAvailable) {
            delegate.setContents(stripTrailingWhitespace(text), useSystemSelectionClipboardIfAvailable);
        }

        @Override
        public String getContents(boolean useSystemSelectionClipboardIfAvailable) {
            return delegate.getContents(useSystemSelectionClipboardIfAvailable);
        }
    }

    private final class CopyOrLinkAction extends TerminalAction {

        private final TerminalAction copy;

        CopyOrLinkAction(TerminalAction copy) {
            super(copy.getPresentation(), copy::actionPerformed);
            this.copy = copy;
            withMnemonicKey(copy.getMnemonicKeyCode());
        }

        @Override
        public boolean isEnabled(KeyEvent e) {
            return copy.isEnabled(e) || (e == null && popupLinkText != null);
        }

        @Override
        public boolean actionPerformed(KeyEvent e) {
            String link = popupLinkText;
            if (e == null && getSelection() == null && link != null) {
                try {
                    Toolkit.getDefaultToolkit().getSystemClipboard()
                            .setContents(new StringSelection(link), null);
                } catch (Exception ex) {
                    LOGGER.log(Level.FINE, "Clipboard copy failed", ex);
                }
                return true;
            }
            return copy.actionPerformed(e);
        }
    }

    private record LinkHit(LinkResultItem item, String text) {
    }

    private LinkHit linkAt(MouseEvent click) {
        if (panelToCharCoordsMethod == null || linkFilters.isEmpty()) {
            return null;
        }
        String text;
        TerminalLine line;
        int column;
        TerminalTextBuffer buffer = getTerminalTextBuffer();
        try {
            com.jediterm.core.compatibility.Point cell =
                    (com.jediterm.core.compatibility.Point) panelToCharCoordsMethod.invoke(this, click.getPoint());
            column = cell.x;
            buffer.lock();
            try {
                line = buffer.getLine(cell.y).copy();
                text = line.getText();
            } finally {
                buffer.unlock();
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Could not resolve line under right-click", ex);
            return null;
        }
        for (HyperlinkFilter filter : linkFilters) {
            LinkResult result = filter instanceof JavaElementHyperlinkFilter javaFilter
                    ? javaFilter.apply(text, (row, start, end) -> CodeColor.isCode(line, start, end))
                    : filter.apply(text);
            if (result == null) {
                continue;
            }
            for (LinkResultItem item : result.getItems()) {
                if (column >= item.getStartOffset() && column < item.getEndOffset()) {
                    return new LinkHit(item, text.substring(item.getStartOffset(), item.getEndOffset()));
                }
            }
        }
        return null;
    }

    private static final class LinkActionProvider implements TerminalActionProvider {

        private final List<TerminalAction> actions;
        private TerminalActionProvider next;

        LinkActionProvider(List<TerminalAction> actions, TerminalActionProvider next) {
            this.actions = actions;
            this.next = next;
        }

        @Override
        public List<TerminalAction> getActions() {
            return actions;
        }

        @Override
        public TerminalActionProvider getNextProvider() {
            return next;
        }

        @Override
        public void setNextProvider(TerminalActionProvider provider) {
            this.next = provider;
        }
    }

    @Override
    public void terminalMouseModeSet(MouseMode mode) {
        mouseReporting = mode != MouseMode.MOUSE_REPORTING_NONE;
        super.terminalMouseModeSet(mode);
    }

    /**
     * forceActionOnMouseReporting() makes every mouse action local as well
     * as remote. For the middle button that would mean a double paste in
     * apps that paste on it themselves, so in shell tabs the middle button
     * goes to the app while it reports the mouse. The Claude CLI does not
     * paste on a middle click, so in Claude tabs JediTerm pastes the primary
     * selection (which the CLI fills when it copies) and the click is not
     * forwarded. Shift+middle-click always pastes locally only.
     * <p>
     * In Claude tabs plain left drags go to the CLI only: it keeps its own
     * selection across pages and copies it on release, while a parallel
     * JediTerm selection is limited to one page and Copy would overwrite
     * the CLI's clipboard with it. Shift+drag still selects locally,
     * Ctrl+click still follows links, the right button still opens the popup.
     */
    @Override
    public boolean isLocalMouseAction(MouseEvent e) {
        if (mouseReporting && isAppOnlyMouseAction(e, leftDragToApp)) {
            return false;
        }
        return super.isLocalMouseAction(e);
    }

    @Override
    public boolean isRemoteMouseAction(MouseEvent e) {
        if (isLocalOnlyMouseAction(e, leftDragToApp)) {
            return false;
        }
        return super.isRemoteMouseAction(e);
    }

    /** Set for Claude tabs, whose CLI copies its own selections. */
    public void setLeftDragToApp(boolean leftDragToApp) {
        this.leftDragToApp = leftDragToApp;
    }

    static boolean isAppOnlyMouseAction(MouseEvent e, boolean leftDragToApp) {
        if (e.isShiftDown()) {
            return false;
        }
        if (SwingUtilities.isMiddleMouseButton(e)) {
            return !leftDragToApp;
        }
        return leftDragToApp
                && SwingUtilities.isLeftMouseButton(e) && !e.isControlDown() && !e.isMetaDown();
    }

    /** Middle-click paste in Claude tabs is done by JediTerm alone. */
    static boolean isLocalOnlyMouseAction(MouseEvent e, boolean claudeTab) {
        return claudeTab && SwingUtilities.isMiddleMouseButton(e);
    }

    /**
     * The CLI draws its own selection and copies it only on Ctrl+C. To keep
     * the Linux convention (selection -> primary, Ctrl+C -> clipboard), a
     * left drag handed to the CLI puts the dragged screen text into the
     * primary selection only. Only the visible screen is read, so a drag
     * that scrolls the CLI is cut at the page edge.
     */
    private void trackCliSelection(MouseEvent e) {
        if (!leftDragToApp || !mouseReporting || !isAppOnlyMouseAction(e, true)) {
            if (e.getID() == MouseEvent.MOUSE_PRESSED) {
                cliDragStart = null;
            }
            return;
        }
        switch (e.getID()) {
            case MouseEvent.MOUSE_PRESSED -> {
                cliDragStart = cellAt(e);
                cliDragMoved = false;
            }
            case MouseEvent.MOUSE_DRAGGED -> cliDragMoved = cliDragStart != null;
            case MouseEvent.MOUSE_RELEASED -> {
                com.jediterm.core.compatibility.Point start = cliDragStart;
                cliDragStart = null;
                if (start != null && cliDragMoved) {
                    com.jediterm.core.compatibility.Point end = cellAt(e);
                    if (end != null) {
                        setPrimarySelection(start, end);
                    }
                }
            }
            default -> {
            }
        }
    }

    private com.jediterm.core.compatibility.Point cellAt(MouseEvent e) {
        if (panelToCharCoordsMethod == null) {
            return null;
        }
        try {
            return (com.jediterm.core.compatibility.Point) panelToCharCoordsMethod.invoke(this, e.getPoint());
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Could not resolve cell under mouse", ex);
            return null;
        }
    }

    private void setPrimarySelection(com.jediterm.core.compatibility.Point a,
            com.jediterm.core.compatibility.Point b) {

        com.jediterm.core.compatibility.Point[] ordered = ordered(a, b);
        if (ordered[0].equals(ordered[1])) {
            return;
        }
        String text;
        TerminalTextBuffer buffer = getTerminalTextBuffer();
        buffer.lock();
        try {
            text = SelectionUtil.getSelectionText(ordered[0], inclusiveEnd(ordered[1]), buffer);
        } finally {
            buffer.unlock();
        }
        text = stripTrailingWhitespace(text);
        Clipboard selection = Toolkit.getDefaultToolkit().getSystemSelection();
        if (selection != null && !text.isEmpty()) {
            selection.setContents(new StringSelection(text), null);
        }
    }

    /** The CLI highlights the end cell too; SelectionUtil stops before it. */
    static com.jediterm.core.compatibility.Point inclusiveEnd(com.jediterm.core.compatibility.Point end) {
        return new com.jediterm.core.compatibility.Point(end.x + 1, end.y);
    }

    /** Start and end of a drag in reading order. */
    static com.jediterm.core.compatibility.Point[] ordered(com.jediterm.core.compatibility.Point a,
            com.jediterm.core.compatibility.Point b) {

        boolean aFirst = a.y < b.y || (a.y == b.y && a.x <= b.x);
        return aFirst
                ? new com.jediterm.core.compatibility.Point[]{a, b}
                : new com.jediterm.core.compatibility.Point[]{b, a};
    }

    @Override
    protected void processMouseMotionEvent(MouseEvent e) {
        trackCliSelection(e);
        super.processMouseMotionEvent(e);
    }

    @Override
    protected void processMouseEvent(MouseEvent e) {
        trackCliSelection(e);
        if (SwingUtilities.isRightMouseButton(e)) {
            lastRightClick = e;
        }
        // Mimic VS Code: paths in the terminal are visibly clickable, but a
        // plain left-click should not navigate -- only Ctrl+click (or
        // Cmd+click on macOS) does. JediTerm's private isFollowLinkEvent
        // triggers on any left button release when myCursorType is HAND,
        // so we temporarily reset that field for the duration of super's
        // dispatch when the user didn't hold the modifier.
        boolean suppressFollow = SwingUtilities.isLeftMouseButton(e)
                && !e.isControlDown() && !e.isMetaDown()
                && myCursorTypeField != null;
        if (!suppressFollow) {
            super.processMouseEvent(e);
            return;
        }
        try {
            int original = myCursorTypeField.getInt(this);
            if (original != Cursor.HAND_CURSOR) {
                // Not hovering a link anyway -- nothing to suppress.
                super.processMouseEvent(e);
                return;
            }
            myCursorTypeField.setInt(this, Cursor.DEFAULT_CURSOR);
            try {
                super.processMouseEvent(e);
            } finally {
                myCursorTypeField.setInt(this, original);
            }
        } catch (IllegalAccessException ex) {
            LOGGER.log(Level.FINE, "Reflection access to myCursorType failed", ex);
            super.processMouseEvent(e);
        }
    }

    private Font resolveFallback(Font primary) {
        String family = ClaudeTerminalSettings.getFallbackFontFamily();
        if (family == null || family.isEmpty()) {
            return null;
        }
        String key = family + '|' + primary.getStyle() + '|' + primary.getSize();
        Font cached = fallbackCache.get(key);
        if (cached != null) {
            return cached;
        }
        Font fallback = new Font(family, primary.getStyle(), primary.getSize());
        // Java returns the "Dialog" family when it can't find the requested
        // one. Without this guard we'd substitute Dialog for missing glyphs
        // and still render tofu.
        if (fallback.getFamily().equalsIgnoreCase(Font.DIALOG)
                && !Font.DIALOG.equalsIgnoreCase(family)) {
            return null;
        }
        fallbackCache.put(key, fallback);
        return fallback;
    }
}
