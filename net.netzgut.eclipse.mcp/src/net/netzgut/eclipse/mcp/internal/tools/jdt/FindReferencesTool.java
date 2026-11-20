package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchMatch;
import org.eclipse.jdt.core.search.SearchParticipant;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.SearchRequestor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.paths.Location;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `find_references`: every place in the workspace sources that refers to a symbol.
@NullMarked
public final class FindReferencesTool extends JdtTool {

    /// Matches beyond this many are dropped; the result says so.
    static final int MAX_MATCHES = 5000;

    private static final int MAX_LINE_LENGTH = 200;

    /// One reference.
    ///
    /// @param in the qualified name of the member that contains the reference, empty outside every member
    /// @param potential the search could not prove it is this symbol, for example in code that does not compile
    record Reference(Location location, //
                     int line,
                     String in,
                     String text,
                     boolean potential) {

        String path() {
            return this.location.path();
        }
    }

    private static final String NAME  = "find_references";
    private static final String TITLE = "Find References";

    private static final String DESCRIPTION =
        "Finds every reference to a Java symbol in the workspace sources: calls of a method, uses of a type, "
                                              + "reads and writes of a field or variable. Name the symbol by path, line and name, or by qualified "
                                              + "name. Each reference has its file, line, the containing member and the line's text.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {%s,
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800, "description": "Stop after this long and return what was found; default 120"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """.formatted(SymbolAddress.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA =
        ListResult.outputSchema("references",
                                """
                                {"type": "object", "properties": {"path": {"type": "string"}, "line": {"type": "integer"},
                                 "in": {"type": "string"}, "text": {"type": "string"}, "potential": {"type": "boolean"}},
                                 "required": ["path", "line", "text"]}
                                """);

    public FindReferencesTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        String name = JavaElements.qualifiedName(element);
        SearchPattern pattern = SearchPattern.createPattern(element, IJavaSearchConstants.REFERENCES);
        if (pattern == null) {
            throw new ToolFailure("Eclipse cannot search references to %s %s.".formatted(JavaElements.kind(element),
                                                                                         name));
        }

        List<SearchMatch> matches = new ArrayList<>();
        IJavaSearchScope scope = SearchEngine.createJavaSearchScope(JavaElements.javaProjects(), //
                                                                    IJavaSearchScope.SOURCES);

        SearchRequestor requestor = new SearchRequestor() {

            @Override
            public void acceptSearchMatch(@Nullable SearchMatch match) {
                if (match != null && matches.size() < MAX_MATCHES) {
                    matches.add(match);
                }
            }
        };

        call.collect(() -> new SearchEngine().search(pattern,
                                                     new SearchParticipant[] { SearchEngine.getDefaultSearchParticipant() },
                                                     scope,
                                                     requestor,
                                                     call.monitor()));

        List<Reference> references = new ArrayList<>();
        for (SearchMatch match : matches) {
            if (match.getElement() instanceof IJavaElement container) {
                references.add(reference(container, match, call));
            }
        }

        references.sort(Comparator.comparing(Reference::path).thenComparingInt(Reference::line));

        if (matches.size() >= MAX_MATCHES) {
            call.note("Stopped after %d references.".formatted(MAX_MATCHES));
        }

        Set<String> files = new HashSet<>();
        references.forEach(reference -> files.add(reference.path()));
        String summary = "%d references to %s in %d files.".formatted(references.size(), name, files.size());
        if (references.isEmpty()) {
            summary = "No references to %s in the workspace sources.".formatted(name);
        }

        Page<Reference> page = Page.of(references, call.arguments(), Page.DEFAULT_LIMIT);

        return call.list(ListResult.of(page, "references") //
                                   .summary(summary) //
                                   .line(FindReferencesTool::line) //
                                   .json(FindReferencesTool::json));
    }

    private static Reference reference(IJavaElement container, //
                                       SearchMatch match,
                                       JdtCall call) throws CoreException {
        JavaElements.Located located = JavaElements.locateAt(container, match.getOffset(), call.paths(), call.lines());
        String text = "";
        ITypeRoot root = JavaElements.typeRoot(container);
        if (root != null) {
            String lineText = call.lines().text(root, located.line());
            if (lineText != null) {
                text = cut(lineText.strip());
            }
        }

        String in = "";
        IMember member = JavaElements.enclosingMember(container);
        if (member != null) {
            in = JavaElements.qualifiedName(member);
        }

        Location location = located.place();
        if (location == null) {
            location = Location.of("");
        }

        return new Reference(location, //
                             located.line(),
                             in,
                             text,
                             match.getAccuracy() == SearchMatch.A_INACCURATE);
    }

    private static String line(Reference reference) {
        String potential = "";
        if (reference.potential()) {
            potential = " (potential)";
        }

        return "%s:%d%s: %s".formatted(reference.path(), reference.line(), potential, reference.text());
    }

    private static JsonObject json(Reference reference) {
        JsonObject json = new JsonObject();
        reference.location().addTo(json);
        json.addProperty("line", reference.line());

        if (reference.in().isEmpty() == false) {
            json.addProperty("in", reference.in());
        }

        json.addProperty("text", reference.text());

        if (reference.potential()) {
            json.addProperty("potential", true);
        }

        return json;
    }

    private static String cut(String text) {
        if (text.length() <= MAX_LINE_LENGTH) {
            return text;
        }
        return text.substring(0, MAX_LINE_LENGTH) + "...";
    }
}
