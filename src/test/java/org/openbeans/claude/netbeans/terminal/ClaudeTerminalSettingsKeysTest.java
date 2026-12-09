package org.openbeans.claude.netbeans.terminal;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.Set;
import javax.swing.KeyStroke;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

class ClaudeTerminalSettingsKeysTest {

    @Test
    void parsesTheShippedDefault() {
        // given
        String raw = ClaudeTerminalSettings.DEFAULT_IDE_KEYS;

        // when
        Set<KeyStroke> parsed = ClaudeTerminalSettings.parseIdeKeys(raw);

        // then
        assertEquals(Set.of(KeyStroke.getKeyStroke(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK)), parsed);
    }

    @Test
    void acceptsSeparatorAndCaseVariants() {
        // given
        String raw = " ctrl o , Alt+Shift+O , CONTROL SHIFT F5 ";

        // when
        Set<KeyStroke> parsed = ClaudeTerminalSettings.parseIdeKeys(raw);

        // then
        assertTrue(parsed.contains(KeyStroke.getKeyStroke(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK)));
        assertTrue(parsed.contains(KeyStroke.getKeyStroke(KeyEvent.VK_O,
                InputEvent.ALT_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK)));
        assertTrue(parsed.contains(KeyStroke.getKeyStroke(KeyEvent.VK_F5,
                InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK)));
        assertEquals(3, parsed.size());
    }

    @Test
    void matchesKeyStrokeForEventSoLookupSucceedsAtRuntime() {
        // given
        KeyStroke parsed = ClaudeTerminalSettings.parseKeyStroke("Ctrl+O");
        KeyEvent pressed = new KeyEvent(new javax.swing.JPanel(), KeyEvent.KEY_PRESSED,
                0L, InputEvent.CTRL_DOWN_MASK, KeyEvent.VK_O, KeyEvent.CHAR_UNDEFINED);

        // when
        KeyStroke fromEvent = KeyStroke.getKeyStrokeForEvent(pressed);

        // then
        assertEquals(parsed, fromEvent);
    }

    @Test
    void rejectsBarePrintableKeysAndGarbage() {
        // given / when / then
        assertNull(ClaudeTerminalSettings.parseKeyStroke("O"));
        assertNull(ClaudeTerminalSettings.parseKeyStroke("Hyper+O"));
        assertNull(ClaudeTerminalSettings.parseKeyStroke("Ctrl+NotAKey"));
        assertNull(ClaudeTerminalSettings.parseKeyStroke("   "));
        assertTrue(ClaudeTerminalSettings.parseIdeKeys("").isEmpty());
        assertTrue(ClaudeTerminalSettings.parseIdeKeys(null).isEmpty());
    }

    @Test
    void allowsUnmodifiedFunctionKeys() {
        // given / when
        KeyStroke f5 = ClaudeTerminalSettings.parseKeyStroke("F5");

        // then
        assertEquals(KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0), f5);
    }
}
