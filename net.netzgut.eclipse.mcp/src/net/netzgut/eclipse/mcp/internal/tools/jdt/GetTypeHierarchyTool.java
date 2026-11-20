package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_type_hierarchy`: the superclasses and interfaces of a type, and its subtypes in the workspace.
@NullMarked
public final class GetTypeHierarchyTool extends JdtTool {

    private static final String NAME  = "get_type_hierarchy";
    private static final String TITLE = "Get Type Hierarchy";

    private static final String DESCRIPTION =
        "Shows the type hierarchy of a Java type: its superclass chain, all interfaces it implements, and "
                                              + "all subtypes and implementations in the workspace. For a method or field it uses the declaring "
                                              + "type. The subtypes are paged.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "direction": {"type": "string", "enum": ["supertypes", "subtypes", "both"],
                         "description": "Which side of the hierarchy; default both"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800, "description": "Stop after this long and return what was found; default 120"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page of subtypes"}},
         "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = outputSchema();

    public GetTypeHierarchyTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    private static JsonObject outputSchema() {
        JsonObject schema = ListResult.outputSchema("subtypes", JavaElements.SCHEMA);
        JsonObject properties = schema.getAsJsonObject("properties");
        properties.add("type", JsonParser.parseString(JavaElements.SCHEMA));
        properties.add("superclasses",
                       JsonParser.parseString("""
                                              {"type": "array", "items": %s, "description": "Nearest first"}"""
                                                                             .formatted(JavaElements.SCHEMA)));
        properties.add("interfaces",
                       JsonParser.parseString("""
                                              {"type": "array", "items": %s}""".formatted(JavaElements.SCHEMA)));
        schema.getAsJsonArray("required").add("type");
        return schema;
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IType type = type(call.symbol());
        String direction = call.arguments().optionalString("direction");
        if (direction == null) {
            direction = "both";
        }

        boolean supertypes = direction.equals("subtypes") == false;
        boolean subtypes = direction.equals("supertypes") == false;

        ITypeHierarchy hierarchy;
        if (subtypes) {
            hierarchy = type.newTypeHierarchy(call.monitor());
        }
        else {
            hierarchy = type.newSupertypeHierarchy(call.monitor());
        }

        JavaElements.Located self = call.locate(type);
        List<String> header = new ArrayList<>();
        header.add("%s %s %s".formatted(self.kind(), self.qualifiedName(), self.location()));

        List<JavaElements.Located> below = new ArrayList<>();
        if (subtypes) {
            for (IType subtype : hierarchy.getAllSubtypes(type)) {
                below.add(call.locate(subtype));
            }
            below.sort(Comparator.comparing(JavaElements.Located::qualifiedName));
        }

        Page<JavaElements.Located> page = Page.of(below, call.arguments(), Page.DEFAULT_LIMIT);
        ListResult<JavaElements.Located> result = ListResult.of(page, "subtypes");
        result.extra("type", self.json());

        if (supertypes) {
            JsonArray superclasses = new JsonArray();
            List<String> chain = new ArrayList<>();
            for (IType superclass : hierarchy.getAllSuperclasses(type)) {
                JavaElements.Located located = call.locate(superclass);
                superclasses.add(located.json());
                chain.add(located.qualifiedName());
            }

            JsonArray interfaces = new JsonArray();
            List<String> implemented = new ArrayList<>();
            for (IType superInterface : hierarchy.getAllSuperInterfaces(type)) {
                JavaElements.Located located = call.locate(superInterface);
                interfaces.add(located.json());
                implemented.add(located.qualifiedName());
            }

            result.extra("superclasses", superclasses);
            result.extra("interfaces", interfaces);

            if (chain.isEmpty() == false) {
                header.add("extends " + String.join(" < ", chain));
            }

            if (implemented.isEmpty() == false) {
                header.add("implements " + String.join(", ", implemented));
            }
        }

        if (subtypes) {
            header.add("%d subtypes in the workspace.".formatted(below.size()));
        }

        return call.list(result.summary(String.join("\n", header)) //
                               .line(located -> "  %s %s %s".formatted(located.kind(),
                                                                       located.qualifiedName(),
                                                                       located.location())) //
                               .json(JavaElements.Located::json));
    }

    /// The type itself, or the type that declares a member.
    private static IType type(IJavaElement element) throws ToolFailure {
        if (element instanceof IType type) {
            return type;
        }

        if (element instanceof IMember member) {
            IType declaring = member.getDeclaringType();
            if (declaring != null) {
                return declaring;
            }
        }

        throw new ToolFailure("%s is a %s, not a type or a member of one.".formatted(JavaElements.qualifiedName(element),
                                                                                     JavaElements.kind(element)));
    }
}
