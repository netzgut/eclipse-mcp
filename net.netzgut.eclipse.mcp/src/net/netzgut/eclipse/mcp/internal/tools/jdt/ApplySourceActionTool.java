package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.SourceRange;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.MemberPattern;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.SourceActions;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.SourceActions.Action;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `apply_source_action`: Eclipse's Source menu on a type. Overrides, getters and setters, constructors, `equals` and
/// `hashCode`, and `toString`, generated with the project's code style.
@NullMarked
public final class ApplySourceActionTool extends JdtTool {

    private static final String NAME  = "apply_source_action";
    private static final String TITLE = "Apply Source Action";

    private static final String DESCRIPTION =
        "Generates members in a Java type as Eclipse's Source menu does, with the project's code templates, "
                                              + "comments and formatter. action override implements inherited methods, every abstract "
                                              + "one unless methods names them; accessors writes getters and setters for fields; "
                                              + "constructor writes one from fields, or one per named super constructor; "
                                              + "equalsHashCode and toString use fields, by default every field that is neither static nor "
                                              + "transient, in the style last chosen in Eclipse's dialog. A member that exists is refused "
                                              + "unless replace is true. The change is saved and can be undone with Edit > Undo in "
                                              + "Eclipse. Returns the diff and the compile errors after the change.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "action": {"type": "string", "enum": ["override", "accessors", "constructor", "equalsHashCode", "toString"],
                      "description": "What to generate"},
           "fields": {"type": "array", "items": {"type": "string"},
                      "description": "Field names. For accessors, generated in the order the type declares them; for constructor, equalsHashCode and toString, used in the order given"},
           "getters": {"type": "boolean", "description": "For accessors: generate getters; default true"},
           "setters": {"type": "boolean", "description": "For accessors: generate setters; default true"},
           "methods": {"type": "array", "items": {"type": "string"},
                       "description": "For override: inherited methods, such as run or compareTo(Object); default every abstract one"},
           "superConstructors": {"type": "array", "items": {"type": "string"},
                                 "description": "For constructor: super constructors to call, by parameters, such as () or (String, int)"},
           "after": {"type": "string",
                     "description": "A member of the type to insert after, such as name or greet(String); default the end of the type"},
           "replace": {"type": "boolean",
                       "description": "Generate a member that exists again, replacing it; default false"},
           "preview": {"type": "boolean", "description": "Return the diff without changing anything; default false"}},
         "required": ["action"], "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    /// The arguments each action takes beyond the symbol, `after`, `replace` and `preview`.
    private static final Map<Action, Set<String>> ARGUMENTS =
        Map.of(Action.OVERRIDE, Set.of("methods"),
               Action.ACCESSORS, Set.of("fields", "getters", "setters"),
               Action.CONSTRUCTOR, Set.of("fields", "superConstructors"),
               Action.EQUALS_HASH_CODE, Set.of("fields"),
               Action.TO_STRING, Set.of("fields"));

    private static final List<String> SPECIFIC =
        List.of("fields", "getters", "setters", "methods", "superConstructors");

    public ApplySourceActionTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String argument = call.arguments().string("action");
        Action action = Action.of(argument);
        if (action == null) {
            throw new ToolFailure("Unknown action " + argument + ".");
        }

        for (String name : SPECIFIC) {
            if (call.arguments().has(name) && ARGUMENTS.get(action).contains(name) == false) {
                throw new ToolFailure("%s does not apply to %s.".formatted(name, action.argument()));
            }
        }

        IType type = type(call.symbol());
        refuseKind(type, action);

        List<IField> fields = fields(type, call.arguments().strings("fields"), action);
        boolean getters = call.arguments().bool("getters", true);
        boolean setters = call.arguments().bool("setters", true);
        if (action == Action.ACCESSORS) {
            if (fields.isEmpty()) {
                throw new ToolFailure("accessors needs fields.");
            }
            if (getters == false && setters == false) {
                throw new ToolFailure("With getters and setters both false there is nothing to generate.");
            }
        }

        String after = call.arguments().optionalString("after");
        SourceActions.Request request = new SourceActions.Request(action,
                                                                  type,
                                                                  fields,
                                                                  getters,
                                                                  setters,
                                                                  patterns(call.arguments().strings("methods")),
                                                                  patterns(call.arguments().strings("superConstructors")),
                                                                  after == null ? null : insertBefore(type, after),
                                                                  call.arguments().bool("replace", false));
        String undoName = undoName(action);
        SourceActions.Generation generation = SourceActions.refactoring(request, undoName);
        Refactorings.Outcome outcome = Refactorings.run(call,
                                                        new Refactorings.Request(generation,
                                                                                 "source action",
                                                                                 undoName,
                                                                                 call.arguments().bool("preview", false),
                                                                                 false));

        String members = String.join(", ", generation.generated());
        String summary = outcome.preview() ? "Would generate %s in %s.".formatted(members, type.getElementName())
            : "Generated %s in %s. Edit > Undo in Eclipse reverts it.".formatted(members, type.getElementName());
        return outcome.result(summary, call);
    }

    private static IType type(IJavaElement element) throws ToolFailure {
        if (element instanceof IType type) {
            if (type.isReadOnly() || type.getCompilationUnit() == null) {
                throw new ToolFailure(type.getFullyQualifiedName('.') + " is in a library and cannot be changed.");
            }

            return type;
        }

        throw new ToolFailure("%s is a %s; apply_source_action needs a type.".formatted(JavaElements.qualifiedName(element),
                                                                                     JavaElements.kind(element)));
    }

    private static void refuseKind(IType type, //
                                   Action action) throws ToolFailure, CoreException {
        String name = type.getElementName();
        if ((type.isInterface() || type.isAnnotation()) && action != Action.OVERRIDE) {
            throw new ToolFailure("%s is an interface; only override applies to it.".formatted(name));
        }

        if (type.isRecord() && (action == Action.ACCESSORS
                                || action == Action.CONSTRUCTOR
                                || action == Action.EQUALS_HASH_CODE)) {
            throw new ToolFailure("%s is a record, which has its accessors, constructor, equals and hashCode already.".formatted(name));
        }

        if (type.isEnum() && action == Action.EQUALS_HASH_CODE) {
            throw new ToolFailure("%s is an enum; java.lang.Enum declares equals and hashCode final.".formatted(name));
        }
    }

    private static List<IField> fields(IType type, //
                                       List<String> names,
                                       Action action) throws ToolFailure, CoreException {
        List<IField> fields = new ArrayList<>();
        for (String name : names) {
            IField field = type.getField(name);
            if (field.exists() == false || field.isEnumConstant()) {
                List<String> known = new ArrayList<>();
                for (IField declared : type.getFields()) {
                    if (declared.isEnumConstant() == false) {
                        known.add(declared.getElementName());
                    }
                }
                throw new ToolFailure("%s declares no field %s. Its fields: %s.".formatted(type.getElementName(),
                                                                                         name,
                                                                                         known.isEmpty() ? "none"
                                                                                             : String.join(", ", known)));
            }

            if (action != Action.ACCESSORS && Flags.isStatic(field.getFlags())) {
                throw new ToolFailure("%s is static; %s uses instance fields only.".formatted(name, action.argument()));
            }

            fields.add(field);
        }

        return fields;
    }

    private static List<MemberPattern> patterns(List<String> written) {
        return written.stream().map(MemberPattern::parse).toList();
    }

    /// The member after the one `after` names, to insert before; absent when that one is the last.
    private static @Nullable IJavaElement insertBefore(IType type, //
                                                       String after) throws ToolFailure, CoreException {
        MemberPattern pattern = MemberPattern.parse(after).simple();
        List<IMember> members = new ArrayList<>();
        for (IJavaElement child : type.getChildren()) {
            if (child instanceof IMember member) {
                members.add(member);
            }
        }

        List<IMember> matches = new ArrayList<>();
        for (IMember member : members) {
            if (matches(member, pattern)) {
                matches.add(member);
            }
        }

        if (matches.isEmpty()) {
            List<String> names = members.stream().map(ApplySourceActionTool::label).toList();
            throw new ToolFailure("%s has no member %s. Its members: %s.".formatted(type.getElementName(),
                                                                                   after,
                                                                                   String.join(", ", names)));
        }

        if (matches.size() > 1) {
            List<String> names = matches.stream().map(ApplySourceActionTool::label).toList();
            throw new ToolFailure("after matches %d members: %s. Add the parameter types.".formatted(matches.size(),
                                                                                                    String.join(", ",
                                                                                                                names)));
        }

        // Fields declared together, as in int a, b; are separate members of one declaration: skip to its end
        int index = members.indexOf(matches.getFirst());
        while (index + 1 < members.size() && sameDeclaration(members.get(index), members.get(index + 1))) {
            index++;
        }

        return index + 1 < members.size() ? members.get(index + 1) : null;
    }

    /// Whether `next` is a field of the same declaration as `field`, as `b` is of `a` in `int a, b;`: no semicolon
    /// lies between them.
    private static boolean sameDeclaration(IMember field, //
                                           IMember next) throws JavaModelException {
        if (field instanceof IField == false || next instanceof IField == false) {
            return false;
        }

        ICompilationUnit unit = field.getCompilationUnit();
        String source = unit == null ? null : unit.getSource();
        ISourceRange first = field.getNameRange();
        ISourceRange second = next.getNameRange();
        if (source == null || SourceRange.isAvailable(first) == false || SourceRange.isAvailable(second) == false) {
            return false;
        }

        int end = first.getOffset() + first.getLength();
        return end <= second.getOffset() && source.substring(end, second.getOffset()).indexOf(';') < 0;
    }

    private static boolean matches(IMember member, //
                                   MemberPattern pattern) {
        if (member instanceof IMethod method) {
            return pattern.matches(method.getElementName(), parameters(method));
        }

        return pattern.parameters() == null && pattern.name().equals(member.getElementName());
    }

    private static String label(IMember member) {
        if (member instanceof IMethod method) {
            return method.getElementName() + "(" + String.join(", ", parameters(method)) + ")";
        }

        return member.getElementName();
    }

    /// The simple, erased parameter types of a source method, such as `String`.
    private static List<String> parameters(IMethod method) {
        return Arrays.stream(method.getParameterTypes())
                     .map(signature -> Signature.getSimpleName(Signature.toString(Signature.getTypeErasure(signature))))
                     .toList();
    }

    private static String undoName(Action action) {
        return switch (action) {
            case OVERRIDE -> "Override/Implement Methods";
            case ACCESSORS -> "Generate Getters and Setters";
            case CONSTRUCTOR -> "Generate Constructor";
            case EQUALS_HASH_CODE -> "Generate hashCode() and equals()";
            case TO_STRING -> "Generate toString()";
        };
    }
}
