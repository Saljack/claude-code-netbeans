package org.openbeans.claude.netbeans.terminal;

import java.io.File;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.netbeans.core.api.multiview.MultiViewHandler;
import org.netbeans.core.api.multiview.MultiViewPerspective;
import org.netbeans.core.api.multiview.MultiViews;
import org.openide.cookies.OpenCookie;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.loaders.DataObject;
import org.openide.util.RequestProcessor;
import org.openide.windows.TopComponent;

/**
 * Opens Markdown files in the Preview view of NetBeans' own Markdown
 * editor (NetBeans 29+), which re-renders as the file changes.
 */
final class MarkdownPreview {

    private static final Logger LOGGER = Logger.getLogger(MarkdownPreview.class.getName());
    private static final RequestProcessor RP = new RequestProcessor("MarkdownPreview", 1);

    /** Preferred id of the Preview view registered by the Markdown module. */
    static final String VIEWER_ID = "MarkdownViewer";

    private static final int FIND_ATTEMPTS = 20;
    private static final int FIND_DELAY_MS = 100;

    private MarkdownPreview() {
    }

    static boolean isMarkdown(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".md") || name.endsWith(".markdown");
    }

    /** Opens the file (or its existing tab) and switches it to the Preview view. */
    static void open(File file) {
        open(file, true);
    }

    /** Whether an editor tab for the file is open. Call on the EDT. */
    static boolean isOpen(File file) {
        return findEditor(file) != null;
    }

    /** The open editor tab of the file, or null. Call on the EDT. */
    static TopComponent findEditor(File file) {
        File target = FileUtil.normalizeFile(file);
        for (TopComponent tc : TopComponent.getRegistry().getOpened()) {
            DataObject dob = tc.getLookup().lookup(DataObject.class);
            if (dob != null && target.equals(FileUtil.toFile(dob.getPrimaryFile()))) {
                return tc;
            }
        }
        return null;
    }

    /**
     * Opens the file in the Preview view; with {@code activate} false the
     * window that had focus gets it back, so typing is not interrupted.
     */
    static void open(File file, boolean activate) {
        RP.post(() -> {
            try {
                FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(file));
                if (fo == null) {
                    LOGGER.log(Level.FINE, "No FileObject for {0}", file);
                    return;
                }
                DataObject dob = DataObject.find(fo);
                OpenCookie open = dob.getLookup().lookup(OpenCookie.class);
                if (open == null) {
                    LOGGER.log(Level.FINE, "No OpenCookie for {0}", file);
                    return;
                }
                SwingUtilities.invokeLater(() -> {
                    TopComponent previous = activate ? null : TopComponent.getRegistry().getActivated();
                    open.open();
                    showPreview(dob, previous, FIND_ATTEMPTS);
                });
            } catch (Exception ex) {
                LOGGER.log(Level.WARNING, "Cannot open Markdown preview for " + file, ex);
            }
        });
    }

    /** The editor tab may appear a moment after open(); retry briefly. */
    private static void showPreview(DataObject dob, TopComponent restoreFocus, int attempts) {
        for (TopComponent tc : TopComponent.getRegistry().getOpened()) {
            if (tc.getLookup().lookup(DataObject.class) != dob) {
                continue;
            }
            MultiViewHandler handler = MultiViews.findMultiViewHandler(tc);
            if (handler == null) {
                continue;
            }
            for (MultiViewPerspective perspective : handler.getPerspectives()) {
                if (VIEWER_ID.equals(perspective.preferredID())) {
                    if (restoreFocus == null) {
                        tc.requestActive();
                        handler.requestActive(perspective);
                    } else {
                        handler.requestVisible(perspective);
                        tc.requestVisible();
                        if (restoreFocus.isOpened()) {
                            restoreFocus.requestActive();
                        }
                    }
                    return;
                }
            }
        }
        if (attempts > 1) {
            Timer retry = new Timer(FIND_DELAY_MS, e -> showPreview(dob, restoreFocus, attempts - 1));
            retry.setRepeats(false);
            retry.start();
        } else {
            LOGGER.log(Level.FINE, "No Markdown preview view for {0}", dob.getPrimaryFile());
        }
    }
}
