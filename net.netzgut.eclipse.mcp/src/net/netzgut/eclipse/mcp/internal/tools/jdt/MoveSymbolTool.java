package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.time.Duration;
import java.util.Arrays;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.refactoring.IJavaRefactorings;
import org.eclipse.jdt.core.refactoring.descriptors.JavaRefactoringDescriptor;
import org.eclipse.jdt.core.refactoring.descriptors.MoveDescriptor;
import org.eclipse.jdt.core.refactoring.descriptors.MoveStaticMembersDescriptor;
import org.eclipse.ltk.core.refactoring.IUndoManager;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.RefactoringContribution;
import org.eclipse.ltk.core.refactoring.RefactoringCore;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.Edits;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.Packages;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `move_symbol`: Eclipse's move refactoring for a top-level type to a package, or a static member to another class.
@NullMarked
public final class MoveSymbolTool extends JdtTool {

    static final String KINDS =
        "move_symbol moves a top-level type to a package, or a static method, field or constant to another class.";

    private static final String   CREATE_PACKAGE = "Create package ";
    private static final Duration CLEANUP_TIME   = Duration.ofSeconds(10L);

    private static final String NAME  = "move_symbol";
    private static final String TITLE = "Move Symbol";

    private static final String DESCRIPTION =
        "Moves a Java symbol with Eclipse's move refactoring and updates every reference in the workspace. A "
                                              + "top-level type moves to package, with its file; a missing package is created. A static "
                                              + "method, field or constant moves to targetType; keepDelegate leaves a deprecated delegate at the "
                                              + "old place. The change is saved and can be undone with Edit > Undo in Eclipse. Returns the "
                                              + "diff and the compile errors in the changed files afterwards. preview returns the diff without "
                                              + "changing anything. Refused when a touched file has unsaved changes in Eclipse, when the "
                                              + "refactoring reports an error, or when it reports a warning and acceptWarnings is not set.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "package": {"type": "string", "description": "For a type: the package to move it to, such as com.x.billing"},
           "sourceFolder": {"type": "string",
                            "description": "For a type: the source folder of the package, for one in another folder or project; default the type's own"},
           "targetType": {"type": "string", "description": "For a static member: the full name of the class to move it to"},
           "keepDelegate": {"type": "boolean",
                            "description": "For a static member: leave a deprecated delegate at the old place; default false"},
           %s},
         "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES,
                      Refactorings.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public MoveSymbolTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        String name = JavaElements.qualifiedName(element);
        if (element.isReadOnly()) {
            throw new ToolFailure(name + " is in a library and cannot be moved.");
        }

        return switch (element) {
            case IType type when type.getDeclaringType() == null -> moveType(call, type);
            case IMethod method when method.isConstructor() -> throw new ToolFailure("A constructor moves with its "
                                                                                     + "class. "
                                                                                     + KINDS);
            case IMethod method when Flags.isStatic(method.getFlags()) -> moveMember(call, method);
            case IField field when field.isEnumConstant() -> throw new ToolFailure("An enum constant stays in its "
                                                                                   + "enum. "
                                                                                   + KINDS);
            case IField field when isStatic(field) -> moveMember(call, field);
            default -> throw new ToolFailure("%s is a %s. %s".formatted(name, describe(element), KINDS));
        };
    }

    private static ToolResult moveType(JdtCall call, //
                                       IType type) throws ToolFailure, CoreException {
        String packageName = call.arguments().optionalString("package");
        if (packageName == null || packageName.isBlank()) {
            throw new ToolFailure("Name the package to move %s to with package.".formatted(type.getElementName()));
        }

        ICompilationUnit unit = type.getCompilationUnit();
        if (unit == null) {
            throw new ToolFailure(type.getElementName() + " has no source file to move.");
        }

        IType[] types = unit.getTypes();
        if (types.length > 1) {
            String names = String.join(", ", Arrays.stream(types).map(IType::getElementName).toList());
            throw new ToolFailure(("%s holds the types %s, and move_symbol moves the whole file. Move the other types "
                                   + "to files of their own first.").formatted(unit.getElementName(), names));
        }

        IPackageFragmentRoot root = sourceFolder(call, type);
        IPackageFragment destination = root.getPackageFragment(packageName.strip());
        if (destination.equals(type.getPackageFragment())) {
            throw new ToolFailure("%s is already in %s.".formatted(type.getElementName(),
                                                                   destination.getElementName()));
        }

        // A move from a descriptor has no one to ask whether to overwrite, so it must not meet a file of the same name
        if (destination.getCompilationUnit(unit.getElementName()).exists()) {
            throw new ToolFailure("%s already holds a %s. Nothing was changed.".formatted(destination.getElementName(),
                                                                                          unit.getElementName()));
        }

        boolean preview = call.arguments().bool("preview", false);
        boolean created = false;
        if (destination.exists() == false) {
            if (preview) {
                throw new ToolFailure(("The package %s does not exist yet, so there is nothing to preview against. The "
                                       + "same call without preview creates it and moves %s.").formatted(destination.getElementName(),
                                                                                                         type.getElementName()));
            }

            createPackage(call, destination);
            created = true;
        }

        RefactoringContribution contribution = RefactoringCore.getRefactoringContribution(IJavaRefactorings.MOVE);
        MoveDescriptor descriptor = (MoveDescriptor) contribution.createDescriptor();
        descriptor.setProject(type.getJavaProject().getElementName());
        descriptor.setMoveResources(new IFile[0], new IFolder[0], new ICompilationUnit[] { unit });
        descriptor.setDestination(destination);
        descriptor.setUpdateReferences(true);
        descriptor.setUpdateQualifiedNames(false);

        String what = "%s to %s".formatted(type.getFullyQualifiedName(), destination.getElementName());
        Refactorings.Outcome outcome;
        try {
            outcome = run(call, descriptor, "Move " + type.getElementName());
        }
        catch (ToolFailure e) {
            if (created && removeCreatedPackage(call, destination) == false) {
                throw new ToolFailure(e.getMessage()
                                      + " The package %s was created; Edit > Undo in Eclipse removes it.".formatted(destination.getElementName()));
            }
            throw e;
        }

        if (outcome.preview()) {
            return outcome.result("Moving %s changes %d files.".formatted(what, outcome.fileCount()), call);
        }

        String undo =
            created ? " The package was created as a step of its own: Edit > Undo in Eclipse reverts the move, a second one the package."
                    : " Edit > Undo in Eclipse reverts it.";
        return outcome.result("Moved %s in %d files.%s".formatted(what, outcome.fileCount(), undo), call);
    }

    private static ToolResult moveMember(JdtCall call, //
                                         IMember member) throws ToolFailure, CoreException {
        String targetName = call.arguments().optionalString("targetType");
        if (targetName == null || targetName.isBlank()) {
            throw new ToolFailure("Name the class to move %s to with targetType.".formatted(member.getElementName()));
        }

        IType target = member.getJavaProject().findType(targetName.strip());
        if (target == null || target.exists() == false) {
            throw new ToolFailure("No type %s in %s or the projects it depends on.".formatted(targetName.strip(),
                                                                                              member.getJavaProject()
                                                                                                    .getElementName()));
        }

        if (target.isReadOnly()) {
            throw new ToolFailure(targetName.strip() + " is in a library, so nothing can move into it.");
        }

        boolean keepDelegate = call.arguments().bool("keepDelegate", false);
        RefactoringContribution contribution =
            RefactoringCore.getRefactoringContribution(IJavaRefactorings.MOVE_STATIC_MEMBERS);
        MoveStaticMembersDescriptor descriptor = (MoveStaticMembersDescriptor) contribution.createDescriptor();
        descriptor.setProject(member.getJavaProject().getElementName());
        descriptor.setMembers(new IMember[] { member });
        descriptor.setDestinationType(target);
        descriptor.setKeepOriginal(keepDelegate);
        descriptor.setDeprecateDelegate(keepDelegate);

        String what = "%s to %s".formatted(JavaElements.qualifiedName(member), target.getFullyQualifiedName());
        Refactorings.Outcome outcome = run(call, descriptor, "Move " + member.getElementName());
        if (outcome.preview()) {
            return outcome.result("Moving %s changes %d files.".formatted(what, outcome.fileCount()), call);
        }

        return outcome.result("Moved %s in %d files. Edit > Undo in Eclipse reverts it.".formatted(what,
                                                                                                   outcome.fileCount()),
                              call);
    }

    private static Refactorings.Outcome run(JdtCall call, //
                                            JavaRefactoringDescriptor descriptor,
                                            String undoName) throws ToolFailure, CoreException {
        RefactoringStatus status = new RefactoringStatus();
        Refactoring refactoring = descriptor.createRefactoring(status);
        if (refactoring == null || status.hasError()) {
            throw new ToolFailure("Eclipse cannot set up the move: " + Edits.messages(status));
        }

        return Refactorings.run(call, Refactorings.Request.of(refactoring, "move", undoName, call.arguments()));
    }

    /// The source folder `sourceFolder` names, or the type's own.
    private static IPackageFragmentRoot sourceFolder(JdtCall call, //
                                                     IType type) throws ToolFailure {
        String path = call.arguments().optionalString("sourceFolder");
        if (path == null) {
            return (IPackageFragmentRoot) type.getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
        }

        IResource resource = call.paths().resource(path);
        IPackageFragmentRoot root = root(resource);
        if (root == null || root.exists() == false) {
            throw new ToolFailure(path + " is not a source folder of a Java project.");
        }

        return root;
    }

    private static @Nullable IPackageFragmentRoot root(IResource resource) {
        if (resource instanceof IProject project) {
            IJavaProject javaProject = JavaCore.create(project);
            return javaProject.getPackageFragmentRoot(project);
        }

        if (JavaCore.create(resource) instanceof IPackageFragmentRoot root) {
            return root;
        }

        return null;
    }

    /// Creates the package as a step of its own on the undo stack.
    ///
    /// @throws ToolFailure when the package was not created in time; the message says whether it exists
    private static void createPackage(JdtCall call, //
                                      IPackageFragment fragment) throws ToolFailure {
        String name = fragment.getElementName();
        ISchedulingRule rule = ResourcesPlugin.getWorkspace().getRoot();
        Jobs.Outcome<Boolean> outcome = Jobs.run(CREATE_PACKAGE + name, rule, call.context(), call.deadline(), monitor -> {
            Edits.perform(Packages.create(fragment), CREATE_PACKAGE + name, rule, monitor);
            return Boolean.TRUE;
        });
        if (outcome instanceof Jobs.Outcome.Completed<Boolean>) {
            return;
        }

        if (outcome instanceof Jobs.Outcome.StillRunning<Boolean>) {
            throw new ToolFailure(("The package %s is still being created in Eclipse, and nothing was moved. Check "
                                   + "whether it exists before calling again.").formatted(name));
        }

        if (Boolean.TRUE.equals(Jobs.value(outcome))) {
            throw new ToolFailure(("The package %s was created, but the time ran out before the move. Nothing was "
                                   + "moved; Edit > Undo in Eclipse removes the package.").formatted(name));
        }

        throw new ToolFailure("The package %s could not be created in time; nothing was moved.".formatted(name));
    }

    /// Undoes the creation of the package while it is still empty and its creation is the last step on the undo stack.
    ///
    /// @return whether the package is gone
    private static boolean removeCreatedPackage(JdtCall call, //
                                                IPackageFragment fragment) {
        // The undo stack names the step after the change, which does not name the package
        String undoName = Packages.create(fragment).getName();
        ISchedulingRule rule = ResourcesPlugin.getWorkspace().getRoot();
        // The move may have been refused because the call's time ran out, so the cleanup gets time of its own
        Jobs.Deadline deadline = Jobs.Deadline.after(CLEANUP_TIME);
        try {
            Jobs.Outcome<Boolean> outcome = Jobs.run("Remove package " + fragment.getElementName(),
                                                     rule,
                                                     call.context(),
                                                     deadline,
                                                     monitor -> {
                                                         IUndoManager undo = RefactoringCore.getUndoManager();
                                                         if (undoName.equals(undo.peekUndoName())
                                                             && fragment.getResource() instanceof IFolder folder
                                                             && folder.members().length == 0) {
                                                             undo.performUndo(null, monitor);
                                                         }
                                                         return Boolean.valueOf(fragment.exists() == false);
                                                     });
            return Boolean.TRUE.equals(Jobs.value(outcome));
        }
        catch (ToolFailure _) {
            // The refusal of the move is the answer; the caller then says the package is still there
            return false;
        }
    }

    private static boolean isStatic(IField field) throws JavaModelException {
        return Flags.isStatic(field.getFlags()) || field.getDeclaringType().isInterface();
    }

    private static String describe(IJavaElement element) throws JavaModelException {
        if (element instanceof IType type && type.getDeclaringType() != null) {
            return "nested type";
        }

        if (element instanceof IMember) {
            return "instance " + JavaElements.kind(element);
        }

        return JavaElements.kind(element);
    }
}
