package org.openbeans.claude.netbeans.terminal;

import java.awt.Canvas;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaudeTerminalPanelMouseTest {

    @Test
    void leavesPlainLeftDragToClaude() {
        // given
        MouseEvent drag = mouseEvent(MouseEvent.MOUSE_DRAGGED, MouseEvent.NOBUTTON, InputEvent.BUTTON1_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(drag, true);

        // then
        assertTrue(appOnly);
    }

    @Test
    void leavesPlainLeftPressToClaude() {
        // given
        MouseEvent press = mouseEvent(MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(press, true);

        // then
        assertTrue(appOnly);
    }

    @Test
    void keepsShiftDragLocal() {
        // given
        MouseEvent drag = mouseEvent(MouseEvent.MOUSE_DRAGGED, MouseEvent.NOBUTTON,
                InputEvent.BUTTON1_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(drag, true);

        // then
        assertFalse(appOnly);
    }

    @Test
    void keepsCtrlClickLocal() {
        // given
        MouseEvent click = mouseEvent(MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, InputEvent.CTRL_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(click, true);

        // then
        assertFalse(appOnly);
    }

    @Test
    void keepsRightClickLocal() {
        // given
        MouseEvent press = mouseEvent(MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON3, InputEvent.BUTTON3_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(press, true);

        // then
        assertFalse(appOnly);
    }

    @Test
    void pastesMiddleClickLocallyOnlyInClaudeTab() {
        // given
        MouseEvent press = mouseEvent(MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON2, InputEvent.BUTTON2_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(press, true);
        boolean localOnly = ClaudeTerminalPanel.isLocalOnlyMouseAction(press, true);

        // then
        assertFalse(appOnly);
        assertTrue(localOnly);
    }

    @Test
    void forwardsMiddleClickInShellTab() {
        // given
        MouseEvent press = mouseEvent(MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON2, InputEvent.BUTTON2_DOWN_MASK);

        // when
        boolean localOnly = ClaudeTerminalPanel.isLocalOnlyMouseAction(press, false);

        // then
        assertFalse(localOnly);
    }

    @Test
    void keepsShiftMiddleClickLocal() {
        // given
        MouseEvent press = mouseEvent(MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON2,
                InputEvent.BUTTON2_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(press, true);

        // then
        assertFalse(appOnly);
    }

    @Test
    void keepsPlainLeftDragLocalInShellTab() {
        // given
        MouseEvent drag = mouseEvent(MouseEvent.MOUSE_DRAGGED, MouseEvent.NOBUTTON, InputEvent.BUTTON1_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(drag, false);

        // then
        assertFalse(appOnly);
    }

    @Test
    void leavesPlainMiddleClickToAppInShellTab() {
        // given
        MouseEvent press = mouseEvent(MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON2, InputEvent.BUTTON2_DOWN_MASK);

        // when
        boolean appOnly = ClaudeTerminalPanel.isAppOnlyMouseAction(press, false);

        // then
        assertTrue(appOnly);
    }

    @Test
    void ordersBackwardDragByReadingOrder() {
        // given
        com.jediterm.core.compatibility.Point start = new com.jediterm.core.compatibility.Point(5, 3);
        com.jediterm.core.compatibility.Point end = new com.jediterm.core.compatibility.Point(9, 1);

        // when
        com.jediterm.core.compatibility.Point[] ordered = ClaudeTerminalPanel.ordered(start, end);

        // then
        assertSame(end, ordered[0]);
        assertSame(start, ordered[1]);
    }

    @Test
    void ordersSameLineDragByColumn() {
        // given
        com.jediterm.core.compatibility.Point start = new com.jediterm.core.compatibility.Point(7, 2);
        com.jediterm.core.compatibility.Point end = new com.jediterm.core.compatibility.Point(2, 2);

        // when
        com.jediterm.core.compatibility.Point[] ordered = ClaudeTerminalPanel.ordered(start, end);

        // then
        assertSame(end, ordered[0]);
        assertSame(start, ordered[1]);
    }

    @Test
    void includesCellUnderReleasePoint() {
        // given
        com.jediterm.core.compatibility.Point end = new com.jediterm.core.compatibility.Point(23, 4);

        // when
        com.jediterm.core.compatibility.Point inclusive = ClaudeTerminalPanel.inclusiveEnd(end);

        // then
        assertEquals(new com.jediterm.core.compatibility.Point(24, 4), inclusive);
    }

    private static MouseEvent mouseEvent(int id, int button, int modifiers) {
        return new MouseEvent(new Canvas(), id, 0L, modifiers, 10, 10, 1, false, button);
    }
}
