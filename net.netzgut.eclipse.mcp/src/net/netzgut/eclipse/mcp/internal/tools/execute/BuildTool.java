package net.netzgut.eclipse.mcp.internal.tools.execute;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IBuildConfiguration;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.SubMonitor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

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
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `build`: an incremental or clean build of a project or the workspace, returning the problems afterwards.
///
/// The build runs as a job with the workspace's build rule, so it waits for a running auto-build and other builds.
@NullMarked
public final class BuildTool extends BaseTool {

    /// Problems beyond this many are counted, not listed.
    static final int LISTED = 100;

    private static final String NAME  = "build";
    private static final String TITLE = "Build";

    private static final String DESCRIPTION =
        "Builds a project and the projects it depends on, or the whole workspace without a path, after "
                                              + "refreshing them from disk. clean throws away the build output first. Returns the errors and "
                                              + "warnings of every project built, errors first, each with its project and a markerId for "
                                              + "get_quick_fixes. The first "
                                              + LISTED
                                              + " are listed; get_problems pages through the rest.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string",
                    "description": "Project, or any file or folder in it; absolute client path or /project/... path. Omit for the whole workspace"},
           "clean": {"type": "boolean", "description": "Clean before building; default false"},
           "severity": {"type": "string", "enum": ["error", "warning", "info"],
                        "description": "Lowest severity of the returned problems; default warning"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800,
                              "description": "Stop the build after this long; default 300"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = ListResult.outputSchema("problems", Problems.SCHEMA);

    private final Environment environment;

    public BuildTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.BUILD, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        PathContext paths = this.environment.paths();
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        String path = arguments.optionalString("path");
        boolean clean = arguments.bool("clean", false);

        List<IProject> projects;
        if (path == null) {
            projects = Arrays.stream(workspace.getRoot().getProjects()) //
                             .filter(IProject::isOpen) //
                             .toList();
        }
        else {
            IProject project = paths.resource(path).getProject();
            if (project == null || project.isOpen() == false) {
                throw new ToolFailure(path + " is not inside an open project.");
            }
            projects = List.of(project);
        }

        String names = projects.stream() //
                               .map(IProject::getName) //
                               .collect(Collectors.joining(", "));

        Duration timeout = Jobs.timeout(arguments.optionalInteger("timeoutSeconds"));
        long started = System.nanoTime();
        Jobs.Outcome<Boolean> outcome = Jobs.run("Build " + names,
                                                 workspace.getRuleFactory().buildRule(),
                                                 context,
                                                 Jobs.Deadline.after(timeout),
                                                 monitor -> build(projects, clean, path == null, monitor));

        long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        String removed = "";
        if (clean) {
            removed = " The clean step may already have removed the build output of %s; build again.".formatted(names);
        }

        switch (outcome) {
            case Jobs.Outcome.Cancelled<Boolean> _ -> {
                return ToolResult.error("The build of %s was cancelled.%s".formatted(names, removed));
            }
            case Jobs.Outcome.TimedOut<Boolean> _ -> {
                return ToolResult.error(("The build of %s did not finish within %d seconds and was stopped. "
                                         + "Pass a larger timeoutSeconds, up to %d.%s").formatted(names,
                                                                                                  timeout.toSeconds(),
                                                                                                  Jobs.MAX_TIMEOUT.toSeconds(),
                                                                                                  removed));
            }
            case Jobs.Outcome.StillRunning<Boolean> _ -> {
                return ToolResult.error(("The build of %s did not stop when asked and is still running in Eclipse. "
                                         + "Call get_problems when it has finished.").formatted(names));
            }
            case Jobs.Outcome.Completed<Boolean> _ -> {
                // Report the problems below
            }
        }

        List<IProject> built = path == null ? projects : withReferences(projects);
        List<Problems.Problem> problems = new ArrayList<>();
        try {
            int minimum = Problems.minimum(arguments.optionalString("severity"));
            for (IProject project : built) {
                problems.addAll(Problems.collect(project, minimum, paths));
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot read problems: " + e.getStatus().getMessage());
        }

        problems.sort(Comparator.comparingInt(Problems.Problem::severity).reversed());

        String kind = "Built";
        if (clean) {
            kind = "Cleaned and built";
        }

        String summary = String.format(Locale.ROOT,
                                       "%s %s in %.1f s. %s",
                                       kind,
                                       describe(path, projects),
                                       millis / 1000.0,
                                       Problems.summary(problems));

        JsonArray builtNames = new JsonArray();
        built.forEach(project -> builtNames.add(project.getName()));
        List<String> unsaved = UnsavedFiles.hostPaths().stream() //
                                           .map(paths::output) //
                                           .toList();

        Page<Problems.Problem> page = new Page<>(problems.subList(0, Math.min(LISTED, problems.size())), //
                                                 0,
                                                 problems.size(),
                                                 null,
                                                 false);

        ListResult<Problems.Problem> result = ListResult.of(page, "problems") //
                                                        .summary(summary) //
                                                        .extra("projects", builtNames) //
                                                        .extra("errors", new JsonPrimitive(Problems.errors(problems))) //
                                                        .extra("durationMs", new JsonPrimitive(millis)) //
                                                        .line(Problems::line) //
                                                        .json(Problems::json) //
                                                        .unsavedFiles(unsaved);
        if (page.isPartial()) {
            result.note("get_problems with a path pages through all %d problems.".formatted(problems.size()));
        }

        String note = paths.note();
        if (note != null) {
            result.note(note);
        }

        return result.build();
    }

    /// The projects and every project they reference, transitively, as a project build builds them.
    private static List<IProject> withReferences(List<IProject> projects) throws ToolFailure {
        Set<IProject> all = new LinkedHashSet<>();
        Deque<IProject> open = new ArrayDeque<>(projects);
        try {
            while (open.isEmpty() == false) {
                IProject project = open.removeFirst();
                if (project.isOpen() == false || all.add(project) == false) {
                    continue;
                }

                IBuildConfiguration[] referencedBuildConfigs =
                    project.getReferencedBuildConfigs(project.getActiveBuildConfig().getName(), false);
                for (IBuildConfiguration reference : referencedBuildConfigs) {
                    open.addLast(reference.getProject());
                }
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot read the project references: " + e.getStatus().getMessage());
        }

        return new ArrayList<>(all);
    }

    /// Refreshes and builds. A project build includes the projects it references.
    private static Boolean build(List<IProject> projects,
                                 boolean clean,
                                 boolean wholeWorkspace,
                                 IProgressMonitor monitor) throws CoreException {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        SubMonitor progress = SubMonitor.convert(monitor, projects.size() + 2);
        for (IProject project : projects) {
            project.refreshLocal(IResource.DEPTH_INFINITE, progress.split(1));
        }

        if (wholeWorkspace) {
            if (clean) {
                workspace.build(IncrementalProjectBuilder.CLEAN_BUILD, //
                                progress.split(1));
            }

            workspace.build(IncrementalProjectBuilder.INCREMENTAL_BUILD, //
                            progress.split(1));
            return Boolean.TRUE;
        }

        IBuildConfiguration[] configurations = new IBuildConfiguration[projects.size()];
        for (int i = 0; i < configurations.length; i++) {
            configurations[i] = projects.get(i).getActiveBuildConfig();
        }

        if (clean) {
            workspace.build(configurations, //
                            IncrementalProjectBuilder.CLEAN_BUILD,
                            false,
                            progress.split(1));
        }

        workspace.build(configurations, //
                        IncrementalProjectBuilder.INCREMENTAL_BUILD,
                        true,
                        progress.split(1));

        return Boolean.TRUE;
    }

    private static String describe(@Nullable String path, List<IProject> projects) {
        if (path == null) {
            return "the workspace (%d projects)".formatted(projects.size());
        }

        return projects.getFirst().getName();
    }
}
