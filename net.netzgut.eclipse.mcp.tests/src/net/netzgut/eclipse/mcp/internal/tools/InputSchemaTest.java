package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

@NullMarked
class InputSchemaTest {

    private static final InputSchema SCHEMA = InputSchema.parse("""
        {
          "type": "object",
          "properties": {
            "path": { "type": "string", "description": "A file" },
            "line": { "type": "integer", "description": "1-based line", "minimum": 1, "maximum": 100000 },
            "mode": { "type": "string", "description": "Launch mode", "enum": ["run", "debug"] },
            "clean": { "type": "boolean", "description": "Clean first" },
            "files": { "type": "array", "items": { "type": "string" }, "description": "Files" },
            "count": { "type": "integer", "description": "Any int" },
            "marker": { "type": "integer", "format": "int64", "description": "A long id", "minimum": 0 },
            "steps": { "type": "array", "description": "Steps",
                       "items": { "type": "object", "required": ["name"], "additionalProperties": false,
                                  "properties": { "name": { "type": "string", "description": "Its name" },
                                                  "from": { "type": "string", "description": "Its origin" } } } }
          },
          "required": ["path"],
          "additionalProperties": false
        }
        """);

    @Nested
    class Validate {

        @Test
        void shouldAcceptValidArgumentsAndReadThem() throws ToolFailure {
            // ARRANGE
            JsonObject arguments = json("""
                {"path":"/a/B.java","line":12,"mode":"debug","clean":true,"files":["x","y"]}
                """);

            // ACT
            Arguments read = SCHEMA.validate(arguments);

            // ASSERT
            assertEquals("/a/B.java", read.string("path"));
            assertEquals(12, read.integer("line", 1));
            assertEquals("debug", read.optionalString("mode"));
            assertTrue(read.bool("clean", false));
            assertEquals(List.of("x", "y"), read.strings("files"));
        }

        @Test
        void shouldTreatNullAsAbsent() throws ToolFailure {
            // ACT
            Arguments read = SCHEMA.validate(json("{\"path\":\"/a\",\"mode\":null}"));

            // ASSERT
            assertNull(read.optionalString("mode"));
            assertEquals(7, read.integer("line", 7));
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock = """
                # case            	| arguments                                  	| message part
                missing required    | `{}`                                       	| path is required
                null required       | `{"path":null}`                            	| path is required
                wrong type          | `{"path":1}`                               	| path must be a string
                fraction            | `{"path":"a","line":1.5}`                  	| line must be an integer
                below minimum       | `{"path":"a","line":0}`                    	| line must be at least 1
                above maximum       | `{"path":"a","line":100001}`               	| line must be at most 100000
                not in enum         | `{"path":"a","mode":"profile"}`            	| mode must be one of
                mixed array         | `{"path":"a","files":["x",1]}`             	| files[1] must be a string
                object for string   | `{"path":"a","files":[{}]}`                	| files[0] must be a string
                string for object   | `{"path":"a","steps":["x"]}`               	| steps[0] must be an object
                unknown item key    | `{"path":"a","steps":[{"name":"a","to":"b"}]}`	| steps[0].to is not a property; use name, from
                item key not string | `{"path":"a","steps":[{"name":1}]}`        	| steps[0].name must be a string
                item key missing    | `{"path":"a","steps":[{"name":"a"},{"from":"b"}]}`	| steps[1].name is required
                unknown parameter   | `{"path":"a","force":true}`                	| force is not a parameter
                int overflow        | `{"path":"a","count":4294967297}`          	| count must be at most 2147483647
                int underflow       | `{"path":"a","count":-2147483649}`         	| count must be at least -2147483648
                long overflow       | `{"path":"a","marker":9223372036854775808}`	| marker must be at most 9223372036854775807
                string for integer  | `{"path":"a","count":"5"}`                 	| count must be an integer
                huge exponent       | `{"path":"a","count":1e2147483648}`        	| count must be an integer
                """)
        void shouldRejectWithAMessageTheModelCanActOn(String name, String arguments, String messagePart) {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> SCHEMA.validate(json(arguments)));

            // ASSERT
            assertTrue(failure.getMessage().contains(messagePart), failure.getMessage());
        }

        @Test
        void shouldReadAnArrayOfObjects() throws ToolFailure {
            // ACT
            Arguments read = SCHEMA.validate(json("""
                {"path":"a","steps":[{"name":"x","from":"y"},{"name":"z","from":null}]}
                """));

            // ASSERT
            assertEquals(List.of(Map.of("name", "x", "from", "y"), Map.of("name", "z")), read.objects("steps"));
        }

        @Test
        void shouldReadAWholeNumberWrittenAsDecimal() throws ToolFailure {
            // ACT
            Arguments read = SCHEMA.validate(json("{\"path\":\"a\",\"count\":1.0}"));

            // ASSERT
            assertEquals(1, read.integer("count", 0));
        }

        @Test
        void shouldReadALongBeyondTheIntRange() throws ToolFailure {
            // ACT
            Arguments read = SCHEMA.validate(json("{\"path\":\"a\",\"marker\":4294967297}"));

            // ASSERT
            assertEquals(4294967297L, read.longValue("marker", -1));
        }

        @Test
        void shouldListEveryProblemAtOnce() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class, () -> SCHEMA.validate(json("{\"line\":0,\"x\":1}")));

            // ASSERT
            assertEquals("Invalid arguments: path is required; line must be at least 1; x is not a parameter "
                         + "of this tool",
                         failure.getMessage());
        }
    }

    @Nested
    class Parse {

        @ParameterizedTest(name = "{0}")
        @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock = """
                # case                  | schema
                open object             | `{"type":"object","properties":{}}`
                unsupported keyword		| `{"type":"object","additionalProperties":false,"oneOf":[]}`
                number type             | `{"type":"object","additionalProperties":false,"properties":{"x":{"type":"number","description":"x"}}}`
                missing description     | `{"type":"object","additionalProperties":false,"properties":{"x":{"type":"string"}}}`
                undeclared required     | `{"type":"object","additionalProperties":false,"required":["x"]}`
                open item object        | `{"type":"object","additionalProperties":false,"properties":{"x":{"type":"array","description":"x","items":{"type":"object","properties":{}}}}}`
                item integer property   | `{"type":"object","additionalProperties":false,"properties":{"x":{"type":"array","description":"x","items":{"type":"object","additionalProperties":false,"properties":{"y":{"type":"integer","description":"y"}}}}}}`
                undeclared item required| `{"type":"object","additionalProperties":false,"properties":{"x":{"type":"array","description":"x","items":{"type":"object","additionalProperties":false,"properties":{},"required":["y"]}}}}`
                array of arrays         | `{"type":"object","additionalProperties":false,"properties":{"x":{"type":"array","description":"x","items":{"type":"array"}}}}`
                """)
        void shouldRejectSchemasOutsideTheSubset(String name, String schema) {
            // ACT & ASSERT
            assertThrows(IllegalArgumentException.class, () -> InputSchema.parse(schema));
        }
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }
}
