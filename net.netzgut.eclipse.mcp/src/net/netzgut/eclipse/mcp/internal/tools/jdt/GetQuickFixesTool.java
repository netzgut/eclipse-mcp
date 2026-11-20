package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.ui.IMarkerResolution;
import org.eclipse.ui.IMarkerResolution2;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.eclipse.QuickFixes;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.JavaIndexes;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_quick_fixes`: the quick fixes Eclipse offers for a problem from `get_problems`.
@NullMarked
public final class GetQuickFixesTool extends JdtTool {

    private static final int MAX_DESCRIPTION = 300;

    /// One fix.
    ///
    /// @param index 1-based position in Eclipse's list, which `apply_quick_fix` takes
    record Fix(int index, //
               String label,
               String description) {
    }

    private static final String NAME  = "get_quick_fixes";
    private static final String TITLE = "Get Quick Fixes";

    private static final String DESCRIPTION =
        "Lists the quick fixes Eclipse offers for a problem, such as adding an import or creating a missing "
                                              + "method. Pass the markerId from get_problems. Changes nothing; each fix has an index for "
                                              + "apply_quick_fix.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "markerId": {"type": "integer", "format": "int64", "minimum": 0, "description": "The markerId of a problem from get_problems"}},
         "required": ["markerId"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        ListResult.outputSchema("fixes",
                                """
                                {"type": "object", "properties": {"index": {"type": "integer"}, "label": {"type": "string"},
                                 "description": {"type": "string"}}, "required": ["index", "label"]}
                                """);

    public GetQuickFixesTool(Environment environment) {
        super(environment, NAME, TITLE, DESCRIPTION, INPUT_SCHEMA, OUTPUT_SCHEMA);
    }

    @Override
    protected ToolResult query(JdtCall call) throws ToolFailure, CoreException {
        long id = call.arguments().longValue("markerId", -1);
        IMarker marker = QuickFixes.marker(id);
        if (marker != null) {
            call.refresh(marker.getResource());
        }

        if (marker == null || marker.exists() == false) {
            throw new ToolFailure(("There is no problem with markerId %d. The problems change when files change; "
                                   + "call get_problems again.").formatted(id));
        }

        JavaIndexes.waitUntilReady(call.monitor());
        List<Fix> fixes = new ArrayList<>();
        for (IMarkerResolution resolution : QuickFixes.of(marker)) {
            String description = "";
            if (resolution instanceof IMarkerResolution2 described && described.getDescription() != null) {
                description = plain(described.getDescription());
            }

            fixes.add(new Fix(fixes.size() + 1, resolution.getLabel(), description));
        }

        String problem = "%s:%d: %s".formatted(call.paths().output(marker.getResource()),
                                               marker.getAttribute(IMarker.LINE_NUMBER, 0),
                                               marker.getAttribute(IMarker.MESSAGE, ""));
        String summary = "%d quick fixes for %s".formatted(fixes.size(), problem);
        if (fixes.isEmpty()) {
            summary = "No quick fixes for " + problem;
        }

        Page<Fix> page = Page.all(fixes);

        return call.list(ListResult.of(page, "fixes") //
                                   .summary(summary) //
                                   .extra("markerId", new JsonPrimitive(id)) //
                                   .line(fix -> "%d. %s".formatted(fix.index(), fix.label())) //
                                   .json(GetQuickFixesTool::json));
    }

    private static JsonObject json(Fix fix) {
        JsonObject json = new JsonObject();
        json.addProperty("index", fix.index());
        json.addProperty("label", fix.label());

        if (fix.description().isEmpty() == false) {
            json.addProperty("description", fix.description());
        }

        return json;
    }

    /// Text without HTML tags and runs of whitespace, cut to a short length.
    static String plain(String html) {
        String text = html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").strip();
        if (text.length() > MAX_DESCRIPTION) {
            return text.substring(0, MAX_DESCRIPTION) + "...";
        }

        return text;
    }
}
