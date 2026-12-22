package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.model.hyperlinks.HyperlinkFilter;
import com.jediterm.terminal.model.hyperlinks.LinkInfo;
import com.jediterm.terminal.model.hyperlinks.LinkResult;
import com.jediterm.terminal.model.hyperlinks.LinkResultItem;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import org.netbeans.api.project.Project;
import org.netbeans.api.project.ui.OpenProjects;
import org.openide.awt.StatusDisplayer;
import org.openide.filesystems.FileUtil;
import org.openide.util.RequestProcessor;

/**
 * Turns bare file names printed in the terminal (e.g. {@code Foo.java},
 * {@code Foo.java:568}, {@code Foo.java:568-585}) into Ctrl+clickable links.
 * Relative paths missing under the session's cwd are linked too, as they may
 * belong to another open project.
 * Only names with a known source extension are linked. The file is searched
 * on click: under the session's cwd first, then under the open projects.
 * Several matches show a chooser; a line range opens at its first line.
 */
final class FileNameHyperlinkFilter implements HyperlinkFilter {

    private static final Logger LOGGER = Logger.getLogger(FileNameHyperlinkFilter.class.getName());
    private static final RequestProcessor RP = new RequestProcessor("ClaudeTerminalFileName", 1, true);

    private static final String EXTENSIONS = String.join("|",
            "java", "kts", "kt", "groovy", "scala",
            "xml", "xsd", "wsdl", "html", "htm", "css", "scss",
            "markdown", "md", "txt", "csv",
            "yaml", "yml", "json", "properties", "toml", "ini", "conf", "cfg", "gradle", "proto", "sql",
            "tsx", "ts", "jsx", "js", "mjs",
            "py", "sh", "bash", "go", "rs", "cpp", "hpp", "cs", "c", "h", "rb", "php");

    /**
     * Group 1: directories before the ellipsis of an elided path
     * ({@code src/main/java/} of {@code src/main/java/.../a/Foo.java}),
     * 2: directories after it ({@code a/}), 3: directories of a full relative
     * path, 4: name, 5: line.
     */
    private static final Pattern NAME_PATTERN = Pattern.compile(
            "(?<![\\w./\\\\~-])(?:([\\w./~-]*/)?(?:\\.\\.\\.|\u2026)/((?:[\\w.~-]+/)*)"
            + "|((?:(?!\\.\\.)[\\w.-]+/)+))?"
            + "([\\w-][\\w.-]*\\.(?:" + EXTENSIONS + "))(?![\\w/\\\\-]|\\.\\w)"
            + "(?::(\\d+)(?:-\\d+|:\\d+)?)?");

    private static final Set<String> SKIPPED_DIRS = Set.of("target", "build", "node_modules", "out", "dist");
    private static final int MAX_VISITED_FILES = 200_000;

    private final File cwd;

    FileNameHyperlinkFilter(File cwd) {
        this.cwd = cwd;
    }

