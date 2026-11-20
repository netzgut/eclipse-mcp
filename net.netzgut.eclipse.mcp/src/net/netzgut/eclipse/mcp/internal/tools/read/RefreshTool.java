package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;

/// `refresh`: makes Eclipse see changes on disk and waits for the resulting build.
@NullMarked
public final class RefreshTool extends BaseTool {

    private static final String NAME  = "refresh";
    private static final String TITLE = "Refresh";

    private static final String DESCRIPTION =
        "Makes Eclipse pick up files changed on disk and waits for the build that follows. Other tools do "
                                              + "this for the folders that hold code, so call it only to refresh something else, such as a whole "
                                              + "project after a git checkout or build output. Without paths it refreshes every open project "
                                              + "completely.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "paths": {"type": "array", "items": {"type": "string"},
                     "description": "Files or folders to refresh; absolute client paths or /project/... paths"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = ListResult.outputSchema("refreshed", "{\"type\": \"string\"}");

    private final Environment environment;

    public RefreshTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        PathContext paths = this.environment.paths();
        List<IResource> resources = new ArrayList<>();
        for (String path : arguments.strings("paths")) {
            resources.add(paths.resource(path));
        }

        IProgressMonitor monitor = Jobs.monitor(context, Jobs.Deadline.after(Jobs.READ_TIMEOUT));
        List<String> notes;
        try {
            if (resources.isEmpty()) {
                notes = Freshness.ensureWorkspace(Freshness.Reach.EVERYTHING, this.environment.build(), monitor);
            }
            else {
                notes = Freshness.ensure(resources, Freshness.Reach.EVERYTHING, this.environment.build(), monitor);
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Refresh failed: " + e.getStatus().getMessage());
        }
        catch (OperationCanceledException _) {
            return ToolResult.error("Cancelled.");
        }

        List<String> refreshed = resources.stream().map(paths::output).toList();
        String summary = "Refreshed every open project.";
        if (refreshed.isEmpty() == false) {
            summary = "Refreshed " + refreshed.size() + " path(s):";
        }

        ListResult<String> result = ListResult.of(Page.all(refreshed), "refreshed") //
                                              .summary(summary) //
                                              .line(path -> path) //
                                              .json(JsonPrimitive::new);
        notes.forEach(result::note);

        return result.build();
    }
}
