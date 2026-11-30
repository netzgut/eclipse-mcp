package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchMatch;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.MethodReferences;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.Overrides;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `find_implementations`: the subtypes of a type, or the methods that override a method, in the workspace.
///
/// Lambdas and method references count only with `lambdas: true`, because the method references take a search over
/// every method reference in the workspace.
@NullMarked
public final class FindImplementationsTool extends JdtTool {

    private static final String NAME  = "find_implementations";
    private static final String TITLE = "Find Implementations";

    private static final String DESCRIPTION =
        "Lists what implements a Java type or method in the workspace. For a type: its subtypes at every "
                                              + "level, with abstract, anonymous and local classes marked. For a method: the methods that "
                                              + "override it, generic ones included. With lambdas: true it adds the lambdas and method "
                                              + "references that implement a functional interface, which takes longer.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "lambdas": {"type": "boolean", "description": "Add lambdas and method references; default false"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800, "description": "Stop after this long and return what was found; default 120"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA = outputSchema();

    /// One implementation.
    ///
    /// @param label what it is, such as `abstract class`, `lambda` or `method reference`
    /// @param json its structured content
    record Implementation(String label, String qualifiedName, String location, String text, JsonObject json) {
    }

    public FindImplementationsTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    private static JsonObject outputSchema() {
        JsonObject item = JsonParser.parseString(JavaElements.SCHEMA).getAsJsonObject();
        item.getAsJsonObject("properties")
            .add("implementation",
                 JsonParser.parseString("""
                                        {"type": "string",
                                         "description": "What it is, such as abstract class, anonymous class, lambda or method reference"}"""));
        item.getAsJsonArray("required").add("implementation");
        JsonObject schema = ListResult.outputSchema("implementations", item.toString());
        schema.getAsJsonObject("properties").add("target", JsonParser.parseString(JavaElements.SCHEMA));
        schema.getAsJsonArray("required").add("target");
        return schema;
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        boolean lambdas = call.arguments().bool("lambdas", false);

        IType type;
        @Nullable IMethod method = null;
        if (element instanceof IType asType) {
            type = asType;
        }
        else if (element instanceof IMethod asMethod && asMethod.getDeclaringType() != null) {
            method = asMethod;
            type = asMethod.getDeclaringType();
        }
        else {
            throw new ToolFailure("%s is a %s. find_implementations takes a type or a method."
                                                                                     .formatted(JavaElements.qualifiedName(element),
                                                                                                JavaElements.kind(element)));
        }

        ITypeHierarchy hierarchy = type.newTypeHierarchy(call.monitor());
        List<Implementation> found = new ArrayList<>();
        for (IType subtype : hierarchy.getAllSubtypes(type)) {
            if (subtype.isLambda()) {
                if (lambdas) {
                    found.add(implementation("lambda", subtype, call));
                }
            }
            else if (method == null) {
                found.add(implementation(typeLabel(subtype), subtype, call));
            }
            else {
                IMethod overriding = Overrides.in(subtype, method, hierarchy);
                if (overriding != null) {
                    found.add(implementation(Flags.isAbstract(overriding.getFlags()) ? "abstract method" : "method",
                                             overriding,
                                             call));
                }
            }
        }

        if (lambdas && type.isInterface() && (method == null || Flags.isAbstract(method.getFlags()))) {
            found.addAll(methodReferences(type, call));
        }

        found.sort(Comparator.comparing(Implementation::qualifiedName).thenComparing(Implementation::location));

        JavaElements.Located target = call.locate(method == null ? type : method);
        String counts = found.stream()
                             .collect(Collectors.groupingBy(Implementation::label, LinkedHashMap::new, Collectors.counting()))
                             .entrySet()
                             .stream()
                             .map(entry -> entry.getValue() + " " + entry.getKey())
                             .collect(Collectors.joining(", "));
        String summary = found.isEmpty()
            ? "No implementations of %s in the workspace.".formatted(target.qualifiedName())
            : "%d implementations of %s: %s.".formatted(found.size(), target.qualifiedName(), counts);
        if (lambdas == false) {
            summary = summary + " Lambdas and method references are left out; pass lambdas: true for them.";
        }

        Page<Implementation> page = Page.of(found, call.arguments(), Page.DEFAULT_LIMIT);
        return call.list(ListResult.of(page, "implementations") //
                                   .summary(summary) //
                                   .extra("target", target.json()) //
                                   .line(Implementation::text) //
                                   .json(Implementation::json));
    }

    private static Implementation implementation(String label, //
                                                 IJavaElement element,
                                                 JdtCall call) throws CoreException {
        JavaElements.Located located = call.locate(element);
        JsonObject json = located.json();
        json.addProperty("implementation", label);
        return new Implementation(label,
                                  located.qualifiedName(),
                                  located.location(),
                                  "  %s %s %s".formatted(label, located.qualifiedName(), located.location()),
                                  json);
    }

    private static String typeLabel(IType type) throws CoreException {
        if (type.isAnonymous()) {
            return "anonymous class";
        }

        String kind = JavaElements.kind(type);
        if (type.isLocal()) {
            return "local " + kind;
        }

        if (type.isClass() && Flags.isAbstract(type.getFlags())) {
            return "abstract class";
        }

        return kind;
    }

    private static List<Implementation> methodReferences(IType type, //
                                                         JdtCall call) throws CoreException {
        IJavaSearchScope scope = SearchEngine.createJavaSearchScope(JavaElements.javaProjects(), IJavaSearchScope.SOURCES);
        List<SearchMatch> matches = new ArrayList<>();
        call.collect(() -> MethodReferences.search(scope, matches, call.monitor()));

        List<Implementation> found = new ArrayList<>();
        for (MethodReferences.Found reference : MethodReferences.targeting(type, matches, call.monitor())) {
            JavaElements.Located enclosing = call.locate(reference.enclosing());
            int line = call.lines().line(reference.unit(), reference.offset());

            JsonObject json = enclosing.json();
            json.addProperty("implementation", "method reference");
            json.addProperty("signature", reference.text());
            json.addProperty("line", line);
            json.remove("symbol");
            json.remove("name");
            json.remove("column");

            String path = enclosing.path();
            String location = (path == null ? "(unknown location)" : path) + ":" + line;
            found.add(new Implementation("method reference",
                                         enclosing.qualifiedName(),
                                         location,
                                         "  method reference %s in %s %s".formatted(reference.text(),
                                                                                    enclosing.qualifiedName(),
                                                                                    location),
                                         json));
        }

        return found;
    }
}
