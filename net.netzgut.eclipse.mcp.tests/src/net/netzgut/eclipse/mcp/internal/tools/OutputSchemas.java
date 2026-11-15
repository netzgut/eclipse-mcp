package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// Checks a tool result against the tool's declared output schema, as a strict MCP client would.
///
/// Covers the part of JSON Schema the tools use: `type`, `properties`, `required`, `items`, `enum` and
/// `additionalProperties: false`. A successful result must carry structured content. An error result may omit it, as the
/// MCP SDKs accept; when it carries some, that must conform too.
@NullMarked
public final class OutputSchemas {

    private OutputSchemas() {
        // Static functions only
    }

    /// Fails the test when the result does not conform.
    public static void check(ToolDefinition definition, ToolResult result) {
        JsonObject schema = definition.outputSchema();
        if (schema == null) {
            return;
        }
        JsonElement content = result.structuredContent();
        if (content == null) {
            if (result.isError() == false) {
                fail(definition.name() + " declares an output schema but returned no structured content");
            }
            return;
        }
        List<String> problems = new ArrayList<>();
        validate(schema, content, "$", problems);
        if (problems.isEmpty() == false) {
            fail(definition.name()
                 + " returned content its output schema does not allow: "
                 + problems
                 + "\n"
                 + content);
        }
    }

    private static void validate(JsonObject schema, JsonElement value, String at, List<String> problems) {
        String type = string(schema.get("type"));
        if (type != null && hasType(value, type) == false) {
            problems.add(at + " is not of type " + type);
            return;
        }

        if (schema.get("enum") instanceof JsonArray allowed && allowed.contains(value) == false) {
            problems.add(at + " is not one of " + allowed);
        }

        if (value instanceof JsonObject object) {
            validateObject(schema, object, at, problems);
        }

        if (value instanceof JsonArray array && schema.get("items") instanceof JsonObject items) {
            for (int i = 0; i < array.size(); i++) {
                validate(items, array.get(i), at + "[" + i + "]", problems);
            }
        }
    }

    private static void validateObject(JsonObject schema, JsonObject object, String at, List<String> problems) {
        if (schema.get("required") instanceof JsonArray required) {
            for (JsonElement name : required) {
                if (object.has(name.getAsString()) == false) {
                    problems.add(at + " lacks the required " + name.getAsString());
                }
            }
        }

        JsonObject properties = new JsonObject();
        if (schema.get("properties") instanceof JsonObject declared) {
            properties = declared;
        }

        boolean closed = schema.get("additionalProperties") instanceof JsonPrimitive additional
                         && additional.isBoolean()
                         && additional.getAsBoolean() == false;

        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (properties.get(entry.getKey()) instanceof JsonObject property) {
                validate(property, entry.getValue(), at + "." + entry.getKey(), problems);
            }
            else if (closed) {
                problems.add(at + " has the undeclared " + entry.getKey());
            }
        }
    }

    private static boolean hasType(JsonElement value, String type) {
        return switch (type) {
            case "object" -> value instanceof JsonObject;
            case "array" -> value instanceof JsonArray;
            case "string" -> value instanceof JsonPrimitive primitive && primitive.isString();
            case "boolean" -> value instanceof JsonPrimitive primitive && primitive.isBoolean();
            case "number" -> value instanceof JsonPrimitive primitive && primitive.isNumber();
            case "integer" -> value instanceof JsonPrimitive primitive
                              && primitive.isNumber()
                              && primitive.getAsBigDecimal().stripTrailingZeros().scale() <= 0;
            default -> true;
        };
    }

    private static @Nullable String string(@Nullable JsonElement element) {
        if (element instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }

        return null;
    }
}
