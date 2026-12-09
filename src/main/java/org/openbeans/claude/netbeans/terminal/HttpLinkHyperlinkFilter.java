package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.model.hyperlinks.HyperlinkFilter;
import com.jediterm.terminal.model.hyperlinks.LinkInfo;
import com.jediterm.terminal.model.hyperlinks.LinkResult;
import com.jediterm.terminal.model.hyperlinks.LinkResultItem;
import com.jediterm.terminal.ui.TerminalAction;
import com.jediterm.terminal.ui.TerminalActionPresentation;
import com.jediterm.terminal.ui.hyperlinks.LinkInfoEx;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openide.awt.HtmlBrowser;

/**
 * Recognises http/https URLs in terminal output and turns them into
 * Ctrl+clickable hyperlinks that open in the system browser via
 * NetBeans' {@link HtmlBrowser.URLDisplayer}. Right-click offers
 * "Open in browser" and "Copy link".
 */
final class HttpLinkHyperlinkFilter implements HyperlinkFilter {

    private static final Logger LOGGER = Logger.getLogger(HttpLinkHyperlinkFilter.class.getName());

    /**
     * Conservative URL pattern. Matches {@code http://} or {@code https://}
     * followed by any URL-safe characters. We strip common trailing
     * punctuation afterwards because URLs often appear in prose like
     * "see https://example.com." where the dot is sentence punctuation,
     * not part of the URL.
     */
    private static final Pattern URL_PATTERN = Pattern.compile(
            "https?://[\\w._~!$&'*+,;=:@/?#%-]+");

    @Override
    public LinkResult apply(String line) {
        if (line == null || line.length() < 8 /* min "http://" length */) {
            return null;
        }
        Matcher matcher = URL_PATTERN.matcher(line);
        List<LinkResultItem> items = null;
        while (matcher.find()) {
            String raw = matcher.group();
            String url = stripTrailingPunctuation(raw);
            if (url.length() < 8) {
                continue;
            }
            URI parsed;
            try {
                parsed = URI.create(url);
            } catch (IllegalArgumentException ex) {
                continue;
            }
            int start = matcher.start();
            int end = start + url.length();
            LinkInfo info = buildLinkInfo(parsed, url);
            if (items == null) {
                items = new ArrayList<>();
            }
            items.add(new LinkResultItem(start, end, info));
        }
        return items == null ? null : new LinkResult(items);
    }

    private static LinkInfo buildLinkInfo(URI uri, String url) {
        LinkInfoEx.PopupMenuGroupProvider popup = mouseEvent -> List.of(
                new TerminalAction(
                        new TerminalActionPresentation("Open in browser", Collections.emptyList()),
                        keyEvent -> {
                            openInBrowser(uri);
                            return true;
                        }),
                new TerminalAction(
                        new TerminalActionPresentation("Copy link", Collections.emptyList()),
                        keyEvent -> {
                            copyToClipboard(url);
                            return true;
                        }));
        return new LinkInfoEx.Builder()
                .setNavigateCallback(() -> openInBrowser(uri))
                .setPopupMenuGroupProvider(popup)
                .build();
    }

    private static String stripTrailingPunctuation(String url) {
        int i = url.length();
        while (i > 0) {
            char c = url.charAt(i - 1);
            if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!'
                    || c == '?' || c == ')' || c == ']' || c == '}' || c == '>'
                    || c == '\'' || c == '"') {
                i--;
            } else {
                break;
            }
        }
        return url.substring(0, i);
    }

    private static void openInBrowser(URI uri) {
        try {
            HtmlBrowser.URLDisplayer.getDefault().showURL(uri.toURL());
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to open URL: " + uri, ex);
        }
    }

    private static void copyToClipboard(String text) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(text), null);
        } catch (Exception ex) {
            LOGGER.log(Level.FINE, "Clipboard copy failed", ex);
        }
    }
}