    @Override
    public LinkResult apply(String line) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        Matcher matcher = NAME_PATTERN.matcher(line);
        List<LinkResultItem> items = null;
        while (matcher.find()) {
            String prefix = matcher.group(1);
            String suffix = matcher.group(2);
            String dirs = matcher.group(3);
            String name = matcher.group(4);
            if (dirs != null && cwd != null && new File(cwd, dirs + name).isFile()) {
                // FilePathHyperlinkFilter links it.
                continue;
            }
            int lineNumber = matcher.group(5) == null ? -1 : parseLine(matcher.group(5));
            UnaryOperator<List<File>> selector = dirs == null
                    ? files -> narrow(files, prefix, suffix, name)
                    : files -> withPath(files, dirs + name);
            LinkInfo info = new LinkInfo(() -> RP.post(() -> navigate(name, lineNumber, selector)));
            if (items == null) {
                items = new ArrayList<>();
            }
            items.add(new LinkResultItem(matcher.start(), matcher.end(), info));
        }
        return items == null ? null : new LinkResult(items);
    }

    private static int parseLine(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private void navigate(String name, int lineNumber, UnaryOperator<List<File>> selector) {
        List<Path> roots = new ArrayList<>();
        if (cwd != null) {
            roots.add(cwd.toPath());
        }
        List<File> matches = selector.apply(findFiles(roots, name));
        if (matches.isEmpty()) {
            matches = selector.apply(findFiles(openProjectRoots(), name));
        }
        switch (matches.size()) {
            case 0 -> StatusDisplayer.getDefault().setStatusText("File not found: " + name);
            case 1 -> FilePathHyperlinkFilter.openInEditor(matches.get(0), lineNumber);
            default -> {
                List<File> candidates = matches;
                SwingUtilities.invokeLater(() -> showChooser(candidates, lineNumber));
            }
        }
    }

    /**
     * Keeps the files whose path fits the visible parts of an elided path:
     * it contains the directories before the ellipsis and ends with the
     * directories after it plus the name. Returns all files when none fits.
     */
    static List<File> narrow(List<File> files, String prefix, String suffix, String name) {
        if (files.size() < 2) {
            return files;
        }
        String trimmed = prefix == null || !prefix.startsWith("./") ? prefix : prefix.substring(2);
        String head = trimmed == null || trimmed.isEmpty() ? null
                : (trimmed.startsWith("/") ? trimmed : "/" + trimmed).replace('/', File.separatorChar);
        String tail = ("/" + (suffix == null ? "" : suffix) + name).replace('/', File.separatorChar);
        List<File> narrowed = files.stream()
                .filter(f -> f.getPath().endsWith(tail) && (head == null || f.getPath().contains(head)))
                .toList();
        return narrowed.isEmpty() ? files : narrowed;
    }

    /** Keeps only the files whose path ends with the whole relative path. */
    static List<File> withPath(List<File> files, String relativePath) {
        Path tail = Path.of(relativePath).normalize();
        return files.stream()
                .filter(f -> f.toPath().endsWith(tail))
                .toList();
    }

    private List<Path> openProjectRoots() {
        List<Path> roots = new ArrayList<>();
        Path cwdPath = cwd == null ? null : cwd.toPath().toAbsolutePath().normalize();
        for (Project project : OpenProjects.getDefault().getOpenProjects()) {
            File dir = FileUtil.toFile(project.getProjectDirectory());
            if (dir == null) {
                continue;
            }
            Path path = dir.toPath().toAbsolutePath().normalize();
            if (cwdPath == null || !path.startsWith(cwdPath)) {
                roots.add(path);
            }
        }
        return roots;
    }

    /**
     * Finds regular files called {@code name} under the given roots, skipping
     * hidden and build-output directories. Results are sorted by path.
     */
    static List<File> findFiles(List<Path> roots, String name) {
        Set<File> found = new LinkedHashSet<>();
        int[] visited = {0};
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try {
                Files.walkFileTree(root, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (dir.equals(root)) {
                            return FileVisitResult.CONTINUE;
                        }
                        String dirName = dir.getFileName().toString();
                        return dirName.startsWith(".") || SKIPPED_DIRS.contains(dirName)
                                ? FileVisitResult.SKIP_SUBTREE
                                : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (attrs.isRegularFile() && file.getFileName().toString().equals(name)) {
                            found.add(file.toAbsolutePath().normalize().toFile());
                        }
                        return ++visited[0] >= MAX_VISITED_FILES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException ex) {
                LOGGER.log(Level.FINE, "File name search failed under " + root, ex);
            }
        }
        List<File> sorted = new ArrayList<>(found);
        sorted.sort(Comparator.comparing(File::getPath));
        return sorted;
    }

    private void showChooser(List<File> candidates, int lineNumber) {
        Component invoker = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        PointerInfo pointer = MouseInfo.getPointerInfo();
        if (invoker == null || !invoker.isShowing() || pointer == null) {
            FilePathHyperlinkFilter.openInEditor(candidates.get(0), lineNumber);
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        for (File candidate : candidates) {
            JMenuItem item = new JMenuItem(displayPath(candidate));
            item.addActionListener(e -> FilePathHyperlinkFilter.openInEditor(candidate, lineNumber));
            menu.add(item);
        }
        Point location = pointer.getLocation();
        SwingUtilities.convertPointFromScreen(location, invoker);
        menu.show(invoker, location.x, location.y);
    }

    private String displayPath(File file) {
        if (cwd != null) {
            Path base = cwd.toPath().toAbsolutePath().normalize();
            Path path = file.toPath();
            if (path.startsWith(base)) {
                return base.relativize(path).toString();
            }
        }
        return file.getPath();
    }
}
