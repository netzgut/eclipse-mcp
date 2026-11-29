package net.netzgut.eclipse.mcp.internal.tools;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// A tool's input schema, written as JSON Schema and checked against the arguments of each call.
///
/// Supports a flat subset: an object with `properties`, `required` and `additionalProperties: false`. A property is a
/// `string`, `integer`, `boolean` or an `array`, with `enum`, `minimum` and `maximum`. An array holds strings, or
/// objects whose properties are all strings. [#parse] rejects any other keyword, so a schema cannot promise a check that
/// does not run.
@NullMarked
public final class InputSchema {

    private static final Set<String> OBJECT_KEYWORDS = Set.of("type", //
                                                              "properties",
                                                              "required",
                                                              "additionalProperties",
                                                              "description");

    private static final Set<String> PROPERTY_KEYWORDS = Set.of("type", //
                                                                "description",
                                                                "enum",
                                                                "minimum",
                                                                "maximum",
                                                                "items",
                                                                "default",
                                                                "format");

    /// The `format` of an integer that may exceed the int range, such as a marker id.
    private static final String              INT64      = "int64";
    private static final Map<String, String> TYPE_NAMES = Map.of("string",
                                                                 "a string",
                                                                 "integer",
                                                                 "an integer",
                                                                 "boolean",
                                                                 "true or false",
                                                                 "array",
                                                                 "an array");

    private final JsonObject  json;
    private final JsonObject  properties;
    private final Set<String> required;

    private InputSchema(JsonObject json, //
                        JsonObject properties,
                        Set<String> required) {
        this.json = json;
        this.properties = properties;
        this.required = required;
    }

    /// Parses and checks a schema. Throws for anything outside the supported subset; that is a programming error.
    public static InputSchema parse(String schemaJson) {
        JsonObject json = JsonParser.parseString(schemaJson).getAsJsonObject();
        checkKeywords(json, OBJECT_KEYWORDS, "schema");

        require("object".equals(string(json.get("type"))), "schema type must be object");
        require(json.get("additionalProperties") instanceof JsonPrimitive additional
                && additional.isBoolean()
                && additional.getAsBoolean() == false,
                "schema must set additionalProperties to false");

        JsonObject properties = new JsonObject();
        if (json.get("properties") instanceof JsonObject declared) {
            properties = declared;
        }

        for (Map.Entry<String, JsonElement> entry : properties.entrySet()) {
            checkProperty(entry.getKey(), entry.getValue());
        }

        Set<String> required = new HashSet<>();
        if (json.get("required") instanceof JsonArray requiredArray) {
            for (JsonElement name : requiredArray) {
                String requiredName = name.getAsString();
                require(properties.has(requiredName), "required property " + requiredName + " is not declared");
                required.add(requiredName);
            }
        }

        return new InputSchema(json, //
                               properties,
                               Set.copyOf(required));
    }

    /// The schema as sent in `tools/list`.
    public JsonObject json() {
        return this.json.deepCopy();
    }

    /// Checks the arguments of a call. Lists every problem in one [ToolFailure].
    public Arguments validate(JsonObject arguments) throws ToolFailure {
        return validate(arguments, "");
    }

    /// Checks the arguments of a call to `tool`, whose name goes into [Arguments#query].
    public Arguments validate(JsonObject arguments, //
                              String tool) throws ToolFailure {
        List<String> problems = new ArrayList<>();

        for (String name : this.required) {
            JsonElement value = arguments.get(name);
            if (value == null || value.isJsonNull()) {
                problems.add(name + " is required");
            }
        }

        for (Map.Entry<String, JsonElement> entry : arguments.entrySet()) {
            String name = entry.getKey();
            JsonElement value = entry.getValue();
            if (this.properties.get(name) instanceof JsonObject property) {
                if (value.isJsonNull() == false) {
                    String problem = checkValue(name, property, value);
                    if (problem != null) {
                        problems.add(problem);
                    }
                }
            }
            else {
                problems.add(name + " is not a parameter of this tool");
            }
        }

        if (problems.isEmpty() == false) {
            throw new ToolFailure("Invalid arguments: " + String.join("; ", problems));
        }

        return new Arguments(arguments, tool);
    }

    private static @Nullable String checkValue(String name, //
                                               JsonObject property,
                                               JsonElement value) {
        String declaredType = string(property.get("type"));
        String type = "";
        if (declaredType != null) {
            type = declaredType;
        }

        boolean typeMatches = switch (type) {
            case "string" -> isString(value);
            case "boolean" -> isBoolean(value);
            case "integer" -> isInteger(value);
            case "array" -> value instanceof JsonArray;
            default -> false;
        };

        if (typeMatches == false) {
            return name + " must be " + TYPE_NAMES.getOrDefault(type, "of a supported type");
        }

        if (value instanceof JsonArray array && property.get("items") instanceof JsonObject items) {
            return checkItems(name, items, array);
        }

        if (property.get("enum") instanceof JsonArray allowed && allowed.contains(value) == false) {
            return name + " must be one of " + allowed;
        }

        if (isInteger(value)) {
            BigDecimal number = value.getAsBigDecimal();
            boolean long64 = INT64.equals(string(property.get("format")));
            BigDecimal lowest = BigDecimal.valueOf(long64 ? Long.MIN_VALUE : Integer.MIN_VALUE);
            BigDecimal highest = BigDecimal.valueOf(long64 ? Long.MAX_VALUE : Integer.MAX_VALUE);

            if (number.compareTo(lowest) < 0) {
                return name + " must be at least " + lowest.toPlainString();
            }

            if (number.compareTo(highest) > 0) {
                return name + " must be at most " + highest.toPlainString();
            }

            if (property.get("minimum") instanceof JsonPrimitive minimum
                && number.compareTo(minimum.getAsBigDecimal()) < 0) {
                return name + " must be at least " + minimum;
            }

            if (property.get("maximum") instanceof JsonPrimitive maximum
                && number.compareTo(maximum.getAsBigDecimal()) > 0) {
                return name + " must be at most " + maximum;
            }
        }
        return null;
    }

