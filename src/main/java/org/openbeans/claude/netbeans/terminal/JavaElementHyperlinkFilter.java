package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.model.hyperlinks.HyperlinkFilter;
import com.jediterm.terminal.model.hyperlinks.LinkInfo;
import com.jediterm.terminal.model.hyperlinks.LinkResult;
import com.jediterm.terminal.model.hyperlinks.LinkResultItem;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns Java class and member names printed as inline code (e.g.
 * {@code Foo}, {@code Foo.bar()}, {@code Foo#bar}, {@code org.example.Foo})
 * into Ctrl+clickable links. The class is looked up on click.
 */
final class JavaElementHyperlinkFilter implements HyperlinkFilter {

    /**
     * Group 1: package with a trailing dot, 2: class, 3: members with their
     * separators.
     */
    private static final Pattern ELEMENT_PATTERN = Pattern.compile(
            "(?<![\\w./\\\\~$#-])((?:[a-z]\\w*\\.)+)?"
            + "([A-Z]\\w*[a-z]\\w*)"
            + "((?:(?:\\.|#|::|\\$)[A-Za-z_]\\w*)*)"
            + "(?:\\(\\)|(?![\\w/\\\\\u2026-]|(?:\\.|#|::?|\\$)\\w|\\.\\.\\.))");
    private static final Pattern SEPARATOR = Pattern.compile("\\.|#|::|\\$");

    private final RowCheck screenCheck;
    private final Navigator navigator;

    /**
     * Tells whether a range of a printed row is inline code.
     */
    @FunctionalInterface
    interface RowCheck {

        boolean isCode(String row, int start, int end);
    }

    /**
     * Opens a class or its member. The package is empty when it was not printed.
     */
    @FunctionalInterface
    interface Navigator {

        void open(String packageName, String className, List<String> members);
    }

    JavaElementHyperlinkFilter(RowCheck screenCheck, Navigator navigator) {
        this.screenCheck = screenCheck;
        this.navigator = navigator;
    }

    @Override
    public LinkResult apply(String line) {
        return apply(line, screenCheck);
    }

    LinkResult apply(String line, RowCheck check) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        Matcher matcher = ELEMENT_PATTERN.matcher(line);
        List<LinkResultItem> items = new ArrayList<>();
        while (matcher.find()) {
            String packageName = matcher.group(1) == null ? ""
                    : matcher.group(1).substring(0, matcher.group(1).length() - 1);
            String className = matcher.group(2);
            List<String> members = members(matcher.group(3));
            if (isFileName(matcher.group(), members) || !check.isCode(line, matcher.start(), matcher.end())) {
                continue;
            }
            LinkInfo info = new LinkInfo(() -> navigator.open(packageName, className, members));
            items.add(new LinkResultItem(matcher.start(), matcher.end(), info));
        }
        return items.isEmpty() ? null : new LinkResult(items);
    }

    private static List<String> members(String text) {
        return text.isEmpty() ? List.of()
                : SEPARATOR.splitAsStream(text).filter(member -> !member.isEmpty()).toList();
    }

    private static boolean isFileName(String text, List<String> members) {
        return !members.isEmpty()
                && FileNameHyperlinkFilter.EXTENSIONS.contains(members.get(members.size() - 1))
                && text.endsWith("." + members.get(members.size() - 1));
    }
}
