package net.netzgut.eclipse.mcp.internal.tools;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/// The arguments of a call after [InputSchema#validate]: types, ranges and required names are already checked.
///
/// A `null` value counts as absent.
@NullMarked
public final class Arguments {

    private static final String CURSOR = "cursor";

    private final JsonObject values;
    private final String     tool;

    Arguments(JsonObject values, String tool) {
        this.values = values;
        this.tool = tool;
    }

    /// A required string.
    public String string(String name) {
        String value = optionalString(name);
        if (value == null) {
            throw new IllegalStateException(name + " is not required by the schema");
        }
        return value;
    }

    public @Nullable String optionalString(String name) {
        JsonElement value = present(name);
        if (value == null) {
            return null;
        }

        return value.getAsString();
    }

    public int integer(String name, int defaultValue) {
        JsonElement value = present(name);
        if (value == null) {
            return defaultValue;
        }
        return value.getAsInt();
    }

    public @Nullable Integer optionalInteger(String name) {
        JsonElement value = present(name);
        if (value == null) {
            return null;
        }

        return value.getAsInt();
    }

    /// An integer declared with `"format": "int64"`.
    public long longValue(String name, long defaultValue) {
        JsonElement value = present(name);
        if (value == null) {
            return defaultValue;
        }

        return value.getAsBigDecimal().longValueExact();
    }

    /// An integer declared with `"format": "int64"`, absent when not given.
    public @Nullable Long optionalLong(String name) {
        JsonElement value = present(name);
        if (value == null) {
            return null;
        }

        return value.getAsBigDecimal().longValueExact();
    }

    /// The `cursor` argument, absent on the first page.
    public @Nullable String cursor() {
        return optionalString(CURSOR);
    }

    /// The call without its cursor: the tool name and the other arguments in key order. A cursor is valid only for the
    /// query it came from; see [Page].
    public String query() {
        Map<String, JsonElement> sorted = new TreeMap<>(this.values.asMap());
        sorted.remove(CURSOR);
        JsonObject query = new JsonObject();
        sorted.forEach(query::add);
        return this.tool + " " + query;
    }

    public boolean bool(String name, boolean defaultValue) {
        JsonElement value = present(name);
        if (value == null) {
            return defaultValue;
        }

        return value.getAsBoolean();
    }

    /// A string array, empty when absent.
    public List<String> strings(String name) {
        if (present(name) instanceof JsonArray array) {
            return array.asList() //
                        .stream() //
                        .map(JsonElement::getAsString) //
                        .toList();
        }

        return List.of();
    }

    /// An array of objects with string properties, empty when absent. A `null` property is left out.
    public List<Map<String, String>> objects(String name) {
        if (present(name) instanceof JsonArray array) {
            return array.asList() //
                        .stream() //
                        .map(item -> strings(item.getAsJsonObject())) //
                        .toList();
        }

        return List.of();
    }

    /// Whether the call passed a value for `name`. An empty array counts as passed.
    public boolean has(String name) {
        return present(name) != null;
    }

    private static Map<String, String> strings(JsonObject object) {
        Map<String, String> strings = new LinkedHashMap<>();
        object.entrySet()
              .stream()
              .filter(entry -> entry.getValue().isJsonNull() == false)
              .forEach(entry -> strings.put(entry.getKey(), entry.getValue().getAsString()));
        return Collections.unmodifiableMap(strings);
    }

    private @Nullable JsonElement present(String name) {
        JsonElement value = this.values.get(name);
        if (value == null || value.isJsonNull()) {
            return null;
        }

        return value;
    }
}
