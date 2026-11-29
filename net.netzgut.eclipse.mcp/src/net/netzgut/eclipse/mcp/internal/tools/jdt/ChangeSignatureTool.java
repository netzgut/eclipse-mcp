package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.NewParameter;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.SignatureChange;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.Visibility;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `change_signature`: Eclipse's change signature refactoring for a method or constructor.
@NullMarked
public final class ChangeSignatureTool extends JdtTool {

    private static final String NAME  = "change_signature";
    private static final String TITLE = "Change Signature";

    private static final String DESCRIPTION =
        "Changes the parameters, return type or visibility of a Java method or constructor with Eclipse's change "
                                              + "signature refactoring, and updates every caller and overriding method. parameters is the "
                                              + "full new list in its order: {\"from\": \"old\"} keeps a parameter, with name or type to "
                                              + "change it; {\"name\", \"type\", \"default\"} adds one, and every caller passes default. An "
                                              + "old parameter left out is removed. A returnType that a caller cannot take is refused. "
                                              + "keepDelegate keeps the old signature as a deprecated method that calls the new one. The "
                                              + "change is saved and can be undone with Edit > Undo in Eclipse. Returns the diff and the "
                                              + "compile errors in the changed files afterwards. preview returns the diff without changing "
                                              + "anything. Refused when a touched file has unsaved changes in Eclipse, when the refactoring "
                                              + "reports an error, or when it reports a warning and acceptWarnings is not set.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "parameters": {"type": "array",
                          "description": "The new parameter list in its order; default the parameters as they are",
                          "items": {"type": "object", "additionalProperties": false, "properties": {
                            "from": {"type": "string", "description": "The old parameter this one keeps; absent for an added one"},
                            "name": {"type": "string", "description": "The new name; required for an added parameter"},
                            "type": {"type": "string", "description": "The new type, such as java.util.Locale; required for an added parameter"},
                            "default": {"type": "string", "description": "For an added parameter: the expression every caller passes"}}}},
           "returnType": {"type": "string", "description": "The new return type; not for a constructor"},
           "visibility": {"type": "string", "enum": ["public", "protected", "package", "private"],
                          "description": "The new visibility"},
           "keepDelegate": {"type": "boolean",
                            "description": "Keep the old signature as a deprecated method that calls the new one; default false"},
           %s},
         "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES,
                      Refactorings.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public ChangeSignatureTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        String name = JavaElements.qualifiedName(element);
        if (element instanceof IMethod == false) {
            throw new ToolFailure("%s is a %s. change_signature changes a method or constructor.".formatted(name,
                                                                                                            JavaElements.kind(element)));
        }

        IMethod method = (IMethod) element;
        if (method.isReadOnly()) {
            throw new ToolFailure(name + " is in a library, so its signature cannot change.");
        }

        String returnType = call.arguments().optionalString("returnType");
        if (returnType != null && method.isConstructor()) {
            throw new ToolFailure("%s is a constructor, which has no return type.".formatted(name));
        }

        Visibility visibility = Visibility.named(call.arguments().optionalString("visibility"));
        SignatureChange change = SignatureChange.of(method);
        List<NewParameter> parameters = parameters(call, method, change);
        if (parameters == null && returnType == null && visibility == null) {
            throw new ToolFailure(("The call changes nothing in %s. Give parameters that differ from the old ones, "
                                   + "returnType or visibility.").formatted(name));
        }

        Refactoring refactoring =
            change.refactoring(parameters, returnType, visibility, call.arguments().bool("keepDelegate", false));
        Refactorings.Outcome outcome =
            Refactorings.run(call,
                             Refactorings.Request.of(refactoring,
                                                     "change of signature",
                                                     "Change signature of " + method.getElementName(),
                                                     call.arguments()));

        String signature = change.newSignature();
        if (signature == null) {
            signature = name;
        }

        if (outcome.preview()) {
            return outcome.result("Changing the signature to %s changes %d files.".formatted(signature,
                                                                                             outcome.fileCount()),
                                  call);
        }

        return outcome.result("Changed the signature to %s in %d files. Edit > Undo in Eclipse reverts it.".formatted(signature,
                                                                                                                      outcome.fileCount()),
                              call);
    }

    /// The new parameter list, or `null` when the call keeps the parameters as they are.
    private static @Nullable List<NewParameter> parameters(JdtCall call, //
                                                           IMethod method,
                                                           SignatureChange change) throws ToolFailure {
        if (call.arguments().has("parameters") == false) {
            return null;
        }

        List<SignatureChange.OldParameter> old = change.parameters();
        List<NewParameter> resolved =
            ParameterList.resolve(method.getElementName(), old, call.arguments().objects("parameters"));
        if (ParameterList.unchanged(old, resolved)) {
            return null;
        }

        return resolved;
    }
}