    private static void checkProperty(String name, //
                                      JsonElement element) {
        require(element instanceof JsonObject, "property " + name + " must be an object");

        JsonObject property = element.getAsJsonObject();

        checkKeywords(property, PROPERTY_KEYWORDS, "property " + name);

        String type = string(property.get("type"));

        require(type != null && TYPE_NAMES.containsKey(type), "property " + name + " has an unsupported type");
        require(property.get("description") instanceof JsonPrimitive, "property " + name + " needs a description");

        String format = string(property.get("format"));

        require(format == null || ("integer".equals(type) && INT64.equals(format)),
                "property " + name + " may only use the format int64, on an integer");

        if ("array".equals(type)) {
            require(property.get("items") instanceof JsonObject, "array property " + name + " must declare its items");
            checkItemSchema(name, property.getAsJsonObject("items"));
        }
    }

    /// An array's items: strings, or objects whose properties are all strings.
    private static void checkItemSchema(String name, //
                                        JsonObject items) {
        String type = string(items.get("type"));
        if ("string".equals(type)) {
            return;
        }

        require("object".equals(type), "array property " + name + " must have string or object items");
        checkKeywords(items, OBJECT_KEYWORDS, "the items of " + name);
        require(items.get("additionalProperties") instanceof JsonPrimitive additional
                && additional.isBoolean()
                && additional.getAsBoolean() == false,
                "the items of " + name + " must set additionalProperties to false");
        require(items.get("properties") instanceof JsonObject, "the items of " + name + " must declare properties");

        JsonObject properties = items.getAsJsonObject("properties");
        for (Map.Entry<String, JsonElement> entry : properties.entrySet()) {
            String itemProperty = name + "." + entry.getKey();
            require(entry.getValue() instanceof JsonObject declared
                    && declared.keySet().equals(Set.of("type", "description"))
                    && "string".equals(string(declared.get("type"))),
                    "property " + itemProperty + " must be a string with a description");
        }

        if (items.get("required") instanceof JsonArray requiredArray) {
            for (JsonElement required : requiredArray) {
                require(properties.has(required.getAsString()),
                        "required property " + name + "." + required.getAsString() + " is not declared");
            }
        }
    }

    private static @Nullable String checkItems(String name, //
                                               JsonObject items,
                                               JsonArray array) {
        boolean objects = "object".equals(string(items.get("type")));
        for (int index = 0; index < array.size(); index++) {
            JsonElement item = array.get(index);
            String where = "%s[%d]".formatted(name, index);
            if (objects == false) {
                if (isString(item) == false) {
                    return where + " must be a string";
                }
                continue;
            }

            if (item.isJsonObject() == false) {
                return where + " must be an object";
            }

            JsonObject object = item.getAsJsonObject();
            JsonObject properties = items.getAsJsonObject("properties");
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                if (properties.has(entry.getKey()) == false) {
                    return "%s.%s is not a property; use %s".formatted(where,
                                                                      entry.getKey(),
                                                                      String.join(", ", properties.keySet()));
                }

                if (entry.getValue().isJsonNull() == false && isString(entry.getValue()) == false) {
                    return "%s.%s must be a string".formatted(where, entry.getKey());
                }
            }

            if (items.get("required") instanceof JsonArray requiredArray) {
                for (JsonElement required : requiredArray) {
                    JsonElement value = object.get(required.getAsString());
                    if (value == null || value.isJsonNull()) {
                        return "%s.%s is required".formatted(where, required.getAsString());
                    }
                }
            }
        }

        return null;
    }

    private static void checkKeywords(JsonObject object, //
                                      Set<String> allowed,
                                      String where) {
        for (String keyword : object.keySet()) {
            require(allowed.contains(keyword), where + " uses the unsupported keyword " + keyword);
        }
    }

    private static void require(boolean condition, //
                                String message) {
        if (condition == false) {
            throw new IllegalArgumentException("Invalid input schema: " + message);
        }
    }

    private static @Nullable String string(@Nullable JsonElement element) {
        if (element instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }

        return null;
    }

    private static boolean isString(JsonElement value) {
        return value instanceof JsonPrimitive primitive && primitive.isString();
    }

    private static boolean isBoolean(JsonElement value) {
        return value instanceof JsonPrimitive primitive && primitive.isBoolean();
    }

    /// A whole number. A number [BigDecimal] cannot hold, such as `1e2147483648`, is not one.
    private static boolean isInteger(JsonElement value) {
        if (value instanceof JsonPrimitive primitive && primitive.isNumber()) {
            try {
                return primitive.getAsBigDecimal().stripTrailingZeros().scale() <= 0;
            }
            catch (NumberFormatException | ArithmeticException e) {
                return false;
            }
        }

        return false;
    }
}
