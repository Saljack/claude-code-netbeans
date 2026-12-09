package org.openbeans.claude.netbeans.tools;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.netbeans.api.diff.StreamSource;
import org.openbeans.claude.netbeans.EditorUtils;
import org.openbeans.claude.netbeans.NbUtils;
import java.util.ArrayList;
import java.util.List;
import org.openbeans.claude.netbeans.tools.params.OpenDiffParams;
import org.openbeans.claude.netbeans.tools.params.OpenDiffResult;
import org.openbeans.claude.netbeans.tools.params.Content;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.windows.TopComponent;
import org.openide.windows.WindowManager;
import org.openide.util.RequestProcessor;
import javax.swing.SwingUtilities;

/**
 * Tool to open a git diff for the file.
 */
public class OpenDiff implements Tool<OpenDiffParams, AsyncResponse<OpenDiffResult>> {

    private static final Logger LOGGER = Logger.getLogger(OpenDiff.class.getName());

    /**
     * Builds diff views off the EDT. {@code DiffController.createEnhanced}
     * constructs an {@code EditableDiffView}, whose constructor calls
     * {@code EditorCookie.openDocument()} on the CALLING thread (only its
     * Swing setup is marshalled to the EDT internally). Doing that on the
     * EDT engages the Parsing API and freezes the whole IDE, so we run it
     * here instead. Single-threaded: diffs are cheap and serializing them
     * keeps ordering predictable.
     */
    private static final RequestProcessor RP = new RequestProcessor("ClaudeOpenDiff", 1);

    @Override
    public String getName() {
        return "openDiff";
    }

    @Override
    public String getDescription() {
        return "Open a git diff for the file";
    }

    @Override
    public Class<OpenDiffParams> getParameterClass() {
        return OpenDiffParams.class;
    }

    private AsyncResponse<OpenDiffResult> createAsyncResponse(OpenDiffResult o) {
        return new AsyncResponse<OpenDiffResult>() {
            @Override
            public void setHandler(AsyncHandler<OpenDiffResult> handler) {
                handler.sendResponse(o);
            }
        };
    }

    private OpenDiffResult createErrorResult(String message) {
        List<Content> contentList = new ArrayList<>();
        Content content = new Content("text", message);
        contentList.add(content);
        return new OpenDiffResult(contentList);
    }

