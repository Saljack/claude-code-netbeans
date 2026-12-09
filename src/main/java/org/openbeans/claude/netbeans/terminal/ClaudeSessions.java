package org.openbeans.claude.netbeans.terminal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Reads the Claude CLI's stored conversations:
 * {@code <configDir>/projects/<encoded cwd>/<sessionId>.jsonl}.
 */
final class ClaudeSessions {

    private static final Logger LOGGER = Logger.getLogger(ClaudeSessions.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final int TAIL_BYTES = 256 * 1024;

    static final int HEAD_BYTES = 64 * 1024;

    private static final Map<Path, CachedTitle> TITLE_CACHE = new ConcurrentHashMap<>();

    private static final Map<Path, String> FIRST_PROMPT_CACHE = new ConcurrentHashMap<>();

    record SessionInfo(String id, String title, long lastModified, Path file) {
    }

    private record CachedTitle(long lastModified, long size, String title) {
    }

    private ClaudeSessions() {
    }

    static Path configDir() {
        String env = System.getenv("CLAUDE_CONFIG_DIR");
        if (env != null && !env.isBlank()) {
            return Paths.get(env);
        }
        return Paths.get(System.getProperty("user.home"), ".claude");
    }

    static String encode(File cwd) {
        return cwd.getAbsolutePath().replaceAll("[^A-Za-z0-9]", "-");
    }

    static Path projectDir(File cwd) {
        return projectDir(configDir(), cwd);
    }

    static Path projectDir(Path configDir, File cwd) {
        return configDir.resolve("projects").resolve(encode(cwd));
    }

    static final String FORK_SUFFIX = " (fork)";

    /** Whether the folder has any session transcript; a directory listing only. */
    static boolean hasSessions(File cwd) {
        return hasSessions(configDir(), cwd);
    }

    static boolean hasSessions(Path configDir, File cwd) {
        Path dir = projectDir(configDir, cwd);
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.anyMatch(p -> p.getFileName().toString().endsWith(".jsonl"));
        } catch (IOException ex) {
            return false;
        }
    }

    static List<SessionInfo> recent(File cwd, int limit) {
        return recent(configDir(), cwd, limit);
    }

