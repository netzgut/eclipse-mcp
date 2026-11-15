package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/// The outcome of a tool call.
///
/// @param text compact text for the model, for example `A.java:12 error: ...`
/// @param structuredContent the data matching the tool's output schema, absent for a tool without
///            one
/// @param isError true for a tool execution error the model can act on
@NullMarked
public record ToolResult(String text, @Nullable JsonElement structuredContent, boolean isError) {

    /// A successful result.
    public static ToolResult of(String text, @Nullable JsonElement structuredContent) {
        return new ToolResult(text, structuredContent, false);
    }

    /// A tool execution error with a message the model can act on.
    public static ToolResult error(String message) {
        return new ToolResult(message, null, true);
    }

    JsonObject toJson() {
        JsonObject textContent = new JsonObject();
        textContent.addProperty("type", "text");
        textContent.addProperty("text", this.text);

        JsonArray content = new JsonArray();
        content.add(textContent);

        JsonObject json = new JsonObject();
        json.add("content", content);

        if (this.structuredContent != null) {
            json.add("structuredContent", this.structuredContent);
        }

        json.addProperty("isError", this.isError);

        return json;
    }
}
