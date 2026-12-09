package org.openbeans.claude.netbeans.terminal;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaudeSessionsTest {

    private static final File CWD = new File("/home/x/my.project");

    @TempDir
    Path config;

    @Test
    void encodesEveryNonAlphanumericCharacter() {
        // when
        String encoded = ClaudeSessions.encode(new File("/home/x/.claude_dir"));

        // then
        assertEquals("-home-x--claude-dir", encoded);
    }

    @Test
    void prefersCustomTitleOverAiTitle() throws IOException {
        // given
        session("a", 1000, prompt("hello"), aiTitle("AI name"), customTitle("My name"), aiTitle("AI later"));

        // when
        List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(config, CWD, 10);

        // then
        assertEquals("My name", sessions.get(0).title());
    }

    @Test
    void usesLastOfRepeatedTitles() throws IOException {
        // given
        session("a", 1000, aiTitle("First"), aiTitle("Second"));

        // when
        List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(config, CWD, 10);

        // then
        assertEquals("Second", sessions.get(0).title());
    }

    @Test
    void fallsBackToLastPrompt() throws IOException {
        // given
        session("a", 1000, lastPrompt("fix the build"));

        // when
        List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(config, CWD, 10);

        // then
        assertEquals("fix the build", sessions.get(0).title());
    }

    @Test
    void skipsSessionsWithoutPrompt() throws IOException {
        // given
        session("empty", 2000, "{\"type\":\"mode\",\"mode\":\"default\"}");
        session("real", 1000, aiTitle("Real"));

        // when
        List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(config, CWD, 10);

        // then
        assertEquals(1, sessions.size());
        assertEquals("real", sessions.get(0).id());
    }

    @Test
    void returnsNewestFirstLimitedToTen() throws IOException {
        // given
        for (int i = 0; i < 12; i++) {
            session("s" + i, 1000L * (i + 1), aiTitle("Title " + i));
        }

        // when
        List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(config, CWD, 10);

        // then
        assertEquals(10, sessions.size());
        assertEquals("s11", sessions.get(0).id());
        assertEquals("s2", sessions.get(9).id());
    }

    @Test
    void readsTitleBeyondTailWindow() throws IOException {
        // given
        String filler = "{\"type\":\"assistant\",\"text\":\"" + "x".repeat(ClaudeSessions.TAIL_BYTES) + "\"}";
        session("a", 1000, aiTitle("Early title"), filler);

        // when
        List<ClaudeSessions.SessionInfo> sessions = ClaudeSessions.recent(config, CWD, 10);

        // then
        assertEquals("Early title", sessions.get(0).title());
    }

    @Test
    void readsFirstPromptSkippingMetaMessages() throws IOException {
        // given
        Path file = session("a", 1000,
                "{\"type\":\"user\",\"isMeta\":true,\"message\":{\"content\":\"caveat\"}}",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"first real\\nprompt\"}]}}",
                prompt("second"));

        // when
        String first = ClaudeSessions.firstPrompt(file);

        // then
        assertEquals("first real prompt", first);
    }

    @Test
    void readsRunningSessionIdByPid() throws IOException {
        // given
        Path sessions = Files.createDirectories(config.resolve("sessions"));
        Files.writeString(sessions.resolve("42.json"), "{\"pid\":42,\"sessionId\":\"abc\"}");

        // when
        String id = ClaudeSessions.runningSessionId(config, 42);
        String missing = ClaudeSessions.runningSessionId(config, 43);

        // then
        assertEquals("abc", id);
        assertNull(missing);
    }

    @Test
    void deletesTranscriptAndSessionFolder() throws IOException {
        // given
        Path file = session("a", 1000, aiTitle("Title"));
        Path folder = Files.createDirectories(file.resolveSibling("a").resolve("subagents"));
        Files.writeString(folder.resolve("x.jsonl"), "{}");
        ClaudeSessions.SessionInfo info = ClaudeSessions.recent(config, CWD, 10).get(0);

        // when
        boolean deleted = ClaudeSessions.delete(info);

        // then
        assertTrue(deleted);
        assertFalse(Files.exists(file));
        assertFalse(Files.exists(file.resolveSibling("a")));
    }

    @Test
    void renameAppendsCustomTitle() throws IOException {
        // given
        session("a", 1000, aiTitle("Old"), "{\"type\":\"mode\"}");
        ClaudeSessions.SessionInfo info = ClaudeSessions.recent(config, CWD, 10).get(0);

        // when
        boolean renamed = ClaudeSessions.rename(info, "New \"name\"");

        // then
        assertTrue(renamed);
        assertEquals("New \"name\"", ClaudeSessions.recent(config, CWD, 10).get(0).title());
    }

    @Test
    void hasSessionsOnlyWithTranscript() throws IOException {
        // given
        boolean before = ClaudeSessions.hasSessions(config, CWD);
        session("a", 1000, aiTitle("A"));

        // when
        boolean after = ClaudeSessions.hasSessions(config, CWD);

        // then
        assertFalse(before);
        assertTrue(after);
    }

    @Test
    void forkTitleAddsSuffixOnce() {
        // when
        String once = ClaudeSessions.forkTitle("Test sessions");
        String twice = ClaudeSessions.forkTitle(once);

        // then
        assertEquals("Test sessions (fork)", once);
        assertEquals("Test sessions (fork)", twice);
    }

    private Path session(String id, long modified, String... lines) throws IOException {
        Path dir = Files.createDirectories(ClaudeSessions.projectDir(config, CWD));
        Path file = dir.resolve(id + ".jsonl");
        Files.write(file, List.of(lines), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.fromMillis(modified));
        return file;
    }

    private static String aiTitle(String title) {
        return "{\"type\":\"ai-title\",\"aiTitle\":\"" + title + "\",\"sessionId\":\"x\"}";
    }

    private static String customTitle(String title) {
        return "{\"type\":\"custom-title\",\"customTitle\":\"" + title + "\",\"sessionId\":\"x\"}";
    }

    private static String lastPrompt(String text) {
        return "{\"type\":\"last-prompt\",\"lastPrompt\":\"" + text + "\",\"sessionId\":\"x\"}";
    }

    private static String prompt(String text) {
        return "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":\"" + text + "\"}}";
    }
}
