package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jdt.core.search.TypeNameMatchRequestor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `find_types`: classes, interfaces, enums, records and annotations whose name matches a pattern.
@NullMarked
public final class FindTypesTool extends JdtTool {

    /// Matches beyond this many are dropped; the result says so.
    static final int MAX_MATCHES = 2000;

    private static final int SOURCES   = IJavaSearchScope.SOURCES | IJavaSearchScope.REFERENCED_PROJECTS;
    private static final int LIBRARIES = IJavaSearchScope.APPLICATION_LIBRARIES | IJavaSearchScope.SYSTEM_LIBRARIES;

    private static final String NAME  = "find_types";
    private static final String TITLE = "Find Types";

    private static final String DESCRIPTION =
        "Finds Java types by name. The pattern matches the simple name: Greeter, Greet* or G?eeter. Without "
                                              + "* or ? it also matches prefixes and camel case, so NPE finds NullPointerException. "
                                              + "A dot restricts the package: com.x.*Service, or names a member type: Map.Entry. Searches the workspace sources; set "
                                              + "includeLibraries for JDK and library types.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "pattern": {"type": "string", "description": "Type name pattern, such as Greeter, *Service or com.x.Foo*"},
           "project": {"type": "string", "description": "Project name to search in; default every Java project"},
           "includeLibraries": {"type": "boolean", "description": "Also search the JDK and libraries; default false"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800, "description": "Stop after this long and return what was found; default 120"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "required": ["pattern"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = ListResult.outputSchema("types", JavaElements.SCHEMA);

    public FindTypesTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        String pattern = call.arguments().string("pattern").strip();
        if (pattern.isEmpty()) {
            throw new ToolFailure("pattern is empty.");
        }

        call.refreshWorkspace();

        IJavaProject[] projects = projects(call.arguments().optionalString("project"));
        Found found = new Found();
        search(pattern, SearchEngine.createJavaSearchScope(projects, SOURCES), found, call);
        if (call.arguments().bool("includeLibraries", false)) {
            search(pattern, SearchEngine.createJavaSearchScope(projects, LIBRARIES), found, call);
        }

        List<JavaElements.Located> types = new ArrayList<>();
        for (IType type : found.kept.values()) {
            types.add(call.locate(type));
        }

        types.sort(Comparator.comparing(JavaElements.Located::binary)
                             .thenComparing(located -> simpleName(located.qualifiedName()))
                             .thenComparing(JavaElements.Located::qualifiedName));

        if (found.names.size() > MAX_MATCHES) {
            call.note("%d types match; only the first %d, workspace sources first, are listed. Narrow the pattern.".formatted(found.names.size(),
                                                                                                                              MAX_MATCHES));
        }

        Page<JavaElements.Located> page = Page.of(types, call.arguments(), Page.DEFAULT_LIMIT);
        String summary = "%d types match %s.".formatted(found.names.size(), pattern);
        if (types.isEmpty()) {
            summary = "No type matches %s.".formatted(pattern);
        }

        return call.list(ListResult.of(page, "types") //
                                   .summary(summary) //
                                   .line(located -> "%s %s %s".formatted(located.kind(),
                                                                         located.qualifiedName(),
                                                                         located.location())) //
                                   .json(JavaElements.Located::json));
    }

    /// The types found so far: up to [#MAX_MATCHES] kept, every distinct name counted.
    private static final class Found {

        private final Map<String, IType> kept  = new LinkedHashMap<>();
        private final Set<String>        names = new HashSet<>();

        synchronized void add(IType type) {
            String name = type.getFullyQualifiedName('.');
            if (this.names.add(name) && this.kept.size() < MAX_MATCHES) {
                this.kept.put(name, type);
            }
        }
    }

    /// Searches the scope. A dotted pattern is read as a package and a type name first. When that finds nothing, its
    /// first part is read as a type, so `Greeter.Inner` and `Map.Entry` find member types.
    private static void search(String pattern, //
                               IJavaSearchScope scope,
                               Found found,
                               JdtCall call) throws CoreException {
        String typePattern = pattern.replace('$', '.');
        String qualifier = null;
        int dot = typePattern.lastIndexOf('.');
        if (dot >= 0) {
            qualifier = typePattern.substring(0, dot);
            typePattern = typePattern.substring(dot + 1);
        }

        int typeRule = SearchPattern.R_PREFIX_MATCH | SearchPattern.R_CAMELCASE_MATCH;
        if (isWildcard(typePattern)) {
            typeRule = SearchPattern.R_PATTERN_MATCH;
        }

        char[] types = typePattern.toCharArray();
        int typeMatch = typeRule;

        if (qualifier == null) {
            searchNames(null, SearchPattern.R_EXACT_MATCH, types, typeMatch, scope, found::add, call);
            return;
        }

        int packageRule = isWildcard(qualifier) ? SearchPattern.R_PATTERN_MATCH : SearchPattern.R_EXACT_MATCH;
        List<IType> qualified = new ArrayList<>();
        searchNames(qualifier.toCharArray(), packageRule, types, typeMatch, scope, qualified::add, call);
        if (qualified.isEmpty() && isWildcard(qualifier) == false) {
            String enclosing = qualifier;
            searchNames(("*" + enclosing).toCharArray(),
                        SearchPattern.R_PATTERN_MATCH,
                        types,
                        typeMatch,
                        scope,
                        type -> {
                            if (enclosedBy(type, enclosing)) {
                                qualified.add(type);
                            }
                        },
                        call);
        }
        qualified.forEach(found::add);
    }

    /// Whether the type's qualification, its package and enclosing types, is `enclosing` or ends with it.
    private static boolean enclosedBy(IType type, String enclosing) {
        String name = type.getFullyQualifiedName('.');
        String qualification = name.substring(0, Math.max(0, name.lastIndexOf('.')));
        return qualification.equals(enclosing) || qualification.endsWith("." + enclosing);
    }

    private static void searchNames(char @Nullable [] qualifier,
                                    int qualifierRule,
                                    char[] types,
                                    int typeRule,
                                    IJavaSearchScope scope,
                                    Consumer<IType> sink,
                                    JdtCall call) throws CoreException {
        TypeNameMatchRequestor requestor = new TypeNameMatchRequestor() {

            @Override
            public void acceptTypeNameMatch(@Nullable TypeNameMatch match) {
                if (match != null) {
                    sink.accept(match.getType());
                }
            }
        };
        call.collect(() -> new SearchEngine().searchAllTypeNames(qualifier,
                                                                 qualifierRule,
                                                                 types,
                                                                 typeRule,
                                                                 IJavaSearchConstants.TYPE,
                                                                 scope,
                                                                 requestor,
                                                                 IJavaSearchConstants.WAIT_UNTIL_READY_TO_SEARCH,
                                                                 call.monitor()));
    }

    private static IJavaProject[] projects(@Nullable String projectName) throws ToolFailure, CoreException {
        IJavaProject[] projects = JavaElements.javaProjects();
        if (projectName == null) {
            return projects;
        }

        for (IJavaProject project : projects) {
            if (project.getElementName().equals(projectName)) {
                return new IJavaProject[] { project };
            }
        }

        throw new ToolFailure("No open Java project named %s. list_projects shows them.".formatted(projectName));
    }

    private static boolean isWildcard(String pattern) {
        return pattern.contains("*") || pattern.contains("?");
    }

    private static String simpleName(String qualifiedName) {
        return qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1);
    }
}
