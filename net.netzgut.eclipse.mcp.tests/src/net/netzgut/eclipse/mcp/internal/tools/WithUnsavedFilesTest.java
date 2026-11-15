package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;
import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

@NullMarked
class WithUnsavedFilesTest {

    private static final List<String> UNSAVED = List.of("/workspace/a/A.java");
    private static final CallContext  CONTEXT = CallContext.of(new RequestMeta("2026-07-28",    //
                                                                               new JsonObject(),
                                                                               null,
                                                                               null),
                                                               _ -> {
                                                               },
                                                               () -> false);

    @Test
    void shouldAddTheUnsavedFilesToAResult() throws ToolFailure {
        // ARRANGE
        WithUnsavedFiles tool = new WithUnsavedFiles(tool(ToolResult.of("done", json("{\"ok\":true}"))), () -> UNSAVED);

        // ACT
        ToolResult result = tool.call(new JsonObject(), CONTEXT);

        // ASSERT
        JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
        assertEquals(JsonParser.parseString("[\"/workspace/a/A.java\"]"), structured.get("unsavedFiles"));
        assertTrue(result.text().endsWith(WithUnsavedFiles.LINE + "/workspace/a/A.java"), result.text());
    }

    @Test
    void shouldKeepTheListOfAToolThatWritesItsOwn() throws ToolFailure {
        // ARRANGE
        ToolResult own = ToolResult.of("done", json("{\"unsavedFiles\":[\"/p/B.java\"]}"));
        WithUnsavedFiles tool = new WithUnsavedFiles(tool(own), () -> UNSAVED);

        // ACT
        ToolResult result = tool.call(new JsonObject(), CONTEXT);

        // ASSERT
        assertEquals(own, result);
    }

    @Test
    void shouldLeaveAnErrorAlone() throws ToolFailure {
        // ARRANGE
        ToolResult error = ToolResult.error("No such file");
        WithUnsavedFiles tool = new WithUnsavedFiles(tool(error), () -> UNSAVED);

        // ACT & ASSERT
        assertEquals(error, tool.call(new JsonObject(), CONTEXT));
    }

    @Test
    void shouldDeclareThePropertyInTheOutputSchema() {
        // ACT
        WithUnsavedFiles tool = new WithUnsavedFiles(tool(ToolResult.of("done", null)), () -> UNSAVED);

        // ASSERT
        JsonObject schema = tool.definition().outputSchema();
        assertTrue(schema != null && schema.getAsJsonObject("properties").has("unsavedFiles"));
        assertFalse(schema.getAsJsonArray("required") != null
                    && schema.getAsJsonArray("required").contains(JsonParser.parseString("\"unsavedFiles\"")));
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static TierTool tool(ToolResult result) {
        return new TierTool() {

            @Override
            public Tier tier() {
                return Tier.READ;
            }

            @Override
            public ToolDefinition definition() {
                return new ToolDefinition("test",
                                          null,
                                          "test",
                                          json("{\"type\":\"object\"}"),
                                          json("{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}}}"),
                                          null);
            }

            @Override
            public ToolResult call(JsonObject arguments, CallContext context) {
                return result;
            }
        };
    }
}
