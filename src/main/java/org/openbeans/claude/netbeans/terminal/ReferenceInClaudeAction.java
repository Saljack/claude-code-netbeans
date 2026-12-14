package org.openbeans.claude.netbeans.terminal;

import java.awt.event.ActionEvent;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.text.Document;
import javax.swing.text.Element;
import org.netbeans.api.editor.EditorRegistry;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionReferences;
import org.openide.awt.ActionRegistration;
import org.openide.cookies.EditorCookie;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.loaders.DataObject;
import org.openide.loaders.DataShadow;
import org.openide.util.ContextAwareAction;
import org.openide.util.Lookup;
import org.openide.util.NbBundle;
import org.openide.util.Utilities;
import org.openide.windows.TopComponent;

/**
 * Drop {@code @<path>} references into the currently active Claude
 * Terminal tab, with {@code #L<from>-<to>} for lines selected in the editor. Resolves the file from the action context (project
 * tree, files view, favorites, editor popup) or falls back to whichever
 * file is currently focused in an editor. Paths are emitted relative to
 * the Claude session's cwd when the file is inside it, absolute
 * otherwise -- so Claude can locate the file either way.
 */
@ActionID(category = "Edit", id = "org.openbeans.claude.netbeans.terminal.ReferenceInClaude")
@ActionRegistration(displayName = "#CTL_ReferenceInClaude", lazy = false)
@ActionReferences({
    @ActionReference(path = "Menu/Tools", position = 1270),
    @ActionReference(path = "Editors/Popup", position = 1700),
    // Default keyboard shortcut: Ctrl+Alt+R (Cmd+Alt+R on Mac). The
    // "D-A-R" encoding is the NetBeans shortcut grammar -- D is the
    // platform default modifier (Ctrl on Linux/Win, Cmd on Mac), A is
    // Alt. Users can override via Tools -> Options -> Keymap.
    @ActionReference(path = "Shortcuts", name = "D-A-R")
})
public final class ReferenceInClaudeAction extends AbstractAction implements ContextAwareAction {

    private static final Logger LOGGER = Logger.getLogger(ReferenceInClaudeAction.class.getName());

    private final Lookup context;

    public ReferenceInClaudeAction() {
        this(Utilities.actionsGlobalContext());
    }

    private ReferenceInClaudeAction(Lookup context) {
        super(NbBundle.getMessage(ReferenceInClaudeAction.class, "CTL_ReferenceInClaude"));
        this.context = context;
        // Enabled if we have *something* to reference -- either a
        // resolvable selection or an editor with a file behind it.
        setEnabled(!resolveFiles(context).isEmpty() || activeEditorFile() != null);
    }

