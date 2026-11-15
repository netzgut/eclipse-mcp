package net.netzgut.eclipse.mcp.internal.tools;

import java.util.List;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

/// Small JSON helpers shared by the tools.
@NullMarked
public final class Json {

    private Json() {
        // Static functions only
    }

    /// A JSON array of strings.
    public static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    /// The strings of a JSON array.
    public static List<String> strings(JsonArray array) {
        return array.asList() //
                    .stream() //
                    .map(JsonElement::getAsString) //
                    .toList();
    }
}
