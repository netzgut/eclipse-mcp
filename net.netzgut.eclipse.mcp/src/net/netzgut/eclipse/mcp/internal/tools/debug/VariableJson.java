package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.List;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.Values;

/// Renders [Values.Node] trees for the agent, as JSON and as indented text.
@NullMarked
final class VariableJson {

    /// The schema of one variable, to splice into an output schema. Children have the same form.
    static final String VARIABLE_SCHEMA =
        """
        {"type": "object", "properties": {
           "name": {"type": "string"}, "declaredType": {"type": "string"},
           "type": {"type": "string", "description": "The runtime type"},
           "value": {"type": "string"},
           "size": {"type": "integer", "description": "Elements of an array or collection, fields of an object"},
           "truncated": {"type": "integer", "description": "The full length of a string that was cut"},
           "changed": {"type": "boolean", "description": "Differs from the thread's previous stop in this method"},
           "toString": {"type": "string", "description": "What toString() returned, with toString: true"},
           "toStringTruncated": {"type": "integer", "description": "The full length of a toString() text that was cut"},
           "toStringFailed": {"type": "string", "description": "Why toString() gave no text, such as an exception"},
           "children": {"type": "array", "items": {"type": "object"}},
           "moreChildren": {"type": "integer"}},
         "required": ["name", "type", "value"]}""";

    private static final String STRING = "java.lang.String";

    private VariableJson() {
        // Static functions only
    }

    static JsonArray json(List<Values.Node> nodes) {
        JsonArray array = new JsonArray();
        for (Values.Node node : nodes) {
            array.add(json(node));
        }

        return array;
    }

    static JsonObject json(Values.Node node) {
        JsonObject json = new JsonObject();
        json.addProperty("name", node.name());
        if (node.declaredType() != null) {
            json.addProperty("declaredType", node.declaredType());
        }
        json.addProperty("type", node.type());
        json.addProperty("value", node.value());
        if (node.size() != null) {
            json.addProperty("size", node.size());
        }
        if (node.truncated() != null) {
            json.addProperty("truncated", node.truncated());
        }
        if (node.changed()) {
            json.addProperty("changed", true);
        }
        switch (node.description()) {
            case Values.Description.Text(String text, Integer truncated) -> {
                json.addProperty("toString", text);
                if (truncated != null) {
                    json.addProperty("toStringTruncated", truncated);
                }
            }
            case Values.Description.Failed(String reason) -> json.addProperty("toStringFailed", reason);
            case null -> {
                // toString() was not called
            }
        }
        if (node.children().isEmpty() == false) {
            json.add("children", json(node.children()));
        }
        if (node.moreChildren() > 0) {
            json.addProperty("moreChildren", node.moreChildren());
        }

        return json;
    }

    /// One line per variable, children indented below it. A changed value ends with `(changed)`.
    static void text(List<Values.Node> nodes, //
                     String indent,
                     StringBuilder text) {
        for (Values.Node node : nodes) {
            text.append('\n').append(indent).append(node.name()).append(" = ");
            boolean string = STRING.equals(node.type());
            text.append(string ? "\"" + node.value() : node.value());
            if (node.truncated() != null) {
                text.append("... (%d characters)".formatted(node.truncated()));
            }
            if (string) {
                text.append('"');
            }

            if (node.size() != null && node.children().isEmpty()) {
                text.append(" [%d]".formatted(node.size()));
            }
            if (node.changed()) {
                text.append(" (changed)");
            }
            switch (node.description()) {
                case Values.Description.Text(String described, Integer truncated) -> {
                    text.append(" toString: \"").append(described);
                    if (truncated != null) {
                        text.append("... (%d characters)".formatted(truncated));
                    }
                    text.append('"');
                }
                case Values.Description.Failed(String reason) -> text.append(" toString: ").append(reason);
                case null -> {
                    // toString() was not called
                }
            }

            text(node.children(), indent + "  ", text);
            if (node.moreChildren() > 0) {
                text.append('\n').append(indent).append("  ... %d more".formatted(node.moreChildren()));
            }
        }
    }
}