    @Override
    public Action createContextAwareInstance(Lookup actionContext) {
        return new ReferenceInClaudeAction(actionContext);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        List<File> files = resolveFiles(context);
        if (files.isEmpty()) {
            File active = activeEditorFile();
            if (active != null) {
                files = java.util.Collections.singletonList(active);
            }
        }
        if (files.isEmpty()) {
            return;
        }
        // Before the terminal is activated: the selection only counts while its editor is active.
        LineRange lines = files.size() == 1 ? editorSelection(files.get(0)) : null;
        ClaudeTerminalTopComponent tc = ClaudeTerminalTopComponent.findInstance();
        if (tc == null) {
            return;
        }
        if (!tc.isOpened()) {
            tc.open();
        }
        tc.requestActive();
        ClaudeTerminalSession session = tc.getCurrentSession();
        if (session == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        File cwd = session.getCwd();
        for (File f : files) {
            sb.append('@').append(toReferencePath(f, cwd));
            if (lines != null) {
                sb.append(lines.suffix());
            }
            sb.append(' ');
        }
        session.pasteText(sb.toString());
    }

    /** 1-based, inclusive lines of an editor selection. */
    record LineRange(int start, int end) {

        /** The CLI attaches just these lines for {@code @path#L4-6} or {@code @path#L8}. */
        String suffix() {
            return start == end ? "#L" + start : "#L" + start + "-" + end;
        }
    }

    /**
     * Lines selected in the active editor when it shows {@code file}, or
     * null. Only an action fired from that editor counts, not one from the
     * project tree while the editor happens to have a selection.
     */
    private static LineRange editorSelection(File file) {
        javax.swing.text.JTextComponent jtc = EditorRegistry.lastFocusedComponent();
        TopComponent activated = TopComponent.getRegistry().getActivated();
        File shown = jtc == null ? null : documentFile(jtc.getDocument());
        boolean inActivated = jtc != null && activated != null
                && javax.swing.SwingUtilities.isDescendingFrom(jtc, activated);
        LOGGER.log(Level.FINE, "Reference in Claude: file={0} editorFile={1} editorInActivated={2} selection={3}-{4}",
                new Object[]{file, shown, inActivated,
                    jtc == null ? -1 : jtc.getSelectionStart(), jtc == null ? -1 : jtc.getSelectionEnd()});
        // Multi-view editors (e.g. pom.xml) nest the text pane's TopComponent inside the activated one.
        if (!inActivated || !file.equals(shown)) {
            return null;
        }
        return lineRange(jtc.getDocument(), jtc.getSelectionStart(), jtc.getSelectionEnd());
    }

    private static File documentFile(Document doc) {
        Object source = doc == null ? null : doc.getProperty(Document.StreamDescriptionProperty);
        FileObject fo = source instanceof DataObject dob ? resolveOriginal(dob)
                : source instanceof FileObject f ? f : null;
        return fo == null ? null : FileUtil.toFile(fo);
    }

    /** Lines covered by the offsets, or null for an empty selection. */
    static LineRange lineRange(Document doc, int start, int end) {
        if (doc == null || start >= end) {
            return null;
        }
        Element root = doc.getDefaultRootElement();
        int first = root.getElementIndex(start);
        int last = root.getElementIndex(end);
        // A selection of whole lines ends at the start of the next line.
        if (last > first && root.getElement(last).getStartOffset() == end) {
            last--;
        }
        return new LineRange(first + 1, last + 1);
    }

    private static List<File> resolveFiles(Lookup context) {
        Set<File> seen = new LinkedHashSet<>();
        List<File> files = new ArrayList<>();
        for (DataObject dob : context.lookupAll(DataObject.class)) {
            addFile(resolveOriginal(dob), seen, files);
        }
        for (FileObject fo : context.lookupAll(FileObject.class)) {
            addFile(resolveOriginal(fo), seen, files);
        }
        return files;
    }

    private static void addFile(FileObject fo, Set<File> seen, List<File> files) {
        if (fo == null || fo.isFolder()) {
            return;
        }
        File f = FileUtil.toFile(fo);
        if (f != null && seen.add(f)) {
            files.add(f);
        }
    }

    /**
     * Dereference a Favorites {@code .shadow}, otherwise return the
     * primary file unchanged.
     */
    private static FileObject resolveOriginal(DataObject dob) {
        if (dob instanceof DataShadow) {
            DataObject orig = ((DataShadow) dob).getOriginal();
            if (orig != null) {
                return orig.getPrimaryFile();
            }
        }
        return dob.getPrimaryFile();
    }

    private static FileObject resolveOriginal(FileObject fo) {
        if (fo == null) {
            return null;
        }
        try {
            FileObject orig = DataShadow.findOriginal(fo);
            if (orig != null) {
                return orig;
            }
        } catch (java.io.IOException ignored) {
            // Not a shadow -- fall through.
        }
        return fo;
    }

    /**
     * The file behind the editor that currently has keyboard focus, if
     * any. Used when the action fires from the Tools menu or a keyboard
     * shortcut, where the Lookup may not carry the file directly.
     */
    private static File activeEditorFile() {
        javax.swing.text.JTextComponent jtc = EditorRegistry.lastFocusedComponent();
        if (jtc == null) {
            return null;
        }
        TopComponent host = (TopComponent) javax.swing.SwingUtilities.getAncestorOfClass(TopComponent.class, jtc);
        if (host == null) {
            return null;
        }
        DataObject dob = host.getLookup().lookup(DataObject.class);
        if (dob == null) {
            EditorCookie ec = host.getLookup().lookup(EditorCookie.class);
            if (ec != null && ec.getDocument() != null) {
                // Edge case: TopComponent has no DataObject -- skip.
                return null;
            }
        }
        if (dob == null) {
            return null;
        }
        FileObject fo = resolveOriginal(dob);
        return fo == null ? null : FileUtil.toFile(fo);
    }

    /**
     * Render {@code file} as a path suitable for pasting after
     * {@code @} into Claude. If {@code file} lives under {@code cwd},
     * use a relative path; otherwise use the absolute one. Backslashes
     * are normalised to forward slashes so the same code works on
     * platforms that disagree about separators.
     */
    static String toReferencePath(File file, File cwd) {
        String abs = file.getAbsolutePath();
        if (cwd != null) {
            String cwdPath = cwd.getAbsolutePath();
            if (!cwdPath.endsWith(File.separator)) {
                cwdPath = cwdPath + File.separator;
            }
            if (abs.startsWith(cwdPath)) {
                return abs.substring(cwdPath.length()).replace('\\', '/');
            }
            if (abs.equals(cwd.getAbsolutePath())) {
                return ".";
            }
        }
        return abs.replace('\\', '/');
    }
}
