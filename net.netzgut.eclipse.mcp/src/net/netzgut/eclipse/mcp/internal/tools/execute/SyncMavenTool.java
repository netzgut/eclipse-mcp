package net.netzgut.eclipse.mcp.internal.tools.execute;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.m2e.core.MavenPlugin;
import org.eclipse.m2e.core.project.MavenUpdateRequest;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `sync_maven`: an m2e update of a Maven project and the modules inside its folder, like Maven > Update Project.
///
/// This class uses m2e, an optional dependency. Create it only when [#isAvailable] says m2e is installed.
@NullMarked
public final class SyncMavenTool extends BaseTool {

    static final String M2E = "org.eclipse.m2e.core";

    /// The marker type of every problem m2e reports on a project, such as a missing dependency or an invalid pom.
    static final String MAVEN_PROBLEM = "org.eclipse.m2e.core.maven2Problem";

    /// Problems listed in the result. The rest are counted.
    static final int LISTED_PROBLEMS = 10;

    private record Problem(String path, int line, String message) {
    }

    private static final String NAME  = "sync_maven";
    private static final String TITLE = "Update Maven Project";

    private static final String DESCRIPTION =
        "Updates a Maven project in Eclipse through m2e, like Maven > Update Project: dependencies, source folders "
                                              + "and compiler settings follow the pom. Needed after changing a pom.xml. Updates the given project "
                                              + "and every Maven project inside its folder, such as the modules of a parent. Reports the Maven "
                                              + "errors left afterwards, such as a dependency that cannot be resolved.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "A Maven project, or any file or folder in it; absolute client path or /project/... path"},
           "forceUpdate": {"type": "boolean",
                           "description": "Check the remote repositories for newer snapshots and releases, like Force Update; default false"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800,
                              "description": "Stop after this long; default 300"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "projects": {"type": "array", "items": {"type": "string"}, "description": "The projects updated"},
                                  "ok": {"type": "boolean", "description": "Whether no Maven error is left"},
                                  "errors": {"type": "integer", "description": "Number of Maven errors left"},
                                  "problems": {"type": "array", "items": {"type": "object", "properties": {
                                     "path": {"type": "string"}, "line": {"type": "integer"}, "message": {"type": "string"}},
                                   "required": ["path", "message"]}, "description": "The first Maven errors"},
                                  "message": {"type": "string", "description": "Why the update failed"}},
                                "required": ["projects", "ok"]}
                               """)
                  .getAsJsonObject();

    private final Environment environment;

    public SyncMavenTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.BUILD, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    /// Whether m2e is installed.
    public static boolean isAvailable() {
        return Platform.getBundle(M2E) != null;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        String path = arguments.string("path");
        PathContext paths = this.environment.paths();
        IProject project = paths.resource(path).getProject();
        if (project == null || project.isOpen() == false) {
            throw new ToolFailure(path + " is not inside an open project.");
        }

        if (MavenPlugin.isMavenProject(project) == false) {
            throw new ToolFailure(project.getName() + " is not a Maven project imported with m2e.");
        }

        List<IProject> projects = withModules(project);
        List<String> names = projects.stream().map(IProject::getName).toList();
        boolean offline = MavenPlugin.getMavenConfiguration().isOffline();
        boolean forceUpdate = arguments.bool("forceUpdate", false);

        JsonObject json = new JsonObject();
        JsonArray projectsJson = new JsonArray();
        names.forEach(projectsJson::add);
        json.add("projects", projectsJson);

        Jobs.Outcome<Boolean> outcome;
        try {
            outcome = Jobs.run("Maven update " + project.getName(),
                               MavenPlugin.getProjectConfigurationManager().getRule(),
                               context,
                               Jobs.deadline(arguments.optionalInteger("timeoutSeconds")),
                               monitor -> {
                                   // m2e takes one pom per request
                                   for (IProject each : projects) {
                                       if (monitor.isCanceled()) {
                                           return Boolean.FALSE;
                                       }

                                       MavenPlugin.getProjectConfigurationManager()
                                                  .updateProjectConfiguration(new MavenUpdateRequest(each,
                                                                                                     offline,
                                                                                                     forceUpdate),
                                                                              monitor);
                                   }

                                   return Boolean.TRUE;
                               });
        }
        catch (ToolFailure e) {
            json.addProperty("ok", false);
            json.addProperty("message", e.getMessage());
            return new ToolResult("The Maven update of %s failed: %s".formatted(project.getName(), e.getMessage()),
                                  json,
                                  true);
        }

        if ((outcome instanceof Jobs.Outcome.Completed<Boolean>(Boolean finished) && finished) == false) {
            return ToolResult.error("The Maven update of %s was stopped before it finished.".formatted(project.getName()));
        }

        List<Problem> problems = problems(projects, paths);
        json.addProperty("ok", problems.isEmpty());
        json.addProperty("errors", problems.size());

        String updated = project.getName();
        if (projects.size() > 1) {
            updated += " and %d modules".formatted(projects.size() - 1);
        }

        if (problems.isEmpty()) {
            return ToolResult.of("Updated the Maven configuration of %s. get_problems shows the compile errors.".formatted(updated),
                                 json);
        }

        JsonArray problemsJson = new JsonArray();
        StringBuilder text =
            new StringBuilder("Updated the Maven configuration of %s. %d Maven errors are left:".formatted(updated,
                                                                                                           problems.size()));
        for (Problem problem : problems.subList(0, Math.min(LISTED_PROBLEMS, problems.size()))) {
            problemsJson.add(json(problem));
            text.append('\n').append(problem.path());
            if (problem.line() > 0) {
                text.append(':').append(problem.line());
            }
            text.append(' ').append(problem.message());
        }

        if (problems.size() > LISTED_PROBLEMS) {
            text.append("\nget_problems shows the other %d.".formatted(problems.size() - LISTED_PROBLEMS));
        }

        json.add("problems", problemsJson);
        return new ToolResult(text.toString(), json, true);
    }

    /// The project and every open Maven project whose folder lies inside its folder, sorted by name after the project.
    private static List<IProject> withModules(IProject project) {
        List<IProject> projects = new ArrayList<>();
        projects.add(project);

        IPath location = project.getLocation();
        if (location == null) {
            return projects;
        }

        Path root = location.toPath();
        Arrays.stream(ResourcesPlugin.getWorkspace().getRoot().getProjects())
              .filter(other -> other.equals(project) == false).filter(IProject::isOpen)
              .filter(other -> other.getLocation() != null && other.getLocation().toPath().startsWith(root))
              .filter(MavenPlugin::isMavenProject).sorted(Comparator.comparing(IProject::getName))
              .forEach(projects::add);

        return projects;
    }

    /// The Maven errors on the projects, in project order.
    private static List<Problem> problems(List<IProject> projects, //
                                          PathContext paths) {
        List<Problem> problems = new ArrayList<>();
        for (IProject project : projects) {
            IMarker[] markers;
            try {
                markers = project.findMarkers(MAVEN_PROBLEM, true, IResource.DEPTH_INFINITE);
            }
            catch (CoreException _) {
                continue;
            }

            for (IMarker marker : markers) {
                if (marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO) == IMarker.SEVERITY_ERROR) {
                    problems.add(new Problem(paths.output(marker.getResource()),
                                             marker.getAttribute(IMarker.LINE_NUMBER, 0),
                                             marker.getAttribute(IMarker.MESSAGE, "")));
                }
            }
        }

        return problems;
    }

    private static JsonObject json(Problem problem) {
        JsonObject json = new JsonObject();
        json.addProperty("path", problem.path());
        if (problem.line() > 0) {
            json.addProperty("line", problem.line());
        }
        json.addProperty("message", problem.message());
        return json;
    }
}
