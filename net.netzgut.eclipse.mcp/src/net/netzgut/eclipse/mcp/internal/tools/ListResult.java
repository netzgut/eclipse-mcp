package net.netzgut.eclipse.mcp.internal.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// Builds the result of a tool that returns a list: compact text for the model and matching structured content.
///
/// The text has a summary line, one line per item, and then notes: a truncation with the cursor to continue, files with
/// unsaved editor changes, and anything else the tool adds. The structured content has the items under a tool-specific
/// key plus `total`, and when present `nextCursor`, `unsavedFiles` and `notes`. [#outputSchema] describes it.
@NullMarked
public final class ListResult<T> {

    private final Page<T>            page;
    private final String             itemsKey;
    private Function<T, String>      line         = String::valueOf;
    private Function<T, JsonElement> json         = _ -> JsonNull.INSTANCE;
    private @Nullable String         summary;
    private List<String>             unsavedFiles = List.of();
    private final List<String>       notes        = new ArrayList<>();
    private final JsonObject         extra        = new JsonObject();

    private ListResult(Page<T> page, String itemsKey) {
        this.page = page;
        this.itemsKey = itemsKey;
    }

    /// A result for one page of items, which the structured content lists under `itemsKey`.
    public static <T> ListResult<T> of(Page<T> page, //
                                       String itemsKey) {
        return new ListResult<>(page, itemsKey);
    }

    /// The output schema of a list result whose items match `itemSchema`.
    public static JsonObject outputSchema(String itemsKey, //
                                          String itemSchema) {
        return JsonParser.parseString("""
                                      {
                                        "type": "object",
                                        "properties": {
                                          "%s": { "type": "array", "items": %s },
                                          "total": { "type": "integer", "description": "Number of items in the full list" },
                                          "nextCursor": { "type": "string", "description": "Pass as cursor to get the next page" },
                                          "unsavedFiles": { "type": "array", "items": { "type": "string" },
                                                            "description": "Files with unsaved changes in an editor" },
                                          "notes": { "type": "array", "items": { "type": "string" } }
                                        },
                                        "required": ["%s", "total"]
                                      }
                                      """
               .formatted(itemsKey, itemSchema, itemsKey)).getAsJsonObject();
    }

    public ListResult<T> line(Function<T, String> itemLine) {
        this.line = itemLine;
        return this;
    }

    public ListResult<T> json(Function<T, JsonElement> itemJson) {
        this.json = itemJson;
        return this;
    }

    /// The first line of the text, such as `3 errors, 1 warning`.
    public ListResult<T> summary(String text) {
        this.summary = text;
        return this;
    }

    /// Files with unsaved editor changes. Results about them may not match what the user sees.
    public ListResult<T> unsavedFiles(List<String> files) {
        this.unsavedFiles = List.copyOf(files);
        return this;
    }

    public ListResult<T> note(String text) {
        this.notes.add(text);
        return this;
    }

    /// Adds a member to the structured content.
    public ListResult<T> extra(String key, JsonElement value) {
        this.extra.add(key, value);
        return this;
    }

    public ToolResult build() {
        List<String> lines = new ArrayList<>();
        if (this.summary != null) {
            lines.add(this.summary);
        }

        JsonArray items = new JsonArray();
        for (T item : this.page.items()) {
            lines.add(this.line.apply(item));
            items.add(this.json.apply(item));
        }

        JsonObject structured = this.extra.deepCopy();
        structured.add(this.itemsKey, items);
        structured.addProperty("total", this.page.total());

        String nextCursor = this.page.nextCursor();
        if (this.page.shrunk()) {
            this.notes.add("The list is shorter than when the cursor was handed out, so this page is empty. "
                           + "Call again without a cursor.");
        }
        else if (this.page.isPartial()) {
            int first = this.page.offset() + 1;
            int last = this.page.offset() + this.page.items().size();
            String more = "";
            if (nextCursor != null) {
                more = " Call again with cursor \"%s\" for more.".formatted(nextCursor);
                structured.addProperty("nextCursor", nextCursor);
            }

            lines.add("Showing %d-%d of %d.%s".formatted(first, last, this.page.total(), more));
        }

        if (this.unsavedFiles.isEmpty() == false) {
            lines.add("Unsaved changes in the editor, results may differ from the files on disk: "
                      + String.join(", ", this.unsavedFiles));
            structured.add("unsavedFiles", strings(this.unsavedFiles));
        }

        if (this.notes.isEmpty() == false) {
            lines.addAll(this.notes);
            structured.add("notes", strings(this.notes));
        }

        return ToolResult.of(String.join("\n", lines), structured);
    }

    private static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }
}
