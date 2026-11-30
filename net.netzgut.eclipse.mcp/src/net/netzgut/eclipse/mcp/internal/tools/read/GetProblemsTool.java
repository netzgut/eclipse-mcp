package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.Problems;
import net.netzgut.eclipse.mcp.internal.eclipse.UnsavedFiles;
import net.netzgut.eclipse.mcp.internal.eclipse.problems.ProblemBaseline;
import net.netzgut.eclipse.mcp.internal.eclipse.problems.ProblemBaselines;
import net.netzgut.eclipse.mcp.internal.eclipse.problems.ProblemDiff;
import net.netzgut.eclipse.mcp.internal.eclipse.problems.ProblemKeys;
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
                                              + "without one. Errors come first. Each problem has a markerId for get_quick_fixes. "
                                              + "To see only what an edit changed, call with baseline: true before it and "
                                              + "since: <baseline id> after it.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string",
                    "description": "File, folder or project; absolute client path or /project/... path. Omit for the whole workspace"},
           "severity": {"type": "string", "enum": ["error", "warning", "info"],
                        "description": "Lowest severity to include; default warning"},
           "baseline": {"type": "boolean",
                        "description": "Store the problems of this call and return a baseline id for since"},
           "since": {"type": "string",
                     "description": "A baseline id: list only problems added since, and count the fixed ones. Takes path and severity from the baseline"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = outputSchema();

    private final Environment      environment;
    private final ProblemBaselines baselines = new ProblemBaselines();

    public GetProblemsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        PathContext paths = this.environment.paths();
        String path = arguments.optionalString("path");
        String severity = arguments.optionalString("severity");
        int minimum = Problems.minimum(severity);

        IResource scope = ResourcesPlugin.getWorkspace().getRoot();
        if (path != null) {
            scope = paths.resource(path);
        }

        ProblemBaseline since = since(arguments.optionalString("since"), path == null ? null : scope, severity, minimum);
        if (since != null) {
            scope = baselineScope(since);
            minimum = since.minimum();
        }

        IProgressMonitor monitor = Jobs.monitor(context, Jobs.Deadline.after(Jobs.READ_TIMEOUT));
        List<String> notes;
        List<Problems.Problem> problems;
        try {
            if (scope.getType() == IResource.ROOT) {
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

        List<Problems.Problem> listed = problems;
        String summary = Problems.summary(problems);
        ProblemKeys keys = new ProblemKeys();
        @Nullable Integer fixed = null;
        if (since != null) {
            ProblemDiff<Problems.Problem> diff = ProblemDiff.of(since.counts(), problems, keys::key);
            listed = diff.added();
            fixed = diff.fixed();
            summary = "%d new, %d fixed since baseline %s.".formatted(listed.size(), diff.fixed(), since.id());
            if (listed.isEmpty() == false) {
                summary = summary + " New: " + Problems.summary(listed);
            }
        }

        @Nullable String stored = null;
        if (arguments.bool("baseline", false) && arguments.cursor() == null) {
            stored = this.baselines.add(scope.getFullPath().toString(), minimum, ProblemDiff.counts(problems, keys::key)).id();
        }

        Page<Problems.Problem> page = Page.of(listed, arguments, Page.DEFAULT_LIMIT);
        List<String> unsaved = UnsavedFiles.hostPaths() //
                                           .stream() //
                                           .map(paths::output) //
                                           .toList();
        ListResult<Problems.Problem> result = ListResult.of(page, "problems") //
                                                        .summary(summary) //
                                                        .line(Problems::line) //
                                                        .json(Problems::json) //
                                                        .unsavedFiles(unsaved);
        notes.forEach(result::note);
        if (fixed != null) {
            result.extra("fixed", new JsonPrimitive(fixed));
        }
        if (stored != null) {
            result.extra("baseline", new JsonPrimitive(stored));
            result.note("Stored as baseline %s. Pass since: \"%s\" to list only the problems added after this call."
                                                                                                               .formatted(stored, stored));
        }

        String note = paths.note();
        if (note != null) {
            result.note(note);
        }

        return result.build();
    }

    /// The baseline `id` names, checked against the call's own scope and severity. Absent without an id.
    ///
    /// @param scope the resource the call's `path` names, absent without a path
    private @Nullable ProblemBaseline since(@Nullable String id, //
                                            @Nullable IResource scope,
                                            @Nullable String severity,
                                            int minimum) throws ToolFailure {
        if (id == null) {
            return null;
        }

        ProblemBaseline baseline = this.baselines.find(id);
        if (baseline == null) {
            throw new ToolFailure(("Unknown baseline %s. Baselines last until Eclipse restarts, and the newest %d are "
                                   + "kept. Call with baseline: true for a new one.").formatted(id, ProblemBaselines.CAPACITY));
        }

        if (scope != null && scope.getFullPath().toString().equals(baseline.scope()) == false) {
            throw new ToolFailure("Baseline %s covers %s. Pass that path, or none.".formatted(id, baseline.scope()));
        }

        if (severity != null && minimum != baseline.minimum()) {
            throw new ToolFailure("Baseline %s holds severity %s and up. Pass that severity, or none."
                                                                                              .formatted(id, severityName(baseline.minimum())));
        }

        return baseline;
    }

    private static IResource baselineScope(ProblemBaseline baseline) throws ToolFailure {
        IResource resource = ResourcesPlugin.getWorkspace().getRoot().findMember(baseline.scope());
        if (resource == null) {
            throw new ToolFailure("The scope of baseline %s, %s, no longer exists.".formatted(baseline.id(), baseline.scope()));
        }

        return resource;
    }

    private static String severityName(int minimum) {
        return switch (minimum) {
            case IMarker.SEVERITY_ERROR -> "error";
            case IMarker.SEVERITY_INFO -> "info";
            default -> "warning";
        };
    }

    private static JsonObject outputSchema() {
        JsonObject schema = ListResult.outputSchema("problems", Problems.SCHEMA);
        JsonObject properties = schema.getAsJsonObject("properties");
        properties.add("baseline",
                       JsonParser.parseString("{\"type\": \"string\", \"description\": \"The id of the baseline this call stored\"}"));
        properties.add("fixed",
                       JsonParser.parseString("{\"type\": \"integer\", \"description\": \"Baseline problems that are gone\"}"));
        return schema;
    }
}
