package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.runtime.CoreException;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.Edits;
import net.netzgut.eclipse.mcp.internal.eclipse.QuickFixes;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaIndexes;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `apply_quick_fix`: applies one of the fixes `get_quick_fixes` lists, and saves the result.
@NullMarked
public final class ApplyQuickFixTool extends JdtTool {

    private static final String NAME  = "apply_quick_fix";
    private static final String TITLE = "Apply Quick Fix";

    private static final String DESCRIPTION =
        "Applies a quick fix from get_quick_fixes, by markerId, index and label, and saves the changed files. "
                                              + "If the fix at that index has another label now, the call is refused. Eclipse applies the fix in "
                                              + "an editor, which it opens and leaves open; Edit > Undo there reverts it. Returns the diff. "
                                              + "Refused while any editor in Eclipse has unsaved changes, because a fix may change any file.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "markerId": {"type": "integer", "format": "int64", "minimum": 0, "description": "The markerId of a problem from get_problems"},
           "index": {"type": "integer", "minimum": 1, "description": "The fix's index from get_quick_fixes"},
           "label": {"type": "string", "description": "The fix's label from get_quick_fixes, to make sure the same fix is applied"}},
         "required": ["markerId", "index", "label"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = EditResult.outputSchema();

    public ApplyQuickFixTool(Environment environment) {
        super(environment, Tier.EDIT, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        long id = call.arguments().longValue("markerId", -1);
        int index = call.arguments().integer("index", 1);
        IMarker marker = QuickFixes.marker(id);
        if (marker != null) {
            call.refresh(marker.getResource());
        }

        if (marker == null || marker.exists() == false) {
            throw new ToolFailure(("There is no problem with markerId %d. The problems change when files change; "
                                   + "call get_problems again.").formatted(id));
        }

        String label = call.arguments().string("label");
        String file = call.paths().output(marker.getResource());

        JavaIndexes.waitUntilReady(call.monitor());
        QuickFixes.Applied applied;
        try {
            applied = QuickFixes.apply(marker, index, label, call.paths());
        }
        catch (ToolFailure e) {
            throw new ToolFailure("%s The fix was for %s.".formatted(e.getMessage(), file));
        }

        List<EditResult.FileDiff> diffs = Edits.diffs(applied.before(), applied.moved(), call.paths());
        List<String> notes = new ArrayList<>(applied.notes());
        notes.addAll(call.notes());
        String summary =
            "Applied \"%s\" and saved %d files. Edit > Undo in the editor of %s reverts it.".formatted(label,
                                                                                                       diffs.size(),
                                                                                                       file);

        return EditResult.of(summary, diffs, notes);
    }
}
