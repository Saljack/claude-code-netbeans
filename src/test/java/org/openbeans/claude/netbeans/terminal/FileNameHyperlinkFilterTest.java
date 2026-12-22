package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.jediterm.terminal.model.hyperlinks.LinkResult;
import com.jediterm.terminal.model.hyperlinks.LinkResultItem;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileNameHyperlinkFilterTest {

    private final FileNameHyperlinkFilter filter = new FileNameHyperlinkFilter(null);

    @Test
    void linksBareFileName() {
        // when
        List<String> links = links("The file is written in ConfigurationHandlerImpl.java");

        // then
        assertEquals(List.of("ConfigurationHandlerImpl.java"), links);
    }

    @Test
    void includesLineRangeInLink() {
        // when
        List<String> links = links("ConfigurationHandlerImpl.java:568-585 does the actual writing");

        // then
        assertEquals(List.of("ConfigurationHandlerImpl.java:568-585"), links);
    }

    @Test
    void includesLineAndColumnInLink() {
        // when
        List<String> links = links("see pom.xml:12:5, README.md and application.yml.");

        // then
        assertEquals(List.of("pom.xml:12:5", "README.md", "application.yml"), links);
    }

    @Test
    void linksElidedPath() {
        // when
        List<String> links = links(
                "see src/main/java/.../FileNameHyperlinkFilter.java:97-115, .../terminal/ClaudeTerminalPanel.java:383 and .../Foo.java");

        // then
        assertEquals(List.of(
                "src/main/java/.../FileNameHyperlinkFilter.java:97-115",
                ".../terminal/ClaudeTerminalPanel.java:383",
                ".../Foo.java"), links);
    }

    @Test
    void narrowsCandidatesByVisiblePartsOfElidedPath() {
        // given
        File main = new File("/repo/src/main/java/a/Foo.java");
        File test = new File("/repo/src/test/java/a/Foo.java");
        File other = new File("/repo/src/main/java/b/Foo.java");
        List<File> all = List.of(main, test, other);

        // when
        List<File> byPrefix = FileNameHyperlinkFilter.narrow(all, "src/main/java/", "", "Foo.java");
        List<File> bySuffix = FileNameHyperlinkFilter.narrow(all, null, "a/", "Foo.java");
        List<File> byBoth = FileNameHyperlinkFilter.narrow(all, "src/main/", "a/", "Foo.java");
        List<File> unmatched = FileNameHyperlinkFilter.narrow(all, "lib/", "", "Foo.java");

        // then
        assertEquals(List.of(main, other), byPrefix);
        assertEquals(List.of(main, test), bySuffix);
        assertEquals(List.of(main), byBoth);
        assertEquals(all, unmatched);
    }

    @Test
    void linksRelativePathMissingUnderCwd(@TempDir Path cwd) {
        // given
        FileNameHyperlinkFilter cwdFilter = new FileNameHyperlinkFilter(cwd.toFile());

        // when
        List<String> links = links(cwdFilter, "see src/main/java/a/Foo.java and ./src/Bar.java:568-585.");

        // then
        assertEquals(List.of("src/main/java/a/Foo.java", "./src/Bar.java:568-585"), links);
    }

    @Test
    void skipsRelativePathExistingUnderCwd(@TempDir Path cwd) throws IOException {
        // given
        touch(cwd.resolve("src/Foo.java"));
        FileNameHyperlinkFilter cwdFilter = new FileNameHyperlinkFilter(cwd.toFile());

        // when
        LinkResult result = cwdFilter.apply("see src/Foo.java:12");

        // then
        assertNull(result);
    }

    @Test
    void keepsOnlyFilesEndingWithWholePath() {
        // given
        File match = new File("/repo/src/main/java/a/Foo.java");
        File other = new File("/repo/src/main/java/b/Foo.java");
        File partial = new File("/repo/mysrc/main/java/a/Foo.java");

        // when
        List<File> matches = FileNameHyperlinkFilter.withPath(
                List.of(match, other, partial), "./src/main/java/a/Foo.java");
        List<File> unmatched = FileNameHyperlinkFilter.withPath(List.of(other), "src/main/java/a/Foo.java");

        // then
        assertEquals(List.of(match), matches);
        assertEquals(List.of(), unmatched);
    }

    @Test
    void ignoresAbsoluteHomeAndParentPathsAndUrls() {
        // when
        LinkResult result = filter.apply(
                "/tmp/a/Bar.java and ~/a/Bar.java and ../a/Bar.java and https://x.org/a/index.html");

        // then
        assertNull(result);
    }

    @Test
    void ignoresUnknownExtensionsAndLongerExtensions() {
        // when
        LinkResult result = filter.apply("java.util.List, System.out, e.g. Foo.javax and Foo.java.bak");

        // then
        assertNull(result);
    }

    @Test
    void findsMatchingFilesSkippingBuildOutputAndHiddenDirs(@TempDir Path root) throws IOException {
        // given
        Path main = touch(root.resolve("a/src/Foo.java"));
        Path test = touch(root.resolve("b/src/Foo.java"));
        touch(root.resolve("a/target/classes/Foo.java"));
        touch(root.resolve(".git/Foo.java"));
        touch(root.resolve("a/src/Bar.java"));

        // when
        List<File> found = FileNameHyperlinkFilter.findFiles(List.of(root), "Foo.java");

        // then
        assertEquals(List.of(main.toFile(), test.toFile()), found);
    }

    private List<String> links(String line) {
        return links(filter, line);
    }

    private static List<String> links(FileNameHyperlinkFilter filter, String line) {
        LinkResult result = filter.apply(line);
        return result.getItems().stream()
                .map((LinkResultItem item) -> line.substring(item.getStartOffset(), item.getEndOffset()))
                .toList();
    }

    private static Path touch(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.createFile(file).toAbsolutePath().normalize();
    }
}
