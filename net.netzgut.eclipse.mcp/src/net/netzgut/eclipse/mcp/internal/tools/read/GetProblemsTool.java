package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.List;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.Problems;
import net.netzgut.eclipse.mcp.internal.eclipse.UnsavedFiles;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;

/// `get_problems`: compile errors, warnings and other problem markers, after refreshing and building.
@NullMarked
public final class GetProblemsTool extends BaseTool {

    private static final String NAME  = "get_problems";
    private static final String TITLE = "Get Problems";

    private static final String DESCRIPTION =
        "Lists compile errors, warnings and other problems Eclipse reports, after refreshing the files from "
                                              + "disk and waiting for the build. Scope: a file, folder or project path, or the whole workspace "
                                              + "without one. Errors come first. Each problem has a markerId for get_quick_fixes.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string",
                    "description": "File, folder or project; absolute client path or /project/... path. Omit for the whole workspace"},
           "severity": {"type": "string", "enum": ["error", "warning", "info"],
                        "description": "Lowest severity to include; default warning"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = ListResult.outputSchema("problems", Problems.SCHEMA);

    private final Environment environment;

    public GetProblemsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        PathContext paths = this.environment.paths();
        String path = arguments.optionalString("path");
        int minimum = Problems.minimum(arguments.optionalString("severity"));

        IResource scope = ResourcesPlugin.getWorkspace().getRoot();
        if (path != null) {
            scope = paths.resource(path);
        }

        IProgressMonitor monitor = Jobs.monitor(context, Jobs.Deadline.after(Jobs.READ_TIMEOUT));
        List<String> notes;
        List<Problems.Problem> problems;
        try {
            if (path == null) {
                notes = Freshness.ensureWorkspace(this.environment.build(), monitor);
            }
            else {
                notes = Freshness.ensure(List.of(scope), this.environment.build(), monitor);
            }

            problems = Problems.collect(scope, minimum, paths);
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot read problems: " + e.getStatus().getMessage());
        }
        catch (OperationCanceledException _) {
            return ToolResult.error("Cancelled.");
        }

        Page<Problems.Problem> page = Page.of(problems, arguments, Page.DEFAULT_LIMIT);
        List<String> unsaved = UnsavedFiles.hostPaths() //
                                           .stream() //
                                           .map(paths::output) //
                                           .toList();
        ListResult<Problems.Problem> result = ListResult.of(page, "problems") //
                                                        .summary(Problems.summary(problems)) //
                                                        .line(Problems::line) //
                                                        .json(Problems::json) //
                                                        .unsavedFiles(unsaved);
        notes.forEach(result::note);

        String note = paths.note();
        if (note != null) {
            result.note(note);
        }

        return result.build();
    }
}
