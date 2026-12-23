package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.TtyConnector;
import com.jediterm.terminal.model.TerminalTextBuffer;
import com.jediterm.terminal.ui.JediTermWidget;
import com.jediterm.terminal.ui.TerminalPanel;
import com.pty4j.PtyProcess;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.openide.util.NbBundle;
import org.openide.util.RequestProcessor;
import org.openide.windows.WindowManager;

public final class ClaudeTerminalSession extends JPanel {

    public enum Mode {
        CLAUDE, SHELL
    }

    /**
     * Coarse activity state surfaced on the tab header as a colored dot.
     * BUSY -- the CLI just produced output, i.e. is doing work.
     * IDLE -- no output for a short while; the CLI is at its prompt
     * waiting for input.
     * DEAD -- the underlying PTY process exited.
     */
    public enum ActivityState {
        IDLE, BUSY, DEAD
    }

    /**
     * Inactivity window before BUSY collapses back to IDLE. Tuned to be
     * short enough that the dot pulses convincingly during streaming
     * output but long enough not to thrash on each character.
     */
    private static final int IDLE_TIMEOUT_MS = 400;

    /** ^W -- readline unix-word-rubout, i.e. delete the word before the cursor. */
    private static final String DELETE_WORD_LEFT = "\u0017";

    /** ESC d -- readline kill-word, i.e. delete the word after the cursor. */
    private static final String DELETE_WORD_RIGHT = "\u001bd";

    private static final Logger LOGGER = Logger.getLogger(ClaudeTerminalSession.class.getName());
    private static final RequestProcessor RP = new RequestProcessor("ClaudeTerminalSession", 4, true);

    private final File cwd;
    private final Mode mode;
    private final String[] claudeArgs;
    private JediTermWidget widget;
    private volatile PtyProcess process;
    private volatile Mode runningMode;
    private volatile String lastSessionId;
    private boolean launchedOnce;
    private KeyEventDispatcher terminalKeyDispatcher;

    private volatile ActivityState activityState = ActivityState.IDLE;
    private final List<Consumer<ActivityState>> stateListeners = new CopyOnWriteArrayList<>();
    private final Timer idleTimer;

    public ClaudeTerminalSession(File cwd) {
        this(cwd, Mode.CLAUDE);
    }

    public ClaudeTerminalSession(File cwd, Mode mode) {
        this(cwd, mode, new String[0]);
    }

    /** {@code claudeArgs} are passed to every claude launch of this tab, e.g. {@code --resume <id>}. */
    public ClaudeTerminalSession(File cwd, Mode mode, String... claudeArgs) {
        super(new BorderLayout());
        this.cwd = cwd;
        this.mode = mode;
        this.claudeArgs = claudeArgs.clone();
        this.idleTimer = new Timer(IDLE_TIMEOUT_MS, e -> setActivityState(ActivityState.IDLE));
        this.idleTimer.setRepeats(false);
    }

    public ActivityState getActivityState() {
        return activityState;
    }

    public void addStateListener(Consumer<ActivityState> listener) {
        stateListeners.add(listener);
    }

    public void removeStateListener(Consumer<ActivityState> listener) {
        stateListeners.remove(listener);
    }

    private void setActivityState(ActivityState next) {
        if (next == activityState) {
            return;
        }
        activityState = next;
        for (Consumer<ActivityState> l : stateListeners) {
            try {
                l.accept(next);
            } catch (RuntimeException ex) {
                LOGGER.log(Level.FINE, "State listener threw", ex);
            }
        }
    }

    /**
     * Invoked on the JediTerm PTY reader thread whenever the CLI emits
     * output. We flip to BUSY and (re)start a one-shot idle timer; if no
     * more output arrives within IDLE_TIMEOUT_MS the timer collapses us
     * back to IDLE.
     */
    private void onTtyActivity() {
        SwingUtilities.invokeLater(() -> {
            if (activityState == ActivityState.DEAD) {
                return;
            }
            setActivityState(ActivityState.BUSY);
            idleTimer.restart();
        });
    }

    public File getCwd() {
        return cwd;
    }

    public Mode getMode() {
        return mode;
    }

    void focusTerminal() {
        if (widget != null) {
            widget.requestFocusInWindow();
        }
    }

    /** Session to resume when the IDE reopens this tab, or null. Reads a file. */
    String sessionIdForRestore() {
        String id = currentSessionId();
        return id != null ? id : lastSessionId;
    }

    /** Whether this tab was opened by Fork Session. */
    public boolean isFork() {
        return Arrays.asList(claudeArgs).contains("--fork-session");
    }