    @Override
    public AsyncResponse<OpenDiffResult> run(OpenDiffParams params) throws Exception {
        String oldFilePath = params.getOldFilePath();
        String newFilePath = params.getNewFilePath();
        String newFileContents = params.getNewFileContents();
        String tabName = params.getTabName();

        try {
            // Track if we're using the current editor for defaults
            boolean usingCurrentEditor = false;
            String currentEditorPath = null;
            String currentEditorContent = null;

            // If paths are not provided, use current active editor
            String finalOldFilePath;
            String finalNewFilePath;
            if (oldFilePath == null || newFilePath == null) {
                currentEditorPath = EditorUtils.getCurrentEditorFilePath();
                if (currentEditorPath == null) {
                    return createAsyncResponse(createErrorResult("No active editor found. Please specify file paths or open a file in the editor."));
                }
                usingCurrentEditor = true;
                currentEditorContent = EditorUtils.getCurrentEditorContent(); // Get the buffer content with unsaved changes
                finalOldFilePath = (oldFilePath == null) ? currentEditorPath : oldFilePath;
                finalNewFilePath = (newFilePath == null) ? currentEditorPath : newFilePath;
            } else {
                finalOldFilePath = oldFilePath;
                finalNewFilePath = newFilePath;
            }

            // Security check: Only allow diffing files within open project directories
            if (!NbUtils.isPathWithinOpenProjects(finalOldFilePath)) {
                throw new SecurityException("File access denied: old_file_path is not within any open project directory: " + finalOldFilePath);
            }
            if (!NbUtils.isPathWithinOpenProjects(finalNewFilePath)) {
                throw new SecurityException("File access denied: new_file_path is not within any open project directory: " + finalNewFilePath);
            }

            // Read the old file content. A missing old file is NOT an
            // error: when Claude creates a brand-new file it calls
            // openDiff with old_file_path and new_file_path both pointing
            // at the not-yet-existing file. Show an empty original side
            // so the whole file reads as one addition.
            final File oldFile = new File(finalOldFilePath);
            final boolean newFileCreation;
            final String oldFileContents;

            // If old file is the current editor and we're using it as default, use the editor buffer content
            if (usingCurrentEditor && oldFilePath == null && finalOldFilePath.equals(currentEditorPath) && currentEditorContent != null) {
                oldFileContents = currentEditorContent;
                newFileCreation = false;
            } else if (!oldFile.exists()) {
                LOGGER.info("Old file does not exist, showing new-file diff: " + finalOldFilePath);
                oldFileContents = "";
                newFileCreation = true;
            } else {
                // Otherwise read from disk
                newFileCreation = false;
                try {
                    oldFileContents = Files.readString(oldFile.toPath(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    LOGGER.log(Level.WARNING, "Failed to read old file for diff: " + finalOldFilePath, e);
                    return createAsyncResponse(createErrorResult("Failed to read old file: " + e.getMessage()));
                }
            }

            // If new file contents not provided, determine how to get them
            final String finalNewFileContents;
            if (newFileContents == null) {
                // If new file is the current editor and we're using it as default, use the editor buffer content
                if (usingCurrentEditor && newFilePath == null && finalNewFilePath.equals(currentEditorPath) && currentEditorContent != null) {
                    finalNewFileContents = currentEditorContent;
                } else {
                    // Otherwise read from disk
                    File newFile = new File(finalNewFilePath);
                    if (!newFile.exists()) {
                        LOGGER.warning("New file does not exist for diff: " + finalNewFilePath);
                        return createAsyncResponse(createErrorResult("New file does not exist: " + finalNewFilePath));
                    }
                    try {
                        finalNewFileContents = Files.readString(newFile.toPath(), StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        LOGGER.log(Level.WARNING, "Failed to read new file for diff: " + finalNewFilePath, e);
                        return createAsyncResponse(createErrorResult("Failed to read new file: " + e.getMessage()));
                    }
                }
            } else {
                finalNewFileContents = newFileContents;
            }

            // Resolve the file's MIME type via NetBeans so the DiffView can
            // pick the right syntax-highlighting EditorKit (java, python,
            // xml, ...). Both sides of the diff use the same MIME type --
            // it's the same logical file -- so the highlighting matches.
            final String diffMimeType = resolveMimeType(oldFile, finalNewFilePath);

            // Parser-driven coloring (all of YAML's colors, semantic Java
            // types) ONLY runs on file-backed documents -- a pure Reader
            // source stays at lexer-level coloring, which for YAML is
            // nothing. NetBeans' own git diff has the same constraint and
            // solves it by materializing the HEAD revision into a cache
            // file on disk (VersionsCache); we do the same for every diff
            // side that isn't already a real file on disk. The temp files
            // are deleted when the diff tab closes.
            final List<File> tempFiles = new ArrayList<>();

            // OLD side: prefer the File-based StreamSource factory when
            // the on-disk content matches what we're showing, and put the
            // real FileObject into the source's Lookup (the factory's own
            // Lookup is EMPTY; with the FileObject present, the DiffView
            // calls EditorCookie.openDocument() and shares the file's real
            // editor document). When we're showing the unsaved editor
            // buffer instead -- the File would have different bytes than
            // oldFileContents -- materialize the buffer to a temp file.
            // Marked editable: EditableDiffView only builds its full
            // editor panes (instead of plain text areas) when one side is
            // editable; createWriter is overridden to a no-op so
            // accidental edits in the diff aren't flushed back to disk.
            boolean oldFromDisk = !(usingCurrentEditor && oldFilePath == null
                    && finalOldFilePath.equals(currentEditorPath) && currentEditorContent != null);
            StreamSource oldSource = null;
            String oldSourceName = oldFile.getName() + (newFileCreation ? " (new file)" : " (original)");
            if (oldFromDisk && oldFile.exists()) {
                FileObject oldFo = FileUtil.toFileObject(FileUtil.normalizeFile(oldFile));
                oldSource = new DelegatingStreamSource(
                        StreamSource.createSource(
                                oldSourceName,
                                finalOldFilePath,
                                diffMimeType,
                                oldFile),
                        oldFo,
                        true);
            } else {
                oldSource = materializedSource(oldSourceName, finalOldFilePath,
                        diffMimeType, oldFileContents, true, tempFiles);
            }
            if (oldSource == null) {
                oldSource = StreamSource.createSource(
                        oldSourceName,
                        finalOldFilePath,
                        diffMimeType,
                        new StringReader(oldFileContents));
            }

            // NEW side: the proposed content only exists in memory --
            // always materialize it. Falls back to the plain Reader source
            // (lexer-only highlighting) if the temp file cannot be created.
            String newSourceName = new File(finalNewFilePath).getName() + " (modified)";
            StreamSource newSource = materializedSource(newSourceName, finalNewFilePath,
                    diffMimeType, finalNewFileContents, false, tempFiles);
            if (newSource == null) {
                newSource = StreamSource.createSource(
                        newSourceName,
                        finalNewFilePath,
                        diffMimeType,
                        new StringReader(finalNewFileContents));
            }

            // Use DiffController.createEnhanced -- the same factory the
            // NetBeans Versioning module uses for the git-commit diff. It
            // wires the editable side up to a real CloneableEditor and
            // engages the full editor pipeline (semantic highlighting:
            // types, methods, fields, error layer) rather than just the
            // EditorKit lexer.
            //
            // createEnhanced builds an EditableDiffView whose constructor
            // calls EditorCookie.openDocument() on the CALLING thread. We
            // are on the EDT here (handleToolsCall dispatches every tool
            // via Mutex.EVENT), and opening a document on the EDT engages
            // the Parsing API -- which hands work back to the EDT -- so
            // building the controller here freezes the whole IDE (and the
            // embedded terminal). Defer construction to a RequestProcessor
            // thread; only the UI assembly runs back on the EDT.
            final String diffTabName = tabName != null ? tabName
                    : "Diff: " + oldFile.getName() + " vs " + new File(finalNewFilePath).getName();
            // Capture the TC that was active when the diff was requested --
            // typically the Claude Terminal tab that originated the call.
            // We restore focus to it after approve/decline so the user
            // lands back in the conversation instead of in the diff editor.
            final TopComponent previouslyActive = WindowManager.getDefault().getRegistry().getActivated();
            final StreamSource finalOldSource = oldSource;
            final StreamSource finalNewSource = newSource;
            final String finalOldContents = oldFileContents;
            final String finalMimeType = diffMimeType;

            return new AsyncResponse<OpenDiffResult>() {
                @Override
                public void setHandler(AsyncHandler<OpenDiffResult> handler) {
                    LOGGER.info("Registering async handler for diff tab: " + diffTabName);
                    DiffTabTracker.register(diffTabName, handler);
                    RP.post(() -> {
                        org.netbeans.api.diff.DiffController diffController;
                        try {
                            diffController = org.netbeans.api.diff.DiffController
                                    .createEnhanced(finalOldSource, finalNewSource);
                        } catch (IOException | RuntimeException ex) {
                            LOGGER.log(Level.WARNING, "Error creating diff view", ex);
                            failDiff(diffTabName, handler, "Error creating diff: " + ex.getMessage(), tempFiles);
                            return;
                        }
                        if (diffController == null) {
                            LOGGER.warning("Failed to create diff controller - createEnhanced returned null");
                            failDiff(diffTabName, handler, "Failed to create diff view", tempFiles);
                            return;
                        }
                        final org.netbeans.api.diff.DiffController controller = diffController;
                        SwingUtilities.invokeLater(() -> openDiffTab(
                                controller, diffTabName, previouslyActive, tempFiles,
                                finalNewFileContents, finalOldContents, finalOldFilePath, finalMimeType));
                    });
                }
            };

        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error opening diff", e);
            return createAsyncResponse(createErrorResult("Error opening diff: " + e.getMessage()));
        }
    }

    /**
     * Resolves a pending diff with an error result when the view could
     * not be built, and drops the temp files that would otherwise have
     * been cleaned up by the diff tab's {@code componentClosed} (which
     * never runs because the tab never opened).
     */
    private static void failDiff(String tabName, AsyncHandler<OpenDiffResult> handler,
            String message, List<File> tempFiles) {
        DiffTabTracker.remove(tabName);
        for (File tempFile : tempFiles) {
            if (!tempFile.delete()) {
                tempFile.deleteOnExit();
            }
        }
        List<Content> contentList = new ArrayList<>();
        contentList.add(new Content("text", message));
        handler.sendResponse(new OpenDiffResult(contentList));
    }

    /**
     * Assembles the diff TopComponent (button bar + diff view) and opens
     * it. Must run on the EDT; the {@link org.netbeans.api.diff.DiffController}
     * has already been built off-EDT by {@link #run}.
     */
    private static void openDiffTab(org.netbeans.api.diff.DiffController diffController,
            String diffTabName, TopComponent previouslyActive, List<File> tempFiles,
            String finalNewFileContents, String oldFileContents, String finalOldFilePath,
            String diffMimeType) {
                        // Wrap the diff view in a TopComponent (recommended pattern)
                        final String finalDiffTabName = diffTabName;
                        TopComponent diffTC = new TopComponent() {
                            @Override
                            protected void componentClosed() {
                                super.componentClosed();
                                // Drop the temp files backing the diff
                                // sides' editor documents once the diff tab
                                // is gone (approve, decline or plain close).
                                for (File tempFile : tempFiles) {
                                    if (!tempFile.delete()) {
                                        tempFile.deleteOnExit();
                                    }
                                }
                            }
                        };
                        diffTC.setDisplayName(diffTabName);
                        diffTC.setLayout(new java.awt.BorderLayout());

                        // Approve button. Use a dedicated JPanel (not the
                        // diffView's JToolBar) because the editable diff
                        // view's toolbar swallows clicks on buttons we add
                        // to it. Use NetBeans' built-in OK / cancel icons
                        // (same ones the Javadoc / refactoring modules use)
                        // for visual consistency; fall back to coloured
                        // text if those resources aren't available.
                        javax.swing.Icon approveIcon = org.openide.util.ImageUtilities.loadImageIcon(
                                "org/netbeans/modules/javadoc/comments/resources/ok.svg", false);
                        javax.swing.JButton approveButton = (approveIcon != null)
                                ? new javax.swing.JButton("Approve", approveIcon)
                                : new javax.swing.JButton("Approve");
                        approveButton.setToolTipText("Approve and apply this diff");
                        approveButton.addActionListener(e -> {
                            LOGGER.info("Diff approved: " + finalDiffTabName);

                            //NOTE: While the message says FILE_SAVED, the IDE does not need to save it. Claude will want to write to it.
                            // If needed, we could also do it via
                            //
                            //    FileObject fo = FileUtil.toFileObject(file);
                            //    DataObject dao = DataObject.find(fo);
                            //    EditorCookie ec = dao.getLookup().lookup(EditorCookie.class);
                            //    StyledDocument doc = ec.openDocument();
                            //    doc.remove(0, doc.getLength());
                            //    doc.insertString(0, content, null);
                            //    SaveCookie save = dao.getLookup().lookup(SaveCookie.class);
                            //    save.save();
                            // but then Claude actually gets confused:
                            //    > Error: File has been unexpectedly modified. Read it again before attempting to write it.

                            List<Content> contentList = new ArrayList<>();
                            contentList.add(new Content("text", "FILE_SAVED"));
                            contentList.add(new Content("text", finalNewFileContents));
                            OpenDiffResult result = new OpenDiffResult(contentList);

                            // setResponse consumes the handler so the
                            // subsequent close() does not also fire
                            // DIFF_REJECTED via the close listener.
                            DiffTabTracker.setResponse(finalDiffTabName, result);
                            diffTC.close();
                            restoreFocusTo(previouslyActive, diffTC);
                        });

                        // Decline: just close the tab; the PROP_TC_CLOSED
                        // listener in NetBeansMCPHandler turns that into a
                        // DIFF_REJECTED response to Claude.
                        javax.swing.Icon declineIcon = org.openide.util.ImageUtilities.loadImageIcon(
                                "org/netbeans/modules/refactoring/java/resources/cancel.svg", false);
                        javax.swing.JButton declineButton = (declineIcon != null)
                                ? new javax.swing.JButton("Decline", declineIcon)
                                : new javax.swing.JButton("Decline");
                        declineButton.setToolTipText("Reject this diff and close the tab");
                        declineButton.addActionListener(e -> {
                            LOGGER.info("Diff declined: " + finalDiffTabName);
                            diffTC.close();
                            restoreFocusTo(previouslyActive, diffTC);
                        });

                        // "Open in editor" jumps straight to the first
                        // changed line in the source file, in case the
                        // user wants to look at it in the real editor
                        // before deciding. Doesn't approve or decline --
                        // the diff stays open for the user's choice.
                        final String openFileContents = oldFileContents;
                        final String openNewContents = finalNewFileContents;
                        final String openFilePath = finalOldFilePath;
                        javax.swing.Icon openIcon = org.openide.util.ImageUtilities.loadImageIcon(
                                "org/netbeans/modules/editor/completion/resources/open_source_in_editor.svg", false);
                        javax.swing.JButton openInEditorButton = (openIcon != null)
                                ? new javax.swing.JButton("Open in editor", openIcon)
                                : new javax.swing.JButton("↗ Open in editor");
                        openInEditorButton.setToolTipText("Open the original file at the first changed line");
                        openInEditorButton.addActionListener(e -> {
                            int line = firstChangedLine(openFileContents, openNewContents);
                            openFileAtLine(openFilePath, line);
                        });

                        // Previous/next change navigation. Drives the
                        // DiffController.setLocation API used by the
                        // git-commit diff toolbar; we just build our own
                        // buttons because we're not reusing the diff
                        // view's own JToolBar (it was swallowing clicks).
                        org.netbeans.api.diff.DiffController controllerForNav = diffController;
                        // Reuse the diff module's own next/prev icons so
                        // these buttons look identical to the ones in
                        // NetBeans' git-commit diff toolbar.
                        javax.swing.Icon prevIcon = org.openide.util.ImageUtilities.loadImageIcon(
                                "org/netbeans/modules/diff/builtin/visualizer/editable/diff-prev.png", false);
                        javax.swing.Icon nextIcon = org.openide.util.ImageUtilities.loadImageIcon(
                                "org/netbeans/modules/diff/builtin/visualizer/editable/diff-next.png", false);
                        javax.swing.JButton prevDiffButton = (prevIcon != null)
                                ? new javax.swing.JButton(prevIcon)
                                : new javax.swing.JButton("▲");
                        prevDiffButton.setToolTipText("Previous change");
                        prevDiffButton.addActionListener(e -> jumpToDifference(controllerForNav, -1));
                        javax.swing.JButton nextDiffButton = (nextIcon != null)
                                ? new javax.swing.JButton(nextIcon)
                                : new javax.swing.JButton("▼");
                        nextDiffButton.setToolTipText("Next change");
                        nextDiffButton.addActionListener(e -> jumpToDifference(controllerForNav, +1));

                        javax.swing.JPanel buttonBar = new javax.swing.JPanel(
                                new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 8, 4));
                        buttonBar.add(approveButton);
                        buttonBar.add(declineButton);
                        buttonBar.add(openInEditorButton);
                        buttonBar.add(prevDiffButton);
                        buttonBar.add(nextDiffButton);
                        diffTC.add(buttonBar, java.awt.BorderLayout.SOUTH);

                        diffTC.add(diffController.getJComponent(), java.awt.BorderLayout.CENTER);

                        // Left/Right arrow keys swap focus between the two
                        // buttons. Tab/Shift+Tab traversal works for free
                        // because Approve is added first to the FlowLayout.
                        // Enter triggers a focused JButton via the standard
                        // BasicButtonUI binding ("pressed"), so we don't
                        // need to bind it manually.
                        bindFocusShortcut(approveButton, "RIGHT", declineButton);
                        bindFocusShortcut(declineButton, "LEFT", approveButton);

                        // Open the TopComponent on the EDT (Event Dispatch Thread)
                        SwingUtilities.invokeLater(() -> {
                            diffTC.open();
                            diffTC.requestActive();
                            // Steal focus back from the diff editor panes
                            // onto Approve so the user can hit Enter to
                            // accept (or arrow-Right + Enter to decline)
                            // without reaching for the mouse. Nested
                            // invokeLater because requestActive ends with
                            // its own focus assignment.
                            SwingUtilities.invokeLater(approveButton::requestFocusInWindow);
                            kickSemanticHighlighting(diffTC, approveButton, diffMimeType, oldFileContents.isEmpty());
                        });
    }

    /**
     * Materializes in-memory diff content into a temp file in the system
     * temp directory -- the same approach NetBeans' git module uses when
     * it materializes the HEAD revision into a cache file -- and wraps it
     * in a StreamSource whose Lookup exposes the temp FileObject. Only
     * file-backed documents get parser-driven syntax highlighting (YAML
     * keys, semantic Java colors), so this is what makes in-memory sides
     * colorful. The temp file keeps the original file's extension so the
     * MIME resolution matches, and is registered in {@code tempFiles} for
     * deletion when the diff tab closes.
     *
     * @return the source, or null if the temp file could not be created
     *         (callers fall back to a plain Reader source)
     */
    private static StreamSource materializedSource(String name, String title, String mimeType,
            String contents, boolean editable, List<File> tempFiles) {
        try {
            String fileName = new File(title).getName();
            int dot = fileName.lastIndexOf('.');
            String suffix = dot >= 0 ? fileName.substring(dot) : ".txt";
            java.nio.file.Path tmpPath = Files.createTempFile("claude-diff-", suffix);
            Files.writeString(tmpPath, contents, StandardCharsets.UTF_8);
            File tmpFile = tmpPath.toFile();
            tmpFile.deleteOnExit();
            FileUtil.refreshFor(tmpFile.getParentFile());
            FileObject tmpFo = FileUtil.toFileObject(FileUtil.normalizeFile(tmpFile));
            if (tmpFo == null) {
                tmpFile.delete();
                return null;
            }
            tempFiles.add(tmpFile);
            return new DelegatingStreamSource(
                    StreamSource.createSource(name, title, mimeType, tmpFile),
                    tmpFo,
                    editable);
        } catch (IOException ex) {
            LOGGER.log(Level.FINE, "Could not materialize diff content to temp file", ex);
            return null;
        }
    }

    /**
     * Resolves the MIME type via NetBeans' own file-type registry (the
     * same one the editor uses), falling back to text/plain if NetBeans
     * can't classify either side.
     */
    private static String resolveMimeType(File oldFile, String newFilePath) {
        String mime = mimeFor(oldFile);
        if (mime != null) {
            return mime;
        }
        mime = mimeFor(new File(newFilePath));
        if (mime != null) {
            return mime;
        }
        // Neither side exists on disk yet (new-file creation): NetBeans'
        // MIME resolvers need a FileObject, so probe with an empty temp
        // file that carries the same extension.
        mime = mimeForProbe(newFilePath);
        if (mime != null) {
            return mime;
        }
        return "text/plain";
    }

    /**
     * Resolves the MIME type for a path that does not exist on disk by
     * creating a short-lived empty temp file with the same extension and
     * asking NetBeans to classify that.
     */
    private static String mimeForProbe(String path) {
        String fileName = new File(path).getName();
        int dot = fileName.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        try {
            java.nio.file.Path tmpPath = Files.createTempFile("claude-mime-", fileName.substring(dot));
            try {
                FileUtil.refreshFor(tmpPath.toFile().getParentFile());
                return mimeFor(tmpPath.toFile());
            } finally {
                Files.deleteIfExists(tmpPath);
            }
        } catch (IOException ex) {
            LOGGER.log(Level.FINE, "Could not probe MIME type for " + path, ex);
            return null;
        }
    }

    /**
     * Forwards every {@link StreamSource} method to a delegate but
     * (a) exposes the given {@link FileObject} through the source's
     * Lookup and (b) optionally reports {@code isEditable() == true}.
     *
     * The Lookup part matters most: EditableDiffView only opens a real
     * editor document (via the file's EditorCookie) when it finds a
     * FileObject in the source Lookup -- and only real documents are
     * parsed by the Parsing API, which is where languages like YAML get
     * their colors from (their lexer marks nearly everything as plain
     * TEXT; the key/value coloring comes from the CSL semantic
     * analyzer). The factory sources from
     * {@link StreamSource#createSource} return an EMPTY Lookup, so
     * without this wrapper the diff falls back to a bare in-memory
     * document and parser-driven highlighting never runs.
     *
     * isEditable is the signal EditableDiffView uses to upgrade the view
     * to full editor panes; writes are routed to a discarding Writer so
     * the diff doesn't mutate the file behind the user's back.
     */
    private static final class DelegatingStreamSource extends StreamSource {

        private final StreamSource delegate;
        private final FileObject fileObject;
        private final boolean editable;

        DelegatingStreamSource(StreamSource delegate, FileObject fileObject, boolean editable) {
            this.delegate = delegate;
            this.fileObject = fileObject;
            this.editable = editable;
        }

        @Override
        public String getName() {
            return delegate.getName();
        }

        @Override
        public String getTitle() {
            return delegate.getTitle();
        }

        @Override
        public String getMIMEType() {
            return delegate.getMIMEType();
        }

        @Override
        public boolean isEditable() {
            return editable;
        }

        @Override
        public org.openide.util.Lookup getLookup() {
            return fileObject != null
                    ? org.openide.util.lookup.Lookups.fixed(fileObject)
                    : delegate.getLookup();
        }

        @Override
        public java.io.Reader createReader() throws java.io.IOException {
            return delegate.createReader();
        }

        @Override
        public java.io.Writer createWriter(org.netbeans.api.diff.Difference[] conflicts) throws java.io.IOException {
            // Discard writes -- the diff view's "edit" surface is here
            // just to engage the full editor pipeline; we never want to
            // overwrite the source file from inside the diff.
            return new java.io.Writer() {
                @Override public void write(char[] cbuf, int off, int len) { /* discard */ }
                @Override public void flush() { /* no-op */ }
                @Override public void close() { /* no-op */ }
            };
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    /**
     * Trigger parser-driven (semantic) syntax highlighting in both diff
     * editor panes without holding keyboard focus hostage.
     *
     * Why: the Parsing API only schedules editor tasks -- the CSL
     * semantic highlighter (YAML key colors) and Java's
     * SemanticHighlighter (class/method/field colors) -- for the
     * document of the most recently FOCUSED editor component
     * (CurrentEditorTaskScheduler tracks EditorRegistry FOCUS_GAINED
     * events; FOCUS_LOST is ignored). The diff panes never get focus
     * on their own (we park it on the Approve button), so parser
     * coloring would only appear after the user clicks inside a pane.
     *
     * The trick: focus a pane for ONE tick (that registers its document
     * with the scheduler), then immediately park focus back on the
     * approve button -- moving focus to a non-editor component does NOT
     * reschedule the parser, so the pane's parse keeps running to
     * completion while the keyboard stays on Approve. Crucially we do
     * NOT focus the second pane on a fixed delay: focusing another
     * editor RESCHEDULES the parser and cancels the first pane's parse,
     * which for Java (a slow, classpath-resolving parse, unlike YAML's)
     * means its colors never arrive. Instead we poll the document for
     * the computed Java colorings (stored on the Document by
     * SemanticHighlighter via LexerBasedHighlightLayer) and only then
     * move on to the other pane; non-Java mime types keep a short fixed
     * dwell. If the user activates a different TopComponent the dance
     * is abandoned so we never steal focus from real work.
     */
    private static void kickSemanticHighlighting(TopComponent diffTC, javax.swing.JButton focusAfter,
            String mimeType, boolean emptyOldSide) {
        final boolean javaMime = "text/x-java".equals(mimeType);
        final List<javax.swing.JEditorPane> panes = new ArrayList<>();
        // state[0] = phase: 0 = wait for documents, 1 = flick focus into
        //            the current pane, 2 = focus parked on the button,
        //            waiting for that pane's parse to finish
        // state[1] = ticks spent in the current phase
        // state[2] = index of the pane currently being parsed
        final int[] state = {0, 0, 0};
        final javax.swing.Timer timer = new javax.swing.Timer(250, null);
        timer.addActionListener(e -> {
            if (!diffTC.isOpened()
                    || WindowManager.getDefault().getRegistry().getActivated() != diffTC) {
                timer.stop();
                return;
            }
            state[1]++;
            switch (state[0]) {
                case 0 -> {
                    // EditableDiffView loads the documents asynchronously.
                    // For a new-file diff the old (left) pane's document
                    // is legitimately empty and never grows -- don't wait
                    // for it, or the kick times out and the new side never
                    // gets parser-driven colors.
                    panes.clear();
                    collectEditorPanes(diffTC, panes);
                    boolean ready = panes.size() >= 2
                            && (emptyOldSide || panes.get(0).getDocument().getLength() > 0)
                            && panes.get(1).getDocument().getLength() > 0;
                    if (ready) {
                        state[0] = 1;
                        state[1] = 0;
                    } else if (state[1] > 40) {
                        timer.stop();
                    }
                }
                case 1 -> {
                    if (state[2] >= Math.min(panes.size(), 2)) {
                        focusAfter.requestFocusInWindow();
                        timer.stop();
                        return;
                    }
                    javax.swing.JEditorPane pane = panes.get(state[2]);
                    if (pane.getDocument().getLength() == 0) {
                        // Empty side of a new-file diff -- nothing to
                        // parse, don't burn the polling budget on it.
                        state[2]++;
                        state[1] = 0;
                        return;
                    }
                    if (javaMime && hasJavaSemanticColorings(pane.getDocument())) {
                        // Already colored -- e.g. the document is shared
                        // with an open editor tab. Skip the focus flick.
                        state[2]++;
                        state[1] = 0;
                        return;
                    }
                    pane.requestFocusInWindow();
                    state[0] = 2;
                    state[1] = 0;
                }
                case 2 -> {
                    if (state[1] == 1) {
                        // One tick later: the scheduler picked the pane's
                        // document up on FOCUS_GAINED; park the keyboard
                        // back on Approve (ignored by the scheduler).
                        focusAfter.requestFocusInWindow();
                    }
                    javax.swing.JEditorPane pane = panes.get(state[2]);
                    boolean done = javaMime
                            ? hasJavaSemanticColorings(pane.getDocument()) || state[1] > 40
                            : state[1] > 4;
                    if (done) {
                        state[2]++;
                        state[0] = 1;
                        state[1] = 0;
                    }
                }
                default -> timer.stop();
            }
        });
        timer.setInitialDelay(300);
        timer.start();
    }

    /**
     * Reports whether Java's SemanticHighlighter has delivered its
     * colorings for the given document. The highlighter stores them on
     * the Document itself, in a LexerBasedHighlightLayer keyed by the
     * SemanticHighlighter class (see
     * org.netbeans.modules.java.editor.semantic.SemanticHighlighter's
     * ERROR_DESCRIPTION_SETTER.setColorings). Both are implementation
     * classes of the java.editor module, so they are read reflectively;
     * any lookup failure just means "not (yet) colored" and the caller
     * falls back to its timeout.
     */
    private static boolean hasJavaSemanticColorings(javax.swing.text.Document doc) {
        try {
            ClassLoader systemLoader = org.openide.util.Lookup.getDefault().lookup(ClassLoader.class);
            if (systemLoader == null) {
                systemLoader = Thread.currentThread().getContextClassLoader();
            }
            Class<?> highlighterClass = Class.forName(
                    "org.netbeans.modules.java.editor.semantic.SemanticHighlighter", false, systemLoader);
            Object layer = doc.getProperty(highlighterClass);
            if (layer == null) {
                return false;
            }
            Object colorings = layer.getClass().getMethod("getColorings").invoke(layer);
            return colorings instanceof java.util.Map<?, ?> map && !map.isEmpty();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Java semantic coloring detection unavailable", ex);
            return false;
        }
    }

    /**
     * Depth-first collect of all {@link javax.swing.JEditorPane}s under
     * the given container (the two sides of the diff view).
     */
    private static void collectEditorPanes(java.awt.Container parent, List<javax.swing.JEditorPane> out) {
        for (java.awt.Component child : parent.getComponents()) {
            if (child instanceof javax.swing.JEditorPane pane) {
                out.add(pane);
            } else if (child instanceof java.awt.Container container) {
                collectEditorPanes(container, out);
            }
        }
    }

    /**
     * Move to the next ({@code +1}) or previous ({@code -1}) difference
     * in the diff view, wrapping at the boundaries.
     */
    private static void jumpToDifference(org.netbeans.api.diff.DiffController controller, int delta) {
        if (controller == null) {
            return;
        }
        int count = controller.getDifferenceCount();
        if (count <= 0) {
            return;
        }
        int current = controller.getDifferenceIndex();
        if (current < 0) {
            current = delta > 0 ? -1 : count; // start from outside so first step lands on 0 or count-1
        }
        int target = ((current + delta) % count + count) % count;
        controller.setLocation(
                org.netbeans.api.diff.DiffController.DiffPane.Modified,
                org.netbeans.api.diff.DiffController.LocationType.DifferenceIndex,
                target);
    }

    /**
     * Returns the 1-based line number of the first line that differs
     * between {@code oldText} and {@code newText}, or 1 if they're
     * identical (we still open the file at the top in that case).
     */
    private static int firstChangedLine(String oldText, String newText) {
        if (oldText == null) oldText = "";
        if (newText == null) newText = "";
        String[] oldLines = oldText.split("\n", -1);
        String[] newLines = newText.split("\n", -1);
        int n = Math.min(oldLines.length, newLines.length);
        for (int i = 0; i < n; i++) {
            if (!oldLines[i].equals(newLines[i])) {
                return i + 1;
            }
        }
        // One side is a prefix of the other -- the first divergence is at
        // the next line of the shorter side.
        return n + 1;
    }

    /**
     * Open the given file in the NetBeans editor and jump to the given
     * 1-based line. Uses {@link LineCookie} when available so the caret
     * actually lands on that line, falling back to {@link OpenCookie}.
     */
    private static void openFileAtLine(String path, int lineNumber) {
        try {
            java.io.File f = new java.io.File(path);
            FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(f));
            if (fo == null) {
                LOGGER.log(Level.WARNING, "No FileObject for {0}", path);
                return;
            }
            org.openide.loaders.DataObject dob = org.openide.loaders.DataObject.find(fo);
            if (lineNumber > 0) {
                org.openide.cookies.LineCookie lc = dob.getLookup().lookup(org.openide.cookies.LineCookie.class);
                if (lc != null) {
                    org.openide.text.Line.Set ls = lc.getLineSet();
                    if (ls != null) {
                        org.openide.text.Line ln = ls.getCurrent(lineNumber - 1);
                        if (ln != null) {
                            ln.show(org.openide.text.Line.ShowOpenType.OPEN,
                                    org.openide.text.Line.ShowVisibilityType.FOCUS);
                            return;
                        }
                    }
                }
            }
            org.openide.cookies.OpenCookie oc = dob.getLookup().lookup(org.openide.cookies.OpenCookie.class);
            if (oc != null) {
                oc.open();
            }
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to open file " + path, ex);
        }
    }

    /**
     * After closing the diff, send the user back to the TopComponent
     * that was active when the diff opened -- typically the Claude
     * Terminal tab that initiated the call. Skips re-activating if the
     * previously-active TC is the diff itself (which we just closed) or
     * if no TC was captured.
     */
    private static void restoreFocusTo(TopComponent target, TopComponent diffTC) {
        if (target == null || target == diffTC || !target.isOpened()) {
            return;
        }
        // Run later so it happens after the diff's close-related focus
        // shuffling settles.
        SwingUtilities.invokeLater(target::requestActive);
    }

    /**
     * Binds a key stroke on {@code source} that moves focus to
     * {@code target}. Used to wire Left/Right arrows between the
     * Approve/Decline buttons so the user can choose either without
     * the mouse.
     */
    private static void bindFocusShortcut(javax.swing.JButton source, String keystroke,
                                           javax.swing.JButton target) {
        source.getInputMap(javax.swing.JComponent.WHEN_FOCUSED)
                .put(javax.swing.KeyStroke.getKeyStroke(keystroke), "claude.focusSibling");
        source.getActionMap().put("claude.focusSibling", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                target.requestFocusInWindow();
            }
        });
    }

    private static String mimeFor(File file) {
        if (file == null) {
            return null;
        }
        FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(file));
        if (fo == null) {
            return null;
        }
        String mime = fo.getMIMEType();
        if (mime == null || mime.isEmpty() || "content/unknown".equals(mime)) {
            return null;
        }
        return mime;
    }
}
