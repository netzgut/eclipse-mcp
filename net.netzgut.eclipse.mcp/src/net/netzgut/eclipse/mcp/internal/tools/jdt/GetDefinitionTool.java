package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.Arrays;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.ISourceReference;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaElements;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.SymbolAddress;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_definition`: where a symbol is declared, and its declaration source.
@NullMarked
public final class GetDefinitionTool extends JdtTool {

    /// Longer declarations are cut; the result says so.
    static final int MAX_SOURCE_LINES = 100;

    private static final String NAME  = "get_definition";
    private static final String TITLE = "Get Definition";

    private static final String DESCRIPTION =
        "Goes to the declaration of a Java symbol: a type, method, field, parameter or local variable. "
                                              + "Name the symbol where it is used (path, line and name) or by qualified name. Returns its kind, "
                                              + "qualified name, location and declaration source, cut at "
                                              + MAX_SOURCE_LINES
                                              + " lines. Library "
                                              + "symbols have source only when it is attached. For a whole type, or a symbol by name only, use "
                                              + "get_source.";

    private static final String INPUT_SCHEMA = """
                                               {"type": "object", "properties": {%s},
                                                "additionalProperties": false}
                                               """.formatted(SymbolAddress.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "definition": %s,
                                  "source": {"type": "string", "description": "Declaration source, absent without source"},
                                  "sourceCut": {"type": "boolean"},
                                  "notes": {"type": "array", "items": {"type": "string"}},
                                  "unsavedFiles": {"type": "array", "items": {"type": "string"}}},
                                "required": ["definition"]}
                               """.formatted(JavaElements.SCHEMA))
                  .getAsJsonObject();

    public GetDefinitionTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        IJavaElement element = call.symbol();
        JavaElements.Located located = call.locate(element);

        JsonObject json = new JsonObject();
        json.add("definition", located.json());
        StringBuilder text =
            new StringBuilder("%s %s\n%s".formatted(located.kind(), located.qualifiedName(), located.location()));

        String source = null;
        if (element instanceof ISourceReference reference) {
            source = reference.getSource();
        }

        if (source == null) {
            text.append("\nNo source available.");
        }
        else {
            String[] lines = source.split("\\R", -1);
            boolean cut = lines.length > MAX_SOURCE_LINES;
            if (cut) {
                source = String.join("\n", Arrays.copyOf(lines, MAX_SOURCE_LINES));
            }

            json.addProperty("source", source);
            json.addProperty("sourceCut", cut);
            text.append('\n').append(source);
            if (cut) {
                text.append("\n[cut after %d of %d lines]".formatted(MAX_SOURCE_LINES, lines.length));
            }
        }

        return call.single(text.toString(), json);
    }
}
