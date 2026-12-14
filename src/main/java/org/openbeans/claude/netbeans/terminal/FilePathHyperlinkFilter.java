package org.openbeans.claude.netbeans.terminal;

import com.jediterm.terminal.model.hyperlinks.HyperlinkFilter;
import com.jediterm.terminal.model.hyperlinks.LinkInfo;
import com.jediterm.terminal.model.hyperlinks.LinkResult;
import com.jediterm.terminal.model.hyperlinks.LinkResultItem;
import com.jediterm.terminal.ui.TerminalAction;
import com.jediterm.terminal.ui.TerminalActionPresentation;
import com.jediterm.terminal.ui.hyperlinks.LinkInfoEx;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.openide.cookies.EditCookie;
import org.openide.cookies.LineCookie;
import org.openide.cookies.OpenCookie;
import org.openide.cookies.ViewCookie;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.loaders.DataObject;
import org.openide.text.Line;
import org.openide.util.RequestProcessor;

/**
 * Turns file paths printed in the terminal into Ctrl+clickable links that
 * open the file in the NetBeans editor. Matches both absolute paths
 * (e.g. {@code /usr/local/...}) and project-relative paths
 * (e.g. {@code src/main/java/.../Foo.java}); the relative ones are
 * resolved against the terminal session's cwd. Supports the standard
 * {@code path:line[:col]} suffix from compilers and grep-style tools, and
 * a {@code path:start-end} line range, which opens at its first line.
 */
final class FilePathHyperlinkFilter implements HyperlinkFilter {

    private static final Logger LOGGER = Logger.getLogger(FilePathHyperlinkFilter.class.getName());
    private static final RequestProcessor RP = new RequestProcessor("ClaudeTerminalHyperlink", 2, true);

    /**
     * A path-like token: at least one slash-separated segment ending in a
     * filename. Allows leading {@code /} (absolute) or a plain segment
     * (relative). The terminator class deliberately excludes characters
     * that commonly bracket file paths in CLI output -- parens, quotes,
     * commas, whitespace -- so {@code Update(src/.../Foo.java)} matches
     * the inner path cleanly. We require an existing file on disk before
     * actually turning it into a hyperlink, which filters out random
     * slash-bearing tokens.
     */
    private static final Pattern PATH_PATTERN = Pattern.compile(
            "((?:/|(?<![\\w./-]))[\\w./~-][\\w./~-]*/[\\w./~-]+)(?::(\\d+)(?::(\\d+)|-\\d+)?)?");

    private final File cwd;

    FilePathHyperlinkFilter(File cwd) {
        this.cwd = cwd;
    }

