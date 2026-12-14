package org.openbeans.claude.netbeans.terminal;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.netbeans.api.project.FileOwnerQuery;
import org.netbeans.api.project.Project;
import org.netbeans.api.project.ProjectUtils;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.loaders.DataObject;
import org.openide.loaders.DataShadow;
import org.openide.util.Lookup;
import org.openide.util.Utilities;
import org.openide.windows.TopComponent;

/**
 * Shared "which directories did the user actually point at?" logic for
 * the context-menu actions that spawn terminals. Walks the action
 * context for Projects, FileObjects, and DataObjects, dereferencing
 * Favorites' {@code .shadow} files so we end up at the real target,
 * not at {@code ~/.netbeans/.../config/Favorites/...}.
 */
final class TerminalTargets {

    private TerminalTargets() {
    }

    /** Project owning the given directory, or null. */
    static Project owningProject(File dir) {
        FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(dir));
        return fo != null ? FileOwnerQuery.getOwner(fo) : null;
    }

    /** Display name of the project owning the given directory, or null. */
    static String projectDisplayName(File dir) {
        Project project = owningProject(dir);
        return project != null ? ProjectUtils.getInformation(project).getDisplayName() : null;
    }

    /** Folder name of the project owning the given directory, else the directory's own name. */
    static String projectFolderName(File dir) {
        Project project = owningProject(dir);
        File projectDir = project != null ? toLocalDir(project.getProjectDirectory()) : null;
        return (projectDir != null ? projectDir : dir).getName();
    }

    /** Tab label of a session: {@code project folder - session title}. */
    static String sessionLabel(File cwd, String sessionTitle) {
        String prefix = projectFolderName(cwd);
        return prefix.isEmpty() ? sessionTitle : prefix + " - " + sessionTitle;
    }

    static final class Target {
        final File cwd;
        final String label;
        Target(File cwd, String label) {
            this.cwd = cwd;
            this.label = label;
        }
    }

    /**
     * Projects and folders in the context, plus the parent directory of
     * any selected file.
     */
    static List<Target> resolve(Lookup context) {
        return resolve(context, true);
    }

    /**
     * Only the directories the user pointed at directly: project roots
     * and folder nodes. Selected files are ignored, so callers can fall
     * back to something better than "the directory this file happens to
     * sit in".
     */
    static List<Target> resolveFolders(Lookup context) {
        return resolve(context, false);
    }

    private static List<Target> resolve(Lookup context, boolean includeFileParents) {
        Set<File> seen = new LinkedHashSet<>();
        List<Target> targets = new ArrayList<>();

        for (Project p : context.lookupAll(Project.class)) {
            File cwd = toLocalDir(p.getProjectDirectory());
            if (cwd != null && seen.add(cwd)) {
                targets.add(new Target(cwd, ProjectUtils.getInformation(p).getDisplayName()));
            }
        }
        for (DataObject dob : context.lookupAll(DataObject.class)) {
            FileObject fo = resolveOriginal(dob);
            addTarget(fo, seen, targets, includeFileParents);
        }
        for (FileObject fo : context.lookupAll(FileObject.class)) {
            addTarget(resolveOriginal(fo), seen, targets, includeFileParents);
        }
        return targets;
    }

    /**
     * The project owning whatever file is currently selected or open,
     * looked up in the given context first, then in the global context
     * and the activated window. Used when nothing points at a directory
     * -- typically a keyboard shortcut pressed with editor focus.
     */
    static Target projectOfActiveFile(Lookup context) {
        Target t = ownerOf(context);
        if (t != null) {
            return t;
        }
        t = ownerOf(Utilities.actionsGlobalContext());
        if (t != null) {
            return t;
        }
        TopComponent active = TopComponent.getRegistry().getActivated();
        return active != null ? ownerOf(active.getLookup()) : null;
    }

    /** The project selected in the lookup, or owning a selected file; null if none. */
    static Target projectOf(Lookup lookup) {
        for (Project p : lookup.lookupAll(Project.class)) {
            Target t = toTarget(p);
            if (t != null) {
                return t;
            }
        }
        return ownerOf(lookup);
    }

    private static Target ownerOf(Lookup lookup) {
        for (DataObject dob : lookup.lookupAll(DataObject.class)) {
            Target t = toTarget(FileOwnerQuery.getOwner(dob.getPrimaryFile()));
            if (t != null) {
                return t;
            }
        }
        for (FileObject fo : lookup.lookupAll(FileObject.class)) {
            Target t = toTarget(FileOwnerQuery.getOwner(fo));
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    static Target toTarget(Project project) {
        if (project == null) {
            return null;
        }
        File cwd = toLocalDir(project.getProjectDirectory());
        return cwd != null ? new Target(cwd, ProjectUtils.getInformation(project).getDisplayName()) : null;
    }

    /**
     * If the given DataObject is a {@link DataShadow} (the Favorites
     * .shadow indirection), return the original FileObject it points
     * at; otherwise return the primary file. {@link DataShadow#getOriginal()}
     * is the documented dereference.
     */
    private static FileObject resolveOriginal(DataObject dob) {
        if (dob == null) {
            return null;
        }
        if (dob instanceof DataShadow) {
            DataObject orig = ((DataShadow) dob).getOriginal();
            if (orig != null) {
                return orig.getPrimaryFile();
            }
        }
        return dob.getPrimaryFile();
    }

    /**
     * Same idea at the FileObject level: if it's a {@code .shadow} link,
     * follow it to the target. {@link DataShadow#findOriginal(FileObject)}
     * does the resolution.
     */
    private static FileObject resolveOriginal(FileObject fo) {
        if (fo == null) {
            return null;
        }
        try {
            FileObject orig = DataShadow.findOriginal(fo);
            if (orig != null) {
                return orig;
            }
        } catch (Exception ignored) {
            // Not a shadow, or target missing; fall through to fo.
        }
        return fo;
    }

    private static void addTarget(FileObject fo, Set<File> seen, List<Target> targets, boolean includeFileParents) {
        if (fo == null) {
            return;
        }
        if (!fo.isFolder() && !includeFileParents) {
            return;
        }
        FileObject dir = fo.isFolder() ? fo : fo.getParent();
        File cwd = toLocalDir(dir);
        if (cwd != null && seen.add(cwd)) {
            targets.add(new Target(cwd, dir.getNameExt()));
        }
    }

    private static File toLocalDir(FileObject fo) {
        if (fo == null) {
            return null;
        }
        File f = FileUtil.toFile(fo);
        return (f != null && f.isDirectory()) ? f : null;
    }
}
