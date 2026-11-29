package net.netzgut.eclipse.mcp.internal.tools.jdt;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.ILocalVariable;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.Inlinings;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `inline_symbol`: Eclipse's inline refactoring for a method, a local variable or a constant, at every use.
@NullMarked
public final class InlineSymbolTool extends JdtTool {

    static final String KINDS = "inline_symbol inlines a method, a local variable or a constant.";

    private static final String NAME  = "inline_symbol";
    private static final String TITLE = "Inline Symbol";

    private static final String DESCRIPTION =
        "Inlines a Java method, local variable or constant (a static final field with an initializer) at every use "
                                              + "with Eclipse's inline refactoring, and removes the declaration. keepDeclaration keeps a method "
                                              + "or constant, such as one also used outside the workspace. The change is saved and can be undone "
                                              + "with Edit > Undo in Eclipse. Returns the diff and the compile errors in the changed files "
                                              + "afterwards. preview returns the diff without changing anything. Refused when a touched file has "
                                              + "unsaved changes in Eclipse, when the refactoring reports an error, or when it reports a warning "
                                              + "and acceptWarnings is not set.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "keepDeclaration": {"type": "boolean",
                               "description": "Keep the method or constant after inlining; default false. Not for a local variable."},
           %s},
         "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES,
                      Refactorings.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public InlineSymbolTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        boolean keepDeclaration = call.arguments().bool("keepDeclaration", false);
        IJavaElement element = call.symbol();
        String name = JavaElements.qualifiedName(element);
        if (element.isReadOnly()) {
            throw new ToolFailure(name + " is in a library and cannot be inlined.");
        }

        Refactoring refactoring = refactoring(element, keepDeclaration);
        Refactorings.Outcome outcome = Refactorings.run(call,
                                                        Refactorings.Request.of(refactoring,
                                                                                "inline",
                                                                                "Inline " + element.getElementName(),
                                                                                call.arguments()));

        String what = "%s %s".formatted(JavaElements.kind(element), name);
        String summary =
            "Inlined %s in %d files. Edit > Undo in Eclipse reverts it.".formatted(what, outcome.fileCount());
        if (outcome.preview()) {
            summary = "Inlining %s changes %d files.".formatted(what, outcome.fileCount());
        }

        return outcome.result(summary, call);
    }

    private static Refactoring refactoring(IJavaElement element, //
                                           boolean keepDeclaration) throws ToolFailure, CoreException {
        return switch (element) {
            case IMethod method when method.isConstructor() -> throw new ToolFailure("A constructor cannot be inlined. "
                                                                                     + KINDS);
            case IMethod method -> Inlinings.method(method, keepDeclaration);
            case ILocalVariable local when keepDeclaration -> throw new ToolFailure(("Inlining the local variable %s "
                                                                                     + "always removes it, so keepDeclaration does not apply.").formatted(local.getElementName()));
            case ILocalVariable local -> Inlinings.local(local);
            case IField field when isConstant(field) -> Inlinings.constant(field, keepDeclaration);
            case IField field -> throw new ToolFailure(("%s is not a constant: only a static final field with an "
                                                        + "initializer can be inlined. %s").formatted(field.getElementName(),
                                                                                                      KINDS));
            default -> throw new ToolFailure("%s is a %s. %s".formatted(JavaElements.qualifiedName(element),
                                                                        JavaElements.kind(element),
                                                                        KINDS));
        };
    }

    private static boolean isConstant(IField field) throws CoreException {
        if (field.isEnumConstant()) {
            return false;
        }

        // A field of an interface is static and final without saying so
        int flags = field.getFlags();
        return field.getDeclaringType().isInterface() || (Flags.isStatic(flags) && Flags.isFinal(flags));
    }
}
