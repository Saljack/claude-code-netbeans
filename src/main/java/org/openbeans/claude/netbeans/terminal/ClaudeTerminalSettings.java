package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.TerminalColor;
import com.jediterm.terminal.TextStyle;
import com.jediterm.terminal.ui.settings.DefaultSettingsProvider;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.event.KeyEvent;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.prefs.Preferences;
import javax.swing.KeyStroke;
import org.openide.util.NbPreferences;

public final class ClaudeTerminalSettings extends DefaultSettingsProvider {

    public static final String KEY_THEME = "terminal.theme";
    public static final String KEY_FONT_FAMILY = "terminal.font.family";
    public static final String KEY_FONT_SIZE = "terminal.font.size";
    public static final String KEY_FALLBACK_FONT_FAMILY = "terminal.font.fallback";
    public static final String KEY_CLI_PATH = "terminal.cli.path";
    public static final String KEY_IDE_KEYS = "terminal.keys.ide";
    public static final String KEY_PLAN_PREVIEW = "plans.preview";
    public static final String KEY_PLAN_CLOSE_AFTER_ANSWER = "plans.closeAfterAnswer";

    public static final String THEME_DARK = "dark";
    public static final String THEME_LIGHT = "light";

    public static final String DEFAULT_THEME = THEME_DARK;
    public static final String DEFAULT_FONT_FAMILY = Font.MONOSPACED;
    public static final int DEFAULT_FONT_SIZE = 13;

    /**
     * Keystrokes the terminal hands to the IDE instead of the PTY.
     * Ctrl+O is NetBeans' "Go to Type"; the Claude CLI also binds it
     * (expand truncated output), so whoever is listed here wins.
     */
    public static final String DEFAULT_IDE_KEYS = "Ctrl+O";

    /**
     * Priority-ordered candidates for the default fallback font. We probe
     * the actually-installed font families at runtime and pick the first
     * match. Order goes from broadest Unicode coverage to narrowest.
     */
    private static final String[] FALLBACK_FONT_CANDIDATES = {
        "Symbola",              // broad Unicode emoji + symbol coverage, monochrome outline
        "Noto Sans Symbols 2",  // Noto's symbol-only face, widely packaged on Linux
        "Noto Sans Symbols",
        "Noto Sans Mono",       // good general Unicode coverage in a monospace face
        "DejaVu Sans Mono",     // ships with most Linux distros, decent symbol set
        "Unifont"               // ultimate fallback: every BMP codepoint, bitmap-style
    };
    private static volatile String detectedFallbackFamily;

    private static final TerminalColor DARK_BG = TerminalColor.rgb(30, 30, 30);
    private static final TerminalColor DARK_FG = TerminalColor.rgb(220, 220, 220);
    private static final TerminalColor LIGHT_BG = TerminalColor.rgb(255, 255, 255);
    private static final TerminalColor LIGHT_FG = TerminalColor.rgb(0, 0, 0);

    public static Preferences prefs() {
        return NbPreferences.forModule(ClaudeTerminalSettings.class);
    }

    public static String getTheme() {
        return prefs().get(KEY_THEME, DEFAULT_THEME);
    }

    public static String getFontFamily() {
        return prefs().get(KEY_FONT_FAMILY, DEFAULT_FONT_FAMILY);
    }

    public static int getFontSize() {
        return prefs().getInt(KEY_FONT_SIZE, DEFAULT_FONT_SIZE);
    }

    public static String getFallbackFontFamily() {
        String configured = prefs().get(KEY_FALLBACK_FONT_FAMILY, null);
        if (configured != null && !configured.isEmpty()) {
            return configured;
        }
        return detectFallbackFontFamily();
    }

    /**
     * Picks the best fallback font family installed on this system, the
     * first time it's asked, and caches the result. Returns an empty
     * string if none of the known-good candidates are installed -- in
     * that case the panel skips substitution and missing glyphs stay
     * tofu.
     */
    private static String detectFallbackFontFamily() {
        String cached = detectedFallbackFamily;
        if (cached != null) {
            return cached;
        }
        Set<String> available = new HashSet<>();
        for (String family : GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getAvailableFontFamilyNames()) {
            available.add(family);
        }
        String pick = "";
        for (String candidate : FALLBACK_FONT_CANDIDATES) {
            if (available.contains(candidate)) {
                pick = candidate;
                break;
            }
        }
        detectedFallbackFamily = pick;
        return pick;
    }

    public static String getCliPath() {
        return prefs().get(KEY_CLI_PATH, "");
    }

    /** Open plans the CLI writes in the Markdown preview. */
    public static boolean isPlanPreviewEnabled() {
        return prefs().getBoolean(KEY_PLAN_PREVIEW, true);
    }

    public static boolean isPlanClosedAfterAnswer() {
        return prefs().getBoolean(KEY_PLAN_CLOSE_AFTER_ANSWER, true);
    }

    public static void setPlanClosedAfterAnswer(boolean close) {
        prefs().putBoolean(KEY_PLAN_CLOSE_AFTER_ANSWER, close);
    }

    public static String getIdeKeys() {
        return prefs().get(KEY_IDE_KEYS, DEFAULT_IDE_KEYS);
    }

    private static volatile String parsedIdeKeysSource;
    private static volatile Set<KeyStroke> parsedIdeKeys = Collections.emptySet();

    /**
     * The configured pass-through keystrokes, reparsed whenever the
     * preference text changes, so edits in Options take effect on the
     * next keypress without reopening the terminal.
     */
    public static Set<KeyStroke> getIdeKeyStrokes() {
        String raw = getIdeKeys();
        if (!raw.equals(parsedIdeKeysSource)) {
            parsedIdeKeys = parseIdeKeys(raw);
            parsedIdeKeysSource = raw;
        }
        return parsedIdeKeys;
    }

