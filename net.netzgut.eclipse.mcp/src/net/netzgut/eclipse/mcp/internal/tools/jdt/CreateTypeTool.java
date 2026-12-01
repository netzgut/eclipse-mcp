package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.JavaConventions;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.ltk.core.refactoring.Change;
import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.eclipse.Edits;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.Problems;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.TypeSource;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.TypeFiles;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.UnifiedDiff;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `create_type`: a new class, interface, record, enum or annotation in its own file, written as Eclipse's New Type
/// wizard writes it.
@NullMarked
public final class CreateTypeTool extends JdtTool {

    private static final String NAME  = "create_type";
    private static final String TITLE = "Create Type";

    private static final String DESCRIPTION =
        "Creates a new Java type in its own file, with the project's comment templates and formatter. "
                                              + "name is the qualified name; a missing package is created. path names the project, "
                                              + "or the source folder when the project has more than one. An existing type or file is "
                                              + "refused. Edit > Undo in Eclipse deletes the file again.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "name": {"type": "string", "description": "Qualified name, such as com.x.Foo"},
           "kind": {"type": "string", "enum": ["class", "interface", "record", "enum", "annotation"],
                    "description": "The kind of type"},
           "path": {"type": "string",
                    "description": "The project, or a source folder or anything inside one; absolute client path or /project/... path"},
           "superclass": {"type": "string", "description": "For a class: qualified name, type arguments allowed"},
           "interfaces": {"type": "array", "items": {"type": "string"},
                          "description": "Qualified names, type arguments allowed; extended by an interface, implemented otherwise"},
           "modifiers": {"type": "array", "items": {"type": "string"},
                         "description": "Such as public, abstract, final, sealed; default public"},
           "preview": {"type": "boolean", "description": "Return the file without creating it; default false"}},
         "required": ["name", "kind", "path"], "additionalProperties": false}
        """;

    public CreateTypeTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, EditResult.outputSchema());
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String name = call.arguments().string("name").strip();
        String kindName = call.arguments().string("kind");
        TypeSource.Kind kind = TypeSource.Kind.of(kindName);
        if (kind == null) {
            throw new ToolFailure("Unknown kind " + kindName + ".");
        }

        String path = call.arguments().string("path");
        IResource resource = call.paths().resource(path);
        call.refresh(resource);
        IPackageFragmentRoot root = sourceFolder(resource, path);
        IJavaProject project = root.getJavaProject();

        int dot = name.lastIndexOf('.');
        String packageName = dot < 0 ? "" : name.substring(0, dot);
        String simpleName = name.substring(dot + 1);
        check(project, packageName, simpleName, name);

        TypeSource.Request request = new TypeSource.Request(kind,
                                                            packageName,
                                                            simpleName,
                                                            call.arguments().strings("modifiers"),
                                                            call.arguments().optionalString("superclass"),
                                                            call.arguments().strings("interfaces"));
        List<String> problems = TypeSource.problems(request);
        if (problems.isEmpty() == false) {
            throw new ToolFailure(String.join(" ", problems));
        }

        IPackageFragment fragment = root.getPackageFragment(packageName);
        ICompilationUnit unit = fragment.getCompilationUnit(simpleName + ".java");
        IFile file = (IFile) unit.getResource();
        if (file.exists()) {
            throw new ToolFailure(call.paths().output(file) + " exists already.");
        }

        String lineDelimiter = TypeFiles.lineDelimiter(project);
        String content = TypeFiles.content(unit, TypeSource.declare(request, lineDelimiter), name, lineDelimiter);
        PathContext paths = call.paths();
        String output = paths.output(file);
        List<EditResult.FileDiff> diffs =
            List.of(new EditResult.FileDiff(paths.locate(file), UnifiedDiff.of("/dev/null", output, "", content)));
        List<String> notes = new ArrayList<>();
        if (fragment.exists() == false) {
            notes.add("Creates the package " + packageName + ".");
        }

        if (call.arguments().bool("preview", false)) {
            notes.addAll(call.notes());
            return EditResult.of("Preview, nothing was changed. Would create %s %s.".formatted(kind.label(), name),
                                 diffs,
                                 notes,
                                 new EditResult.Refactored(true, List.of(), List.of(), List.of(), List.of(), true));
        }

        Change change = TypeFiles.create(unit, content, project.getProject().getDefaultCharset());
        ISchedulingRule rule = ResourcesPlugin.getWorkspace().getRoot();
        String undoName = "Create " + simpleName;
        Jobs.Outcome<Boolean> outcome = Jobs.run(undoName, rule, call.context(), call.deadline(), monitor -> {
            Edits.perform(change, undoName, rule, monitor);
            return Boolean.TRUE;
        });
        if (outcome instanceof Jobs.Outcome.StillRunning<Boolean>) {
            throw new ToolFailure("Creating %s is still running in Eclipse. Check whether %s exists before calling again."
                                                                                                             .formatted(name,
                                                                                                                        output));
        }

        if (Jobs.value(outcome) == null) {
            throw new ToolFailure("Creating %s was stopped before it finished; nothing was changed.".formatted(name));
        }

        boolean checked;
        try {
            checked = call.buildAfterChange(List.<IResource> of(file));
        }
        catch (OperationCanceledException _) {
            call.note(Refactorings.NOT_WAITED);
            checked = false;
        }

        List<Problems.Problem> errors = checked ? Problems.collect(file, IMarker.SEVERITY_ERROR, paths) : List.of();
        notes.addAll(call.notes());
        return EditResult.of("Created %s %s. Edit > Undo in Eclipse deletes it.".formatted(kind.label(), name),
                             diffs,
                             notes,
                             new EditResult.Refactored(false, List.of(), List.of(), List.of(), errors, checked));
    }

    /// The source folder `resource` is in, or the only one of its project.
    private static IPackageFragmentRoot sourceFolder(IResource resource, //
                                                     String path) throws ToolFailure, CoreException {
        IProject project = resource.getProject();
        if (project == null || project.isOpen() == false || project.hasNature(JavaCore.NATURE_ID) == false) {
            throw new ToolFailure(path + " is not inside an open Java project.");
        }

        IJavaProject javaProject = JavaCore.create(project);
        List<IPackageFragmentRoot> sources = new ArrayList<>();
        for (IPackageFragmentRoot root : javaProject.getPackageFragmentRoots()) {
            if (root.getKind() == IPackageFragmentRoot.K_SOURCE && root.getJavaProject().equals(javaProject)) {
                sources.add(root);
            }
        }

        for (IPackageFragmentRoot root : sources) {
            IResource folder = root.getResource();
            if (folder != null && folder.getFullPath().isPrefixOf(resource.getFullPath())) {
                return root;
            }
        }

        if (sources.size() == 1) {
            return sources.getFirst();
        }

        if (sources.isEmpty()) {
            throw new ToolFailure(project.getName() + " has no source folder.");
        }

        List<String> names = sources.stream().map(root -> root.getPath().toString()).toList();
        throw new ToolFailure("%s has %d source folders. Pass one of them as path: %s."
                                                                                     .formatted(project.getName(),
                                                                                                names.size(),
                                                                                                String.join(", ", names)));
    }

    private static void check(IJavaProject project, //
                              String packageName,
                              String simpleName,
                              String name) throws ToolFailure, CoreException {
        String source = project.getOption(JavaCore.COMPILER_SOURCE, true);
        String compliance = project.getOption(JavaCore.COMPILER_COMPLIANCE, true);
        IStatus type = JavaConventions.validateJavaTypeName(simpleName, source, compliance);
        if (type.getSeverity() == IStatus.ERROR) {
            throw new ToolFailure("%s is no valid type name: %s".formatted(simpleName, type.getMessage()));
        }

        if (packageName.isEmpty() == false) {
            IStatus pack = JavaConventions.validatePackageName(packageName, source, compliance);
            if (pack.getSeverity() == IStatus.ERROR) {
                throw new ToolFailure("%s is no valid package name: %s".formatted(packageName, pack.getMessage()));
            }

            String prefix = null;
            for (String segment : packageName.split("\\.")) {
                prefix = prefix == null ? segment : prefix + "." + segment;
                if (project.findType(prefix) != null) {
                    throw new ToolFailure(("%s is a type, so %s cannot be a package. create_type creates top-level "
                                           + "types only.").formatted(prefix, packageName));
                }
            }
        }

        if (project.findType(name) != null) {
            throw new ToolFailure("The type %s exists already in %s.".formatted(name, project.getElementName()));
        }
    }

}