    static List<SessionInfo> recent(Path configDir, File cwd, int limit) {

        Path dir = projectDir(configDir, cwd);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".jsonl") && Files.isRegularFile(p))
                    .forEach(files::add);
        } catch (IOException ex) {
            LOGGER.log(Level.FINE, "Cannot list " + dir, ex);
            return List.of();
        }
        files.sort(Comparator.comparingLong(ClaudeSessions::lastModified).reversed());
        List<SessionInfo> result = new ArrayList<>();
        for (Path file : files) {
            if (result.size() >= limit) {
                break;
            }
            String title = title(file);
            if (title == null) {
                continue;
            }
            String name = file.getFileName().toString();
            String id = name.substring(0, name.length() - ".jsonl".length());
            result.add(new SessionInfo(id, title, lastModified(file), file));
        }
        return result;
    }

    /** Newest modification time of the session files of this folder, 0 if none. */
    static long stamp(File cwd) {
        Path dir = projectDir(cwd);
        if (!Files.isDirectory(dir)) {
            return 0L;
        }
        long newest = lastModified(dir);
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : (Iterable<Path>) stream::iterator) {
                if (p.getFileName().toString().endsWith(".jsonl")) {
                    newest = Math.max(newest, lastModified(p));
                }
            }
        } catch (IOException ex) {
            LOGGER.log(Level.FINE, "Cannot list " + dir, ex);
        }
        return newest;
    }

    /**
     * Display title: last custom title (/rename), else last AI title,
     * else last prompt; null when the file has none of them.
     */
    static String title(Path file) {
        long modified = lastModified(file);
        long size = size(file);
        CachedTitle cached = TITLE_CACHE.get(file);
        if (cached != null && cached.lastModified() == modified && cached.size() == size) {
            return cached.title();
        }
        String title = readTitle(file, size);
        TITLE_CACHE.put(file, new CachedTitle(modified, size, title));
        return title;
    }

    private static String readTitle(Path file, long size) {
        try {
            TitleScan tail = new TitleScan();
            tail.scan(readTail(file, size));
            if (tail.best() != null || size <= TAIL_BYTES) {
                return tail.best();
            }
            TitleScan full = new TitleScan();
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    full.line(line);
                }
            }
            return full.best();
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Cannot read " + file, ex);
            return null;
        }
    }

    /** First prompt typed in the session, or null. The head of a transcript never changes. */
    static String firstPrompt(Path file) {
        String cached = FIRST_PROMPT_CACHE.get(file);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String prompt = null;
        try {
            long size = size(file);
            byte[] bytes = new byte[(int) Math.min(size, HEAD_BYTES)];
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                raf.readFully(bytes);
            }
            for (String line : new String(bytes, StandardCharsets.UTF_8).split("\n")) {
                if (!line.contains("\"type\":\"user\"")) {
                    continue;
                }
                prompt = userText(line);
                if (prompt != null) {
                    break;
                }
            }
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Cannot read " + file, ex);
            return null;
        }
        FIRST_PROMPT_CACHE.put(file, prompt == null ? "" : prompt);
        return prompt;
    }

    private static String userText(String line) {
        try {
            JsonNode node = MAPPER.readTree(line);
            if (node.path("isMeta").asBoolean(false)) {
                return null;
            }
            JsonNode content = node.path("message").path("content");
            String text = null;
            if (content.isTextual()) {
                text = content.asText();
            } else if (content.isArray()) {
                for (JsonNode block : content) {
                    if ("text".equals(block.path("type").asText())) {
                        text = block.path("text").asText();
                        break;
                    }
                }
            }
            if (text == null || text.isBlank() || text.startsWith("<")) {
                return null;
            }
            return oneLine(text);
        } catch (IOException ex) {
            return null;
        }
    }

    private static String readTail(Path file, long size) throws IOException {
        long start = Math.max(0L, size - TAIL_BYTES);
        byte[] bytes = new byte[(int) (size - start)];
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            raf.seek(start);
            raf.readFully(bytes);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (start > 0) {
            int firstBreak = text.indexOf('\n');
            text = firstBreak >= 0 ? text.substring(firstBreak + 1) : "";
        }
        return text;
    }

    private static final class TitleScan {

        private String customTitle;
        private String aiTitle;
        private String lastPrompt;

        void scan(String text) {
            for (String line : text.split("\n")) {
                line(line);
            }
        }

        void line(String line) {
            if (line.contains("\"custom-title\"")) {
                customTitle = field(line, "customTitle", customTitle);
            } else if (line.contains("\"ai-title\"")) {
                aiTitle = field(line, "aiTitle", aiTitle);
            } else if (line.contains("\"last-prompt\"")) {
                lastPrompt = field(line, "lastPrompt", lastPrompt);
            }
        }

        String best() {
            if (customTitle != null) {
                return customTitle;
            }
            return aiTitle != null ? aiTitle : lastPrompt;
        }

        private static String field(String line, String name, String previous) {
            try {
                JsonNode node = MAPPER.readTree(line);
                JsonNode value = node.get(name);
                if (value != null && value.isTextual() && !value.asText().isBlank()) {
                    return oneLine(value.asText());
                }
            } catch (IOException ex) {
                // Truncated or foreign line; keep what we had.
            }
            return previous;
        }
    }

    static String oneLine(String text) {
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() > 80 ? flat.substring(0, 79) + "..." : flat;
    }

    /** Session currently loaded by the running CLI with this pid, or null. */
    static String runningSessionId(long pid) {
        return runningSessionId(configDir(), pid);
    }

    static String runningSessionId(Path configDir, long pid) {
        Path file = configDir.resolve("sessions").resolve(pid + ".json");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(file.toFile());
            JsonNode id = node.get("sessionId");
            return id != null && id.isTextual() ? id.asText() : null;
        } catch (IOException ex) {
            LOGGER.log(Level.FINE, "Cannot read " + file, ex);
            return null;
        }
    }

    /** Appends the record /rename writes. Only for sessions no CLI has loaded. */
    static boolean rename(SessionInfo session, String title) {
        try {
            com.fasterxml.jackson.databind.node.ObjectNode record = MAPPER.createObjectNode();
            record.put("type", "custom-title");
            record.put("customTitle", title);
            record.put("sessionId", session.id());
            String line = MAPPER.writeValueAsString(record) + "\n";
            if (!endsWithNewline(session.file())) {
                line = "\n" + line;
            }
            Files.writeString(session.file(), line, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            return true;
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Cannot rename session " + session.id(), ex);
            return false;
        }
    }

    private static boolean endsWithNewline(Path file) throws IOException {
        long size = Files.size(file);
        if (size == 0) {
            return true;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            raf.seek(size - 1);
            return raf.read() == '\n';
        }
    }

    static String forkTitle(String title) {
        return title.endsWith(FORK_SUFFIX) ? title : title + FORK_SUFFIX;
    }

    static boolean delete(SessionInfo session) {
        try {
            Files.deleteIfExists(session.file());
            Path sibling = session.file().resolveSibling(session.id());
            if (Files.isDirectory(sibling)) {
                try (Stream<Path> walk = Files.walk(sibling)) {
                    List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
                    for (Path p : paths) {
                        Files.deleteIfExists(p);
                    }
                }
            }
            TITLE_CACHE.remove(session.file());
            FIRST_PROMPT_CACHE.remove(session.file());
            return true;
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Cannot delete session " + session.id(), ex);
            return false;
        }
    }

    static String relativeTime(long millis, long now) {
        long minutes = Math.max(0L, (now - millis) / 60_000L);
        if (minutes < 1) {
            return "just now";
        }
        if (minutes < 60) {
            return minutes + " min ago";
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return hours + " h ago";
        }
        long days = hours / 24;
        return days == 1 ? "yesterday" : days + " days ago";
    }

    private static long lastModified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException ex) {
            return 0L;
        }
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException ex) {
            return 0L;
        }
    }
}
