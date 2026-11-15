package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// The validator itself: it must catch what a strict client rejects.
@NullMarked
class OutputSchemasTest {

    private static final ToolDefinition TOOL = new ToolDefinition("t", //
                                                                  null,
                                                                  "test",
                                                                  json("{\"type\":\"object\"}"),
                                                                  json("""
                                                                      {"type":"object","properties":{
                                                                       "files":{"type":"array","items":{"type":"object",
                                                                        "properties":{"path":{"type":"string"}},
                                                                        "required":["path"]}},
                                                                       "count":{"type":"integer"}},
                                                                       "required":["files"]}
                                                                      """),
                                                                  null);

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
        # case                  | content
        missing required        | `{"count":1}`
        wrong type              | `{"files":[],"count":"one"}`
        fraction for integer	| `{"files":[],"count":1.5}`
        item lacks required     | `{"files":[{}]}`
        """)
    void shouldRefuseContentTheSchemaForbids(String name, String content) {
        // ACT & ASSERT
        assertThrows(AssertionError.class, () -> OutputSchemas.check(TOOL, ToolResult.of("text", json(content))));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
        # case                  | content
        minimal                 | `{"files":[]}`
        full                    | `{"files":[{"path":"/a"}],"count":2}`
        undeclared property		| `{"files":[],"extra":true}`
        """)
    void shouldAcceptConformingContent(String name, String content) {
        // ACT & ASSERT
        assertDoesNotThrow(() -> OutputSchemas.check(TOOL, ToolResult.of("text", json(content))));
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }
}
