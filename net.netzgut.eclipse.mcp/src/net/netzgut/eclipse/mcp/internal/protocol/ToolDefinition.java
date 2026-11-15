package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

/// How a tool presents itself in `tools/list`.
///
/// @param name the unique tool name, `[A-Za-z0-9_.-]`, at most 128 characters
/// @param title a display name, absent when the name serves
/// @param description what the tool does, written for the model
/// @param inputSchema the JSON Schema of the arguments object
/// @param outputSchema the JSON Schema of `structuredContent`, absent for a tool without structured
///            output
/// @param annotations behaviour hints such as `readOnlyHint`, absent when there are none
@NullMarked
public record ToolDefinition(String name,
                             @Nullable String title,
                             String description,
                             JsonObject inputSchema,
                             @Nullable JsonObject outputSchema,
                             @Nullable JsonObject annotations) {

    JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("name", this.name);
        if (this.title != null) {
            json.addProperty("title", this.title);
        }

        json.addProperty("description", this.description);
        json.add("inputSchema", this.inputSchema);

        if (this.outputSchema != null) {
            json.add("outputSchema", this.outputSchema);
        }

        if (this.annotations != null) {
            json.add("annotations", this.annotations);
        }

        return json;
    }
}
