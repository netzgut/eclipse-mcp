package net.netzgut.eclipse.mcp.internal.tools;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

/// A tool with a tier, a checked input schema and an output schema.
///
/// [#call] validates the arguments, then hands them to [#run]. Read tools carry `readOnlyHint`.
@NullMarked
public abstract class BaseTool implements TierTool {

    private final Tier           tier;
    private final InputSchema    input;
    private final ToolDefinition definition;

    /// @param inputSchema the input schema as JSON text, in the subset [InputSchema] supports
    /// @param outputSchema the schema of the structured content, absent for a tool without one
    protected BaseTool(String name,
                       String title,
                       String description,
                       Tier tier,
                       String inputSchema,
                       @Nullable JsonObject outputSchema) {
        this.tier = tier;
        this.input = InputSchema.parse(inputSchema);

        JsonObject annotations = new JsonObject();
        annotations.addProperty("readOnlyHint", tier == Tier.READ);
        annotations.addProperty("openWorldHint", false);

        this.definition = new ToolDefinition(name, title, description, this.input.json(), outputSchema, annotations);
    }

    @Override
    public final Tier tier() {
        return this.tier;
    }

    @Override
    public final ToolDefinition definition() {
        return this.definition;
    }

    @Override
    public final ToolResult call(JsonObject arguments, //
                                 CallContext context) throws ToolFailure {
        return run(this.input.validate(arguments, this.definition.name()), context);
    }

    /// Runs the tool with validated arguments.
    protected abstract ToolResult run(Arguments arguments, //
                                      CallContext context) throws ToolFailure;
}
