package org.openbeans.claude.netbeans.terminal;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.swing.SwingUtilities;
import org.netbeans.api.java.classpath.ClassPath;
import org.netbeans.api.java.classpath.GlobalPathRegistry;
import org.netbeans.api.java.source.ClassIndex;
import org.netbeans.api.java.source.ClasspathInfo;
import org.netbeans.api.java.source.CompilationController;
import org.netbeans.api.java.source.ElementHandle;
import org.netbeans.api.java.source.JavaSource;
import org.netbeans.api.java.source.ui.ElementOpen;
import org.netbeans.spi.java.classpath.support.ClassPathSupport;
import org.openide.awt.StatusDisplayer;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.util.RequestProcessor;

/**
 * Finds a Java class or its member in the open projects and their libraries
 * and opens it in the editor. Projects under the session's cwd go first, so
 * their library versions win.
 */
final class JavaElementNavigator {

    private static final Logger LOGGER = Logger.getLogger(JavaElementNavigator.class.getName());
    private static final RequestProcessor RP = new RequestProcessor("ClaudeTerminalJavaElement", 1, true);

    private final File cwd;

    JavaElementNavigator(File cwd) {
        this.cwd = cwd;
    }

    /**
     * Searches in the background.
     *
     * @param packageName printed package, empty when there was none
     */
    void open(String packageName, String className, List<String> members) {
        RP.post(() -> search(packageName, className, members));
    }

    private void search(String packageName, String className, List<String> members) {
        Set<FileObject> allRoots = GlobalPathRegistry.getDefault().getSourceRoots();
        if (openUnder(rootsUnderCwd(allRoots), packageName, className, members)
                || openUnder(allRoots, packageName, className, members)) {
            return;
        }
        StatusDisplayer.getDefault().setStatusText("Class not found: " + className);
    }

    private boolean openUnder(Collection<FileObject> roots, String packageName, String className, List<String> members) {
        if (roots.isEmpty()) {
            return false;
        }
        ClasspathInfo classpath = ClasspathInfo.create(
                merge(roots, ClassPath.BOOT), merge(roots, ClassPath.COMPILE), merge(roots, ClassPath.SOURCE));
        List<ElementHandle<TypeElement>> types = findTypes(classpath, packageName, className);
        if (types.isEmpty()) {
            return false;
        }
        SwingUtilities.invokeLater(() -> {
            if (types.size() == 1) {
                openMember(classpath, types.get(0), members);
            } else {
                LinkChooser.show(types, ElementHandle::getQualifiedName, type -> openMember(classpath, type, members));
            }
        });
        return true;
    }

    private List<FileObject> rootsUnderCwd(Collection<FileObject> roots) {
        FileObject base = cwd == null ? null : FileUtil.toFileObject(FileUtil.normalizeFile(cwd));
        if (base == null) {
            return List.of();
        }
        return roots.stream()
                .filter(root -> base.equals(root) || FileUtil.isParentOf(base, root))
                .toList();
    }

    private static ClassPath merge(Collection<FileObject> roots, String type) {
        Set<ClassPath> paths = new LinkedHashSet<>();
        for (FileObject root : roots) {
            ClassPath path = ClassPath.getClassPath(root, type);
            if (path != null) {
                paths.add(path);
            }
        }
        return ClassPathSupport.createProxyClassPath(paths.toArray(ClassPath[]::new));
    }

    private static List<ElementHandle<TypeElement>> findTypes(ClasspathInfo classpath, String packageName, String className) {
        Set<ElementHandle<TypeElement>> found = classpath.getClassIndex().getDeclaredTypes(
                className, ClassIndex.NameKind.SIMPLE_NAME, EnumSet.allOf(ClassIndex.SearchScope.class));
        if (found == null) {
            return List.of();
        }
        List<ElementHandle<TypeElement>> types = new ArrayList<>(found);
        types.sort(Comparator.comparing(ElementHandle::getQualifiedName));
        if (packageName.isEmpty()) {
            return types;
        }
        List<ElementHandle<TypeElement>> exact = types.stream()
                .filter(type -> type.getQualifiedName().equals(packageName + "." + className))
                .toList();
        return exact.isEmpty() ? types : exact;
    }

    private static void openMember(ClasspathInfo classpath, ElementHandle<TypeElement> type, List<String> members) {
        RP.post(() -> {
            ElementHandle<? extends Element> target = members.isEmpty() ? type : findMember(classpath, type, members);
            SwingUtilities.invokeLater(() -> {
                if (!ElementOpen.open(classpath, target)) {
                    StatusDisplayer.getDefault().setStatusText("Cannot open " + type.getQualifiedName());
                }
            });
        });
    }

    private static ElementHandle<? extends Element> findMember(
            ClasspathInfo classpath, ElementHandle<TypeElement> type, List<String> members) {

        List<ElementHandle<? extends Element>> result = new ArrayList<>();
        try {
            JavaSource.create(classpath).runUserActionTask(controller -> {
                Element element = resolve(controller, type.resolve(controller), members);
                if (element != null) {
                    result.add(ElementHandle.create(element));
                }
            }, true);
        } catch (IOException ex) {
            LOGGER.log(Level.INFO, "Member lookup failed in " + type.getQualifiedName(), ex);
        }
        return result.isEmpty() ? type : result.get(0);
    }

    /**
     * Follows the member names as far as they exist.
     */
    private static Element resolve(CompilationController controller, TypeElement type, List<String> members) {
        Element current = type;
        for (String member : members) {
            if (!(current instanceof TypeElement owner)) {
                break;
            }
            Element next = controller.getElements().getAllMembers(owner).stream()
                    .filter(element -> element.getSimpleName().contentEquals(member))
                    .min(Comparator.comparing(element -> !owner.equals(element.getEnclosingElement())))
                    .orElse(null);
            if (next == null) {
                break;
            }
            current = next;
        }
        return current;
    }
}
