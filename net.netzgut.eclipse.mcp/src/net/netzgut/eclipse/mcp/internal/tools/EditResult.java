package net.netzgut.eclipse.mcp.internal.tools;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.Problems;
import net.netzgut.eclipse.mcp.internal.paths.Location;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// The result of a tool that changed files: a summary, the unified diff per file, and notes.
///
/// The text shows the diffs up to [#MAX_TEXT_LINES] lines, cut between hunks; the structured content always holds them
/// in full.
@NullMarked
public final class EditResult {

    /// The text stops showing diffs after this many lines.
    static final int MAX_TEXT_LINES = 400;

    private static final int HEADER_LINES = 2;

    /// The changes to one file. `location` is the new place of a moved file.
    public record FileDiff(Location location, UnifiedDiff.Diff diff) {

        /// The path in the best known form; for a moved file, the new one.
        public String path() {
            return this.location.path();
        }
    }

    /// What a refactoring adds to its result, all optional.
    ///
    /// @param preview whether nothing was changed and the diffs show what a real call would do
    /// @param moves   the files moved or renamed
    /// @param warnings the warnings the agent accepted
    /// @param infos   Eclipse's infos about the change
    /// @param errors  the compile errors in the changed files after the change; empty for a preview
    /// @param errorsChecked whether `errors` was collected after the build; false when the build could not run
    public record Refactored(boolean preview,
                             List<String> moves,
                             List<String> warnings,
                             List<String> infos,
                             List<Problems.Problem> errors,
                             boolean errorsChecked) {

        /// Nothing added, as for an edit that is not a refactoring.
        public static final Refactored NONE = new Refactored(false, List.of(), List.of(), List.of(), List.of(), true);

        public Refactored {
            moves = List.copyOf(moves);
            warnings = List.copyOf(warnings);
            infos = List.copyOf(infos);
            errors = List.copyOf(errors);
        }
    }

    private EditResult() {
        // Static functions only
    }

    /// The output schema of [#of].
    public static JsonObject outputSchema() {
        return JsonParser.parseString("""
                                      {"type": "object", "properties": {
                                         "files": {"type": "array", "items": {"type": "object", "properties": {
                                           %s, "diff": {"type": "string", "description": "Unified diff"}},
                                           "required": ["path", "diff"]}},
                                         "changedLines": {"type": "integer"},
                                         "preview": {"type": "boolean", "description": "true when nothing was changed"},
                                         "moves": {"type": "array", "items": {"type": "string"}, "description": "Files moved or renamed"},
                                         "warnings": {"type": "array", "items": {"type": "string"}, "description": "Warnings accepted"},
                                         "infos": {"type": "array", "items": {"type": "string"}},
                                         "errors": {"type": "array", "items": %s,
                                                    "description": "Compile errors in the changed files after the change"},
                                         "errorsChecked": {"type": "boolean",
                                                           "description": "false when the errors after the change were not collected"},
                                         "notes": {"type": "array", "items": {"type": "string"}}},
                                       "required": ["files", "changedLines"]}
                                      """.formatted(Location.SCHEMA_PROPERTIES, Problems.SCHEMA)).getAsJsonObject();
    }

    /// The result: the summary, the diffs up to [#MAX_TEXT_LINES] lines, then the notes.
    ///
    /// The text is cut only between hunks. Once a hunk does not fit, no later hunk is shown, and the text names every
    /// file it does not show in full, with its changed lines.
    public static ToolResult of(String summary, List<FileDiff> diffs, List<String> notes) {
        return of(summary, diffs, notes, Refactored.NONE);
    }

    /// The result of a refactoring: the summary, then the compile errors, warnings, infos and moves, then the diffs
    /// and notes as [#of(String, List, List)] shows them.
    public static ToolResult of(String summary, //
                                List<FileDiff> diffs,
                                List<String> notes,
                                Refactored refactored) {
        JsonArray files = new JsonArray();
        int changed = 0;
        StringBuilder text = new StringBuilder(summary).append('\n');
        refactored.errors().forEach(error -> text.append(Problems.line(error)).append('\n'));
        refactored.warnings().forEach(warning -> text.append("Warning accepted: ").append(warning).append('\n'));
        refactored.infos().forEach(info -> text.append("Info: ").append(info).append('\n'));
        refactored.moves().forEach(move -> text.append("Moved: ").append(move).append('\n'));
        List<String> hidden = new ArrayList<>();
        int budget = MAX_TEXT_LINES;
        boolean full = false;

        for (FileDiff fileDiff : diffs) {
            UnifiedDiff.Diff diff = fileDiff.diff();
            JsonObject file = new JsonObject();
            fileDiff.location().addTo(file);
            file.addProperty("diff", diff.text());
            files.add(file);
            changed += diff.changedLines();

            int firstHunk = diff.hunks().isEmpty() ? 0 : diff.hunks().getFirst().lineCount();
            if (full || HEADER_LINES + firstHunk > budget) {
                full = true;
                hidden.add("%s (%d changed lines)".formatted(fileDiff.path(), diff.changedLines()));
                continue;
            }

            text.append(diff.header());
            budget -= HEADER_LINES;

            int hiddenChanges = 0;
            for (UnifiedDiff.Hunk hunk : diff.hunks()) {
                if (full == false && hunk.lineCount() <= budget) {
                    text.append(hunk.text());
                    budget -= hunk.lineCount();
                }
                else {
                    full = true;
                    hiddenChanges += hunk.changedLines();
                }
            }

            if (hiddenChanges > 0) {
                hidden.add("%s (%d more changed lines)".formatted(fileDiff.path(), hiddenChanges));
            }
        }

        if (hidden.isEmpty() == false) {
            text.append("Not shown here, but in the structured content: ").append(String.join(", ", hidden))
                .append(".\n");
        }

        notes.forEach(note -> text.append(note).append('\n'));
        text.setLength(text.length() - 1);

        JsonObject json = new JsonObject();
        json.add("files", files);
        json.addProperty("changedLines", changed);

        if (refactored.preview()) {
            json.addProperty("preview", true);
        }

        addStrings(json, "moves", refactored.moves());
        addStrings(json, "warnings", refactored.warnings());
        addStrings(json, "infos", refactored.infos());
        if (refactored.errors().isEmpty() == false) {
            JsonArray errors = new JsonArray();
            refactored.errors().forEach(error -> errors.add(Problems.json(error)));
            json.add("errors", errors);
        }

        if (refactored.preview() == false && refactored.errorsChecked() == false) {
            json.addProperty("errorsChecked", false);
        }

        addStrings(json, "notes", notes);

        return ToolResult.of(text.toString(), json);
    }

    private static void addStrings(JsonObject json, //
                                   String key,
                                   List<String> values) {
        if (values.isEmpty() == false) {
            JsonArray array = new JsonArray();
            values.forEach(array::add);
            json.add(key, array);
        }
    }
}
