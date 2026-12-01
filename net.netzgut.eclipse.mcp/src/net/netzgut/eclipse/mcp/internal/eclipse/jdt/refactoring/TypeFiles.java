package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import java.util.Map;

import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.ToolFactory;
import org.eclipse.jdt.core.formatter.CodeFormatter;
import org.eclipse.jdt.internal.core.manipulation.StubUtility;
import org.eclipse.jdt.internal.corext.refactoring.changes.CreateCompilationUnitChange;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.text.edits.TextEdit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.TypeSource;

/// The file of a new type as Eclipse's New Type wizard writes it: the project's file and type comment templates, the
/// project's formatter, and an LTK change that creates it, so Edit > Undo deletes it again.
///
/// Uses JDT's internal `StubUtility` and `CreateCompilationUnitChange`.
@NullMarked
public final class TypeFiles {

    private static final String JDT_UI       = "org.eclipse.jdt.ui";
    private static final String ADD_COMMENTS = "org.eclipse.jdt.ui.javadoc";

    private TypeFiles() {
    }

    /// The text of the file that declares `declaration` in `unit`, a handle of a file that does not exist yet.
    public static String content(ICompilationUnit unit, //
                                 TypeSource.Declaration declaration,
                                 String qualifiedName,
                                 String lineDelimiter) throws CoreException {
        IPackageFragment fragment = (IPackageFragment) unit.getParent();
        StringBuilder header = new StringBuilder();
        if (fragment.isDefaultPackage() == false) {
            header.append("package ").append(fragment.getElementName()).append(';');
        }

        if (declaration.imports().isEmpty() == false) {
            if (header.isEmpty() == false) {
                header.append(lineDelimiter).append(lineDelimiter);
            }

            for (int index = 0; index < declaration.imports().size(); index++) {
                if (index > 0) {
                    header.append(lineDelimiter);
                }
                header.append("import ").append(declaration.imports().get(index)).append(';');
            }
        }

        IJavaProject project = unit.getJavaProject();
        boolean comments = addsComments(project);
        @Nullable String fileComment = comments ? StubUtility.getFileComment(unit, lineDelimiter) : null;
        @Nullable String typeComment = comments
            ? StubUtility.getTypeComment(unit, qualifiedName, new String[0], new String[0], lineDelimiter)
            : null;
        String content = StubUtility.getCompilationUnitContent(unit,
                                                               header.toString(),
                                                               fileComment,
                                                               typeComment,
                                                               declaration.declaration(),
                                                               lineDelimiter);
        if (content == null) {
            content = fallback(header.toString(), typeComment, declaration.declaration(), lineDelimiter);
        }

        return format(content, project, lineDelimiter);
    }

    /// Whether new code of `project` gets comments: Java > Code Style > Code Templates > "Automatically add comments".
    /// Off unless set, as in Eclipse. Read from the preferences of `org.eclipse.jdt.ui`, so this plug-in needs no
    /// dependency on it.
    static boolean addsComments(IJavaProject project) {
        String own = new ProjectScope(project.getProject()).getNode(JDT_UI).get(ADD_COMMENTS, null);
        if (own != null) {
            return Boolean.parseBoolean(own);
        }

        return Boolean.parseBoolean(InstanceScope.INSTANCE.getNode(JDT_UI).get(ADD_COMMENTS, "false"));
    }

    /// The line delimiter new files of `project` get.
    public static String lineDelimiter(IJavaProject project) {
        return StubUtility.getLineDelimiterUsed(project);
    }

    /// The change that creates `unit` with `content`, and first each missing package on the way to it, outermost
    /// first. Each package is a change of its own, so undo removes every folder it created, not only the innermost.
    public static Change create(ICompilationUnit unit, //
                                String content,
                                String encoding) {
        IPackageFragment fragment = (IPackageFragment) unit.getParent();
        IPackageFragmentRoot root = (IPackageFragmentRoot) fragment.getParent();
        CompositeChange change = new CompositeChange("Create " + unit.getElementName());
        if (fragment.isDefaultPackage() == false) {
            String prefix = "";
            for (String segment : fragment.getElementName().split("\\.")) {
                prefix = prefix.isEmpty() ? segment : prefix + "." + segment;
                IPackageFragment outer = root.getPackageFragment(prefix);
                if (outer.exists() == false) {
                    change.add(Packages.create(outer));
                }
            }
        }

        change.add(new CreateCompilationUnitChange(unit, content, encoding));
        return change;
    }

    private static String fallback(String header, //
                                   @Nullable String typeComment,
                                   String declaration,
                                   String lineDelimiter) {
        StringBuilder text = new StringBuilder(header);
        if (text.isEmpty() == false) {
            text.append(lineDelimiter).append(lineDelimiter);
        }
        if (typeComment != null) {
            text.append(typeComment).append(lineDelimiter);
        }
        return text.append(declaration).toString();
    }

    private static String format(String content, //
                                 IJavaProject project,
                                 String lineDelimiter) {
        Map<String, String> options = project.getOptions(true);
        CodeFormatter formatter = ToolFactory.createCodeFormatter(options);
        TextEdit edit = formatter.format(CodeFormatter.K_COMPILATION_UNIT | CodeFormatter.F_INCLUDE_COMMENTS,
                                         content,
                                         0,
                                         content.length(),
                                         0,
                                         lineDelimiter);
        if (edit == null) {
            return content;
        }

        Document document = new Document(content);
        try {
            edit.apply(document);
            return document.get();
        }
        catch (BadLocationException _) {
            return content;
        }
    }
}
