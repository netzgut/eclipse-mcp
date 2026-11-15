package net.netzgut.eclipse.mcp.internal.tools;

import java.util.List;
import java.util.function.Supplier;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

/// A tool whose successful results name the files with unsaved changes in an editor, as every
/// result must.
///
/// Tools that list them themselves, with paths in the call's own form, keep their list. Every other
/// result gets `unsavedFiles` and a text line, and the output schema declares the property.
@NullMarked
public final class WithUnsavedFiles implements TierTool {

    /// The key in the structured content.
    public static final String KEY = "unsavedFiles";

    /// The text line that introduces the list.
    public static final String LINE = "Unsaved changes in the editor, results may differ from the files on disk: ";

    private final TierTool               tool;
    private final Supplier<List<String>> unsavedFiles;
    private final ToolDefinition         definition;

    /// @param unsavedFiles the paths of files with unsaved changes, asked after each
    ///            successful call
    public WithUnsavedFiles(TierTool tool, Supplier<List<String>> unsavedFiles) {
        this.tool = tool;
        this.unsavedFiles = unsavedFiles;
        this.definition = declare(tool.definition());
    }

    @Override
    public Tier tier() {
        return this.tool.tier();
    }

    @Override
    public ToolDefinition definition() {
        return this.definition;
    }

    @Override
    public ToolResult call(JsonObject arguments, CallContext context) throws ToolFailure {
        ToolResult result = this.tool.call(arguments, context);
        if (result.isError() == false
            && result.structuredContent() instanceof JsonObject structured
            && structured.has(KEY) == false) {
            return withUnsavedFiles(result, structured);
        }

        return result;
    }

    private ToolResult withUnsavedFiles(ToolResult result, JsonObject structured) {
        List<String> files = this.unsavedFiles.get();
        if (files.isEmpty()) {
            return result;
        }

        JsonArray paths = new JsonArray();
        files.forEach(paths::add);

        JsonObject content = structured.deepCopy();
        content.add(KEY, paths);

        return new ToolResult(result.text() + "\n" + LINE + String.join(", ", files), content, false);
    }

    /// The definition with `unsavedFiles` in the output schema, unless the schema has it already.
    private static ToolDefinition declare(ToolDefinition original) {
        JsonObject schema = original.outputSchema();
        if (schema != null
            && schema.get("properties") instanceof JsonObject properties
            && properties.has(KEY) == false) {
            return extend(original, schema);
        }

        return original;
    }

    private static ToolDefinition extend(ToolDefinition original, JsonObject schema) {
        JsonObject items = new JsonObject();
        items.addProperty("type", "string");

        JsonObject property = new JsonObject();
        property.addProperty("type", "array");
        property.add("items", items);
        property.addProperty("description", "Files with unsaved changes in an editor");

        JsonObject extended = schema.deepCopy();
        extended.getAsJsonObject("properties").add(KEY, property);

        return new ToolDefinition(original.name(),
                                  original.title(),
                                  original.description(),
                                  original.inputSchema(),
                                  extended,
                                  original.annotations());
    }
}
