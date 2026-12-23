package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.jediterm.terminal.model.hyperlinks.LinkResult;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class JavaElementHyperlinkFilterTest {

    private final JavaElementHyperlinkFilter.Navigator navigator
            = mock(JavaElementHyperlinkFilter.Navigator.class);
    private final JavaElementHyperlinkFilter filter
            = new JavaElementHyperlinkFilter((row, start, end) -> true, navigator);

    @ParameterizedTest
    @ValueSource(strings = {
        "LockedException", "Foo", "org.example.Foo", "Foo.bar", "Foo.bar()", "Foo#bar", "Foo#bar()",
        "Foo::bar", "Foo.MAX_SIZE", "Outer.Inner", "Outer$Inner", "Outer.Inner.bar", "Foo.class"
    })
    void linksWholeName(String name) {
        // when
        List<String> links = links("throws " + name + ", see");

        // then
        assertEquals(List.of(name), links);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Foo.java", "Foo.java:12", "Foo.java:12-15", "src/main/Foo.java", "Notes.md", "README", "GET",
        "findByClientId()", "foo.bar", "Foo-Bar", "Pondering\u2026", "https://example.org/Foo"
    })
    void skipsOtherText(String text) {
        // when
        List<String> links = links("see " + text + " here");

        // then
        assertEquals(List.of(), links);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "@Transactional                | Transactional",
        "new Foo(first)                | Foo",
        "Foo.bar(first)                | Foo.bar",
        "Foo.builder().name().build()  | Foo.builder()",
        "The Foo.                      | The;Foo",
        "Map<String, Foo>              | Map;String;Foo"
    })
    void linksNamesInsideCode(String text, String expected) {
        // when
        List<String> links = links(text);

        // then
        assertEquals(List.of(expected.split(";")), links);
    }

    @Test
    void skipsTextThatIsNotCode() {
        // given
        String line = "The Service throws LockedException";
        int codeStart = line.indexOf("Locked");

        // when
        LinkResult result = filter.apply(line, (row, start, end) -> start >= codeStart);

        // then
        assertEquals(List.of("LockedException"), texts(line, result));
    }

    @Test
    void passesParsedNameToNavigator() {
        // given
        LinkResult result = filter.apply("org.example.Outer$Inner#bar()");

        // when
        result.getItems().get(0).getLinkInfo().navigate();

        // then
        verify(navigator).open("org.example", "Outer", List.of("Inner", "bar"));
    }

    private List<String> links(String line) {
        return texts(line, filter.apply(line));
    }

    private static List<String> texts(String line, LinkResult result) {
        return result == null ? List.of() : result.getItems().stream()
                .map(item -> line.substring(item.getStartOffset(), item.getEndOffset()))
                .toList();
    }
}