    /**
     * Parses a comma-separated list like {@code "Ctrl+O, Alt+Shift+O"}.
     * Unparseable entries are skipped rather than failing the whole list.
     */
    static Set<KeyStroke> parseIdeKeys(String raw) {
        Set<KeyStroke> result = new LinkedHashSet<>();
        if (raw == null) {
            return result;
        }
        for (String token : raw.split(",")) {
            KeyStroke ks = parseKeyStroke(token);
            if (ks != null) {
                result.add(ks);
            }
        }
        return result;
    }

    static KeyStroke parseKeyStroke(String token) {
        String trimmed = token == null ? "" : token.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] parts = trimmed.split("[+\\s]+");
        StringBuilder swing = new StringBuilder();
        for (int i = 0; i < parts.length - 1; i++) {
            String modifier = toSwingModifier(parts[i]);
            if (modifier == null) {
                return null;
            }
            swing.append(modifier).append(' ');
        }
        swing.append(parts[parts.length - 1].toUpperCase());
        KeyStroke ks = KeyStroke.getKeyStroke(swing.toString());
        if (ks == null || !isSafePassthrough(ks)) {
            return null;
        }
        return ks;
    }

    private static String toSwingModifier(String part) {
        switch (part.toLowerCase()) {
            case "ctrl", "control" -> {
                return "ctrl";
            }
            case "alt" -> {
                return "alt";
            }
            case "shift" -> {
                return "shift";
            }
            case "meta", "cmd", "command" -> {
                return "meta";
            }
            case "altgraph", "altgr" -> {
                return "altGraph";
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * Refuses bare printable keys -- listing "O" would make the terminal
     * unusable. A modifier, or a function key, is required.
     */
    private static boolean isSafePassthrough(KeyStroke ks) {
        if (ks.getModifiers() != 0) {
            return true;
        }
        int code = ks.getKeyCode();
        return code >= KeyEvent.VK_F1 && code <= KeyEvent.VK_F24;
    }

    public static Set<String> getMonospacedFontFamilies() {
        Set<String> result = new HashSet<>();
        result.add(Font.MONOSPACED);
        for (String family : GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()) {
            if (looksMonospaced(family)) {
                result.add(family);
            }
        }
        return result;
    }

    private static final Set<String> KNOWN_MONOSPACED_HINTS = new HashSet<>(Arrays.asList(
            "mono", "consolas", "courier", "menlo", "monaco", "hack", "fira", "jetbrains",
            "source code", "ubuntu mono", "cascadia", "ibm plex mono", "noto sans mono",
            "dejavu sans mono", "liberation mono", "anonymous", "roboto mono", "inconsolata"
    ));

    private static boolean looksMonospaced(String family) {
        String lower = family.toLowerCase();
        for (String hint : KNOWN_MONOSPACED_HINTS) {
            if (lower.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Font getTerminalFont() {
        String family = getFontFamily();
        int size = getFontSize();
        Font font = new Font(family, Font.PLAIN, size);
        if (font.getFamily().equals(Font.DIALOG) && !Font.MONOSPACED.equalsIgnoreCase(family)) {
            return new Font(Font.MONOSPACED, Font.PLAIN, size);
        }
        return font;
    }

    @Override
    public float getTerminalFontSize() {
        return (float) getFontSize();
    }

    @Override
    public TerminalColor getDefaultForeground() {
        return THEME_LIGHT.equals(getTheme()) ? LIGHT_FG : DARK_FG;
    }

    @Override
    public TerminalColor getDefaultBackground() {
        return THEME_LIGHT.equals(getTheme()) ? LIGHT_BG : DARK_BG;
    }

    @Override
    public TextStyle getDefaultStyle() {
        return new TextStyle(getDefaultForeground(), getDefaultBackground());
    }

    @Override
    public boolean audibleBell() {
        return false;
    }

    @Override
    public boolean useInverseSelectionColor() {
        return true;
    }

    @Override
    public boolean copyOnSelect() {
        // X11 convention: highlighting text copies it to the primary
        // selection so middle-click can paste it. Together with
        // pasteOnMiddleMouseClick() and emulateX11CopyPaste() below this
        // gives the standard Linux terminal copy/paste flow.
        return true;
    }

    @Override
    public boolean forceActionOnMouseReporting() {
        // Keeps the popup, Ctrl+click and Shift+drag local while the
        // fullscreen TUI reports the mouse; ClaudeTerminalPanel.isLocalMouseAction
        // leaves plain left drags to the CLI.
        return true;
    }

    @Override
    public boolean pasteOnMiddleMouseClick() {
        return true;
    }

    @Override
    public boolean emulateX11CopyPaste() {
        return true;
    }

    @Override
    public com.jediterm.terminal.HyperlinkStyle.HighlightMode getHyperlinkHighlightingMode() {
        // Keep hyperlinks visible (underlined) at all times -- mirrors
        // VS Code's terminal behaviour where paths are always marked
        // as clickable.
        return com.jediterm.terminal.HyperlinkStyle.HighlightMode.ALWAYS;
    }

    @Override
    public com.jediterm.terminal.TextStyle getHyperlinkColor() {
        // Standard hyperlink blue (matches VS Code / browser links).
        return new com.jediterm.terminal.TextStyle(
                com.jediterm.terminal.TerminalColor.rgb(0x4e, 0xa1, 0xf0),
                getDefaultBackground());
    }
}
