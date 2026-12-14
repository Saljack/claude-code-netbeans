package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jediterm.terminal.model.hyperlinks.LinkResult;
import com.jediterm.terminal.model.hyperlinks.LinkResultItem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FilePathHyperlinkFilterTest {

    @Test
    void includesLineRangeInLink(@TempDir Path cwd) throws IOException {
        // given
        Files.createDirectories(cwd.resolve("src"));
        Files.createFile(cwd.resolve("src/Foo.java"));
        FilePathHyperlinkFilter filter = new FilePathHyperlinkFilter(cwd.toFile());
        String line = "src/Foo.java:568-585 does the writing";

        // when
        LinkResult result = filter.apply(line);

        // then
        LinkResultItem item = result.getItems().get(0);
        assertEquals("src/Foo.java:568-585", line.substring(item.getStartOffset(), item.getEndOffset()));
    }
}