    /** Session title as shown for this tab's session: forks get a suffix. */
    String displayTitle(String title) {
        return isFork() ? ClaudeSessions.forkTitle(title) : title;
    }

    /** Pid of this tab's running claude process, or -1. */
    public long pid() {
        PtyProcess p = process;
        return runningMode == Mode.CLAUDE && p != null && p.isAlive() ? p.pid() : -1L;
    }

    /** Session loaded by this tab's running claude process, or null. Reads a file. */
    public String currentSessionId() {
        long pid = pid();
        if (pid < 0) {
            return null;
        }
        String id = ClaudeSessions.runningSessionId(pid);
        if (id != null) {
            lastSessionId = id;
        }
        return id;
    }

    public void start() {
        startWith(mode);
    }

    private void startWith(Mode launchMode) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> startWith(launchMode));
            return;
        }
        if (widget != null) {
            try {
                widget.close();
            } catch (Exception ignored) {
            }
        }
        removeAll();
        // Re-arm the activity indicator in case we are restarting after
        // the process previously exited.
        setActivityState(ActivityState.IDLE);
        idleTimer.stop();
        widget = new ClaudeJediTermWidget(120, 32, new ClaudeTerminalSettings());
        if (widget.getTerminalPanel() instanceof ClaudeTerminalPanel panel) {
            panel.setLeftDragToApp(launchMode == Mode.CLAUDE);
        }
        // Detect file paths printed in the terminal and turn them into
        // Ctrl+clickable links that open in the NetBeans editor.
        // Pass cwd so relative paths (the common case in CLI output) get
        // resolved against the session's working directory.
        widget.addHyperlinkFilter(new FilePathHyperlinkFilter(cwd));
        // Bare names like Foo.java:12, searched for on click.
        widget.addHyperlinkFilter(new FileNameHyperlinkFilter(cwd));
        // http/https URLs go to the system browser via NetBeans'
        // URLDisplayer.
        widget.addHyperlinkFilter(new HttpLinkHyperlinkFilter());
        if (launchMode == Mode.CLAUDE) {
            TerminalTextBuffer buffer = widget.getTerminalTextBuffer();
            widget.addHyperlinkFilter(new JavaElementHyperlinkFilter(
                    (row, start, end) -> CodeColor.isCodeOnScreen(buffer, row, start, end),
                    new JavaElementNavigator(cwd)::open));
        }
        add(widget, BorderLayout.CENTER);
        revalidate();
        repaint();
        final JediTermWidget bound = widget;
        final String[] args = claudeLaunchArgs(launchMode);
        RP.post(() -> {
            try {
                Runnable activity = this::onTtyActivity;
                ClaudeProcessLauncher.Launched launched = launchMode == Mode.SHELL
                        ? ClaudeProcessLauncher.launchShell(cwd, activity)
                        : ClaudeProcessLauncher.launch(cwd, activity, args);
                this.process = launched.process;
                this.runningMode = launchMode;
                SwingUtilities.invokeLater(() -> {
                    bound.setTtyConnector(launched.connector);
                    bound.start();
                    bound.requestFocusInWindow();
                    // Restored tabs start before NetBeans registers its own key
                    // dispatcher. Ours must come after it, or it swallows Ctrl+Tab.
                    WindowManager.getDefault().invokeWhenUIReady(() -> {
                        if (widget == bound) {
                            installTerminalKeyDispatcher(bound);
                        }
                    });
                });
                launched.process.onExit().thenRun(()
                        -> SwingUtilities.invokeLater(() -> onProcessExited(launchMode)));
            } catch (IOException ex) {
                LOGGER.log(Level.WARNING, "Failed to launch terminal", ex);
                SwingUtilities.invokeLater(() -> showErrorPanel(ex.getMessage()));
            }
        });
    }

    /**
     * The tab's own args on the first launch. A resumed or forked tab that
     * is restarted resumes the session it had last, not the original one
     * again (which for a fork would fork a second time).
     */
    private String[] claudeLaunchArgs(Mode launchMode) {
        if (launchMode != Mode.CLAUDE) {
            return new String[0];
        }
        boolean restart = launchedOnce;
        launchedOnce = true;
        String last = lastSessionId;
        if (restart && claudeArgs.length > 0 && last != null) {
            return new String[]{"--resume", last};
        }
        return claudeArgs;
    }

    private void installTerminalKeyDispatcher(JediTermWidget bound) {
        // When the embedded terminal has focus we want it to behave like a
        // real terminal emulator: keystrokes belong to the running CLI, not
        // to the surrounding IDE. NetBeans' frame-level keymap (global
        // WHEN_IN_FOCUSED_WINDOW bindings, menu accelerators) otherwise
        // intercepts combos like Alt+Shift+T before JediTerm ever sees them,
        // which breaks shortcuts the embedded Claude CLI relies on.
        //
        // The dispatcher consumes every key event whose focus owner sits
        // inside our terminal and re-delivers it to the JediTerm panel via
        // KeyboardFocusManager.redispatchEvent. That path runs the panel's
        // own KeyListener/InputMap but skips the JFrame's global maps, so
        // the CLI receives the key while IDE shortcuts stay silent for as
        // long as the terminal has focus.
        KeyboardFocusManager kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        if (terminalKeyDispatcher != null) {
            kfm.removeKeyEventDispatcher(terminalKeyDispatcher);
        }
        terminalKeyDispatcher = (KeyEvent e) -> {
            if (widget == null || e.getComponent() == null) {
                return false;
            }
            // Scope to the TerminalPanel subtree only. The widget also
            // hosts JediTerm's search box (Ctrl+F) as a sibling on the
            // inner JLayeredPane -- if we intercept events there, the
            // search component's own KeyAdapter never sees ESC (close),
            // Enter (next match), or Up/Down (prev/next), and the find
            // dialog becomes unclosable.
            TerminalPanel terminalPanel = widget.getTerminalPanel();
            if (terminalPanel == null
                    || !SwingUtilities.isDescendingFrom(e.getComponent(), terminalPanel)) {
                return false;
            }

            // Shift+Enter is special: Claude Code reads backslash + CR as a
            // multi-line continuation (the same trick its /terminal-setup
            // wires up in iTerm2/Terminal.app), and JediTerm would otherwise
            // submit the line. Write the literal sequence to the PTY.
            if (e.getKeyCode() == KeyEvent.VK_ENTER
                    && e.isShiftDown() && !e.isControlDown() && !e.isAltDown() && !e.isMetaDown()) {
                if (e.getID() == KeyEvent.KEY_PRESSED) {
                    writeToTty("\\\r", "Shift+Enter");
                }
                return true;
            }

            // Shift+Insert: X11 convention -- paste the PRIMARY selection
            // (the X "highlight" buffer), falling back to the regular
            // clipboard on platforms without a primary selection.
            // JediTerm doesn't bind this combo by default, so we handle
            // it ourselves and write the bytes straight to the PTY.
            if (e.getKeyCode() == KeyEvent.VK_INSERT
                    && e.isShiftDown() && !e.isControlDown() && !e.isAltDown() && !e.isMetaDown()) {
                if (e.getID() == KeyEvent.KEY_PRESSED) {
                    pastePrimarySelection();
                }
                return true;
            }

            // Pure modifier presses don't carry input and aren't bound to
            // IDE actions; let them flow so JediTerm tracks modifier state.
            int code = e.getKeyCode();
            if (code == KeyEvent.VK_SHIFT || code == KeyEvent.VK_CONTROL
                    || code == KeyEvent.VK_ALT || code == KeyEvent.VK_ALT_GRAPH
                    || code == KeyEvent.VK_META) {
                return false;
            }

            // Ctrl+Backspace / Ctrl+Delete. JediTerm's key encoder has no
            // entry for these combos and falls back to the unmodified key,
            // so the CLI just sees DEL / ESC[3~ and erases a single
            // character. Emit the sequences VS Code's terminal binds to
            // them -- ^W (delete word left) and ESC d (delete word right),
            // both standard readline word-kill bindings the CLI honours.
            if (e.isControlDown() && !e.isAltDown() && !e.isMetaDown()
                    && (code == KeyEvent.VK_BACK_SPACE || code == KeyEvent.VK_DELETE)) {
                if (e.getID() == KeyEvent.KEY_PRESSED) {
                    boolean back = code == KeyEvent.VK_BACK_SPACE;
                    writeToTty(back ? DELETE_WORD_LEFT : DELETE_WORD_RIGHT,
                            back ? "Ctrl+Backspace" : "Ctrl+Delete");
                }
                return true;
            }

            // Alt+letter is the xterm "Meta" prefix and is how the embedded
            // Claude CLI binds expand (Alt+Shift+T) and friends. JediTerm's
            // KEY_TYPED handler writes the bare character and drops the Alt
            // modifier, so emit the ESC + char byte sequence ourselves and
            // consume all three event ids for the combo.
            if (e.isAltDown() && !e.isControlDown() && !e.isMetaDown()
                    && code >= KeyEvent.VK_A && code <= KeyEvent.VK_Z) {
                if (e.getID() == KeyEvent.KEY_PRESSED) {
                    char ch = (char) (e.isShiftDown() ? code : (code + ('a' - 'A')));
                    writeToTty("" + ch, "Alt+" + (e.isShiftDown() ? "Shift+" : "") + ch);
                }
                return true;
            }

            kfm.redispatchEvent(terminalPanel, e);
            return true;
        };
        kfm.addKeyEventDispatcher(terminalKeyDispatcher);
    }

    /**
     * Type text into the CLI as if the user had pasted it. Used by the
     * "Reference in Claude Code" action to drop {@code @path} tokens at
     * the cursor. Routes through {@link #writeToTty} so the bytes hit
     * the PTY exactly like any other input.
     */
    public void pasteText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        writeToTty(text, "pasteText");
    }

    private void writeToTty(String sequence, String label) {
        if (widget == null) {
            return;
        }
        TtyConnector connector = widget.getTtyConnector();
        if (connector == null) {
            return;
        }
        try {
            connector.write(sequence);
        } catch (IOException ex) {
            LOGGER.log(Level.FINE, "Failed to send " + label + " sequence", ex);
        }
    }

    /**
     * Paste the X11 primary selection (the buffer that holds whatever
     * was last highlighted), falling back to the regular clipboard on
     * non-X11 platforms or when the selection is empty. The bytes are
     * written straight to the PTY so the running CLI sees them as
     * normal stdin input.
     */
    private void pastePrimarySelection() {
        java.awt.Toolkit toolkit = java.awt.Toolkit.getDefaultToolkit();
        java.awt.datatransfer.Clipboard selection = toolkit.getSystemSelection();
        String text = readClipboardText(selection);
        if (text == null || text.isEmpty()) {
            text = readClipboardText(toolkit.getSystemClipboard());
        }
        if (text != null && !text.isEmpty()) {
            writeToTty(text, "Shift+Insert");
        }
    }

    private static String readClipboardText(java.awt.datatransfer.Clipboard clipboard) {
        if (clipboard == null) {
            return null;
        }
        try {
            if (clipboard.isDataFlavorAvailable(java.awt.datatransfer.DataFlavor.stringFlavor)) {
                Object data = clipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor);
                if (data instanceof String) {
                    return (String) data;
                }
            }
        } catch (Exception ignored) {
            // Clipboard read can fail under contention; treat as no-data.
        }
        return null;
    }

    private void uninstallTerminalKeyDispatcher() {
        if (terminalKeyDispatcher != null) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager()
                    .removeKeyEventDispatcher(terminalKeyDispatcher);
            terminalKeyDispatcher = null;
        }
    }

    private void onProcessExited(Mode exitedMode) {
        idleTimer.stop();
        setActivityState(ActivityState.DEAD);
        if (exitedMode == Mode.CLAUDE) {
            // Claude exited (e.g. user pressed double-Esc): drop into a shell at
            // the same cwd instead of showing a restart panel.
            startWith(Mode.SHELL);
        } else {
            showRestartPanel();
        }
    }

    public void dispose() {
        uninstallTerminalKeyDispatcher();
        if (process != null && process.isAlive()) {
            try {
                process.destroy();
            } catch (Exception ignored) {
            }
        }
        process = null;
        if (widget != null) {
            try {
                widget.close();
            } catch (Exception ignored) {
            }
            widget = null;
        }
        removeAll();
    }

    private void showRestartPanel() {
        if (process != null && process.isAlive()) {
            return;
        }
        removeAll();
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 12));
        String exitedKey = mode == Mode.SHELL ? "LBL_ShellExited" : "LBL_ClaudeExited";
        panel.add(new JLabel(NbBundle.getMessage(ClaudeTerminalSession.class, exitedKey)));
        JButton restart = new JButton(NbBundle.getMessage(ClaudeTerminalSession.class, "LBL_RestartClaude"));
        restart.addActionListener((ActionEvent e) -> start());
        panel.add(restart);
        add(panel, BorderLayout.CENTER);
        revalidate();
        repaint();
    }

    private void showErrorPanel(String message) {
        removeAll();
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 12));
        String key = mode == Mode.SHELL ? "LBL_ShellLaunchFailed" : "LBL_LaunchFailed";
        panel.add(new JLabel(NbBundle.getMessage(ClaudeTerminalSession.class, key, message == null ? "" : message)));
        JButton retry = new JButton(NbBundle.getMessage(ClaudeTerminalSession.class, "LBL_RestartClaude"));
        retry.addActionListener((ActionEvent e) -> start());
        panel.add(retry);
        add(panel, BorderLayout.CENTER);
        revalidate();
        repaint();
    }
}
