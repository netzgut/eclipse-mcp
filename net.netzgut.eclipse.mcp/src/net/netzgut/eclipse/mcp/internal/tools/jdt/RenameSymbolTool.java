package net.netzgut.eclipse.mcp.internal.tools.jdt;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.ILocalVariable;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeParameter;
import org.eclipse.jdt.core.refactoring.IJavaRefactorings;
import org.eclipse.jdt.core.refactoring.descriptors.RenameJavaElementDescriptor;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.RefactoringContribution;
import org.eclipse.ltk.core.refactoring.RefactoringCore;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.Edits;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `rename_symbol`: Eclipse's rename refactoring for a type, method, field, variable, type parameter or package, with
/// every reference in the workspace.
@NullMarked
public final class RenameSymbolTool extends JdtTool {

    private static final String NAME  = "rename_symbol";
    private static final String TITLE = "Rename Symbol";

    private static final String DESCRIPTION =
        "Renames a Java type, method, field, local variable, parameter, type parameter or package with "
                                              + "Eclipse's rename refactoring, and updates every reference in the workspace. Renaming a type also "
                                              + "renames its file. Overriding methods are renamed with the method. The change is saved and can be "
                                              + "undone with Edit > Undo in Eclipse. Returns the diff and the compile errors in the changed files "
                                              + "afterwards. preview returns the diff without changing anything. Refused when a touched file has "
                                              + "unsaved changes in Eclipse, when the refactoring reports an error such as a name clash, or when "
                                              + "it reports a warning and acceptWarnings is not set.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "newName": {"type": "string", "description": "The new simple name, such as welcome; the full name for a package"},
           %s},
         "required": ["newName"], "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES,
                      Refactorings.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public RenameSymbolTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String newName = call.arguments().string("newName").strip();
        IJavaElement element = call.symbol();
        String oldName = JavaElements.qualifiedName(element);
        if (element.isReadOnly()) {
            throw new ToolFailure(oldName + " is in a library and cannot be renamed.");
        }

        Refactoring refactoring = refactoring(element, newName);
        Refactorings.Outcome outcome = Refactorings.run(call,
                                                        Refactorings.Request.of(refactoring,
                                                                                "rename",
                                                                                "Rename " + element.getElementName(),
                                                                                call.arguments()));

        String what = "%s %s to %s".formatted(JavaElements.kind(element), oldName, newName);
        String summary =
            "Renamed %s in %d files. Edit > Undo in Eclipse reverts it.".formatted(what, outcome.fileCount());
        if (outcome.preview()) {
            summary = "Renaming %s changes %d files.".formatted(what, outcome.fileCount());
        }

        return outcome.result(summary, call);
    }

    private static Refactoring refactoring(IJavaElement element, //
                                           String newName) throws ToolFailure, CoreException {
        String id = refactoringId(element);
        RefactoringContribution contribution = RefactoringCore.getRefactoringContribution(id);
        if (contribution == null || contribution.createDescriptor() instanceof RenameJavaElementDescriptor == false) {
            throw new ToolFailure("The Java rename refactoring is not available. Is JDT installed?");
        }

        RenameJavaElementDescriptor descriptor = (RenameJavaElementDescriptor) contribution.createDescriptor();
        descriptor.setProject(element.getJavaProject().getElementName());
        descriptor.setJavaElement(element);
        descriptor.setNewName(newName);
        descriptor.setUpdateReferences(true);

        RefactoringStatus status = new RefactoringStatus();
        Refactoring refactoring = descriptor.createRefactoring(status);
        if (refactoring == null || status.hasError()) {
            throw new ToolFailure("Eclipse cannot rename %s: %s".formatted(JavaElements.qualifiedName(element),
                                                                           Edits.messages(status)));
        }

        return refactoring;
    }

    private static String refactoringId(IJavaElement element) throws ToolFailure, CoreException {
        return switch (element) {
            case IType _ -> IJavaRefactorings.RENAME_TYPE;
            case IMethod method when method.isConstructor() -> throw new ToolFailure("A constructor is renamed with its class. Rename the type instead.");
            case IMethod _ -> IJavaRefactorings.RENAME_METHOD;
            case IField field when field.isEnumConstant() -> IJavaRefactorings.RENAME_ENUM_CONSTANT;
            case IField _ -> IJavaRefactorings.RENAME_FIELD;
            case ILocalVariable _ -> IJavaRefactorings.RENAME_LOCAL_VARIABLE;
            case ITypeParameter _ -> IJavaRefactorings.RENAME_TYPE_PARAMETER;
            case IPackageFragment _ -> IJavaRefactorings.RENAME_PACKAGE;
            default -> throw new ToolFailure("%s is a %s, which rename_symbol cannot rename.".formatted(JavaElements.qualifiedName(element),
                                                                                                        JavaElements.kind(element)));
        };
    }
}