    @Override
    public LinkResult apply(String line) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        Matcher matcher = PATH_PATTERN.matcher(line);
        List<LinkResultItem> items = null;
        while (matcher.find()) {
            String pathToken = matcher.group(1);
            File file = resolve(pathToken);
            if (file == null || !file.isFile()) {
                continue;
            }
            int lineNumber = parseIntOrMinusOne(matcher.group(2));
            File fileRef = file;
            LinkInfo info = buildLinkInfo(fileRef, lineNumber);
            if (items == null) {
                items = new ArrayList<>();
            }
            items.add(new LinkResultItem(matcher.start(), matcher.end(), info));
        }
        return items == null ? null : new LinkResult(items);
    }

    private File resolve(String pathToken) {
        if (pathToken == null || pathToken.isEmpty()) {
            return null;
        }
        if (pathToken.startsWith("~/")) {
            return new File(System.getProperty("user.home"), pathToken.substring(2));
        }
        File f = new File(pathToken);
        if (f.isAbsolute()) {
            return f;
        }
        if (cwd != null) {
            return new File(cwd, pathToken);
        }
        return f;
    }

    /**
     * Builds a {@link LinkInfo} backed by JediTerm's {@code LinkInfoEx}
     * so we can attach a right-click popup. Left/Ctrl-click runs the
     * NetBeans-editor opener; right-click shows the popup with extra
     * actions like "Open in system app" (handy for files NetBeans
     * doesn't know how to open as text, e.g. {@code .nbattrs}).
     */
    private static LinkInfo buildLinkInfo(File file, int lineNumber) {
        boolean markdown = MarkdownPreview.isMarkdown(file);
        LinkInfoEx.PopupMenuGroupProvider popup = mouseEvent -> {
            java.util.List<TerminalAction> actions = new java.util.ArrayList<>();
            if (markdown) {
                actions.add(new TerminalAction(
                        new TerminalActionPresentation("Open Markdown preview", java.util.Collections.emptyList()),
                        keyEvent -> {
                            MarkdownPreview.open(file);
                            return true;
                        }));
            }
            actions.add(new TerminalAction(
                    new TerminalActionPresentation("Open in NetBeans editor", java.util.Collections.emptyList()),
                    keyEvent -> {
                        openInEditor(file, lineNumber);
                        return true;
                    }));
            actions.add(new TerminalAction(
                    new TerminalActionPresentation("Open in system app", java.util.Collections.emptyList()),
                    keyEvent -> {
                        openInSystemApp(file);
                        return true;
                    }));
            actions.add(new TerminalAction(
                    new TerminalActionPresentation("Copy path", java.util.Collections.emptyList()),
                    keyEvent -> {
                        copyToClipboard(file.getAbsolutePath());
                        return true;
                    }));
            return actions;
        };
        return new LinkInfoEx.Builder()
                .setNavigateCallback(() -> {
                    if (markdown && lineNumber <= 0) {
                        MarkdownPreview.open(file);
                    } else {
                        openInEditor(file, lineNumber);
                    }
                })
                .setPopupMenuGroupProvider(popup)
                .build();
    }

    /** Hand the file off to the OS's default application for that type. */
    private static void openInSystemApp(File file) {
        RP.post(() -> {
            try {
                if (java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().open(file);
                } else {
                    LOGGER.log(Level.WARNING, "java.awt.Desktop not supported; cannot open {0}", file);
                }
            } catch (Exception ex) {
                LOGGER.log(Level.WARNING, "Desktop.open failed for " + file, ex);
            }
        });
    }

    private static void copyToClipboard(String text) {
        try {
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new java.awt.datatransfer.StringSelection(text), null);
        } catch (Exception ex) {
            LOGGER.log(Level.FINE, "Clipboard copy failed", ex);
        }
    }

    private static int parseIntOrMinusOne(String s) {
        if (s == null) {
            return -1;
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    static void openInEditor(File file, int lineNumber) {
        RP.post(() -> {
            try {
                FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(file));
                if (fo == null) {
                    LOGGER.log(Level.FINE, "No FileObject for terminal hyperlink {0}", file);
                    return;
                }
                Runnable opener = editorOpener(DataObject.find(fo), lineNumber);
                if (opener == null) {
                    LOGGER.log(Level.INFO, "No Open/Edit/View cookie for {0}; use right-click -> Open in system app", file);
                    return;
                }
                SwingUtilities.invokeLater(() -> {
                    try {
                        opener.run();
                    } catch (RuntimeException ex) {
                        LOGGER.log(Level.WARNING, "Failed to open file from terminal link: " + file, ex);
                    }
                });
            } catch (Exception ex) {
                LOGGER.log(Level.WARNING, "Failed to open file from terminal link: " + file, ex);
            }
        });
    }

    /**
     * Picks how to open the file: at the line, else via OpenCookie, EditCookie
     * or ViewCookie (special files like {@code .nbattrs} sometimes only expose
     * the latter two). The returned action must run on the EDT.
     */
    private static Runnable editorOpener(DataObject dob, int lineNumber) {
        if (lineNumber > 0) {
            LineCookie lc = dob.getLookup().lookup(LineCookie.class);
            Line.Set lineSet = lc == null ? null : lc.getLineSet();
            Line target = lineSet == null ? null : lineSet.getCurrent(lineNumber - 1);
            if (target != null) {
                return () -> target.show(Line.ShowOpenType.OPEN, Line.ShowVisibilityType.FOCUS);
            }
        }
        OpenCookie oc = dob.getLookup().lookup(OpenCookie.class);
        if (oc != null) {
            return oc::open;
        }
        EditCookie ec = dob.getLookup().lookup(EditCookie.class);
        if (ec != null) {
            return ec::edit;
        }
        ViewCookie vc = dob.getLookup().lookup(ViewCookie.class);
        return vc == null ? null : vc::view;
    }
}
