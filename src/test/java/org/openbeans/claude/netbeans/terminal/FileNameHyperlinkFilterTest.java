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
    void ignoresNamesInsidePaths() {
        // when
        LinkResult result = filter.apply("src/main/Foo.java and /tmp/Bar.java and https://x.org/index.html");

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
