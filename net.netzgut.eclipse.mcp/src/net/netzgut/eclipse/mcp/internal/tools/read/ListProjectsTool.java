package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;

/// `list_projects`: the workspace's projects with path, state and kind.
@NullMarked
public final class ListProjectsTool extends BaseTool {

    private static final Map<String, String> NATURES = Map.of("org.eclipse.jdt.core.javanature",
                                                              "java",
                                                              "org.eclipse.buildship.core.gradleprojectnature",
                                                              "gradle",
                                                              "org.eclipse.m2e.core.maven2Nature",
                                                              "maven");

    private record Project(String name, String path, boolean open, List<String> kinds) {
    }

    private static final String NAME  = "list_projects";
    private static final String TITLE = "List Projects";

    private static final String DESCRIPTION =
        "Lists the projects of the Eclipse workspace: name, path, whether open, and kind (java, gradle, "
                                              + "maven). Paths are in the client's form when a path mapping is set; otherwise workspace paths.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        ListResult.outputSchema("projects",
                                """
                                {"type": "object", "properties": {"name": {"type": "string"}, "path": {"type": "string"},
                                 "open": {"type": "boolean"}, "kinds": {"type": "array", "items": {"type": "string"}}},
                                 "required": ["name", "path", "open", "kinds"]}
                                """);

    private final Environment environment;

    public ListProjectsTool(Environment environment) {
        super(NAME, //
              TITLE,
              DESCRIPTION,
              Tier.READ,
              INPUT_SCHEMA,
              OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        PathContext paths = this.environment.paths();
        List<Project> projects = Arrays.stream(ResourcesPlugin.getWorkspace().getRoot().getProjects()) //
                                       .sorted(Comparator.comparing(IProject::getName)) //
                                       .map(project -> describe(project, paths)) //
                                       .toList();

        Page<Project> page = Page.of(projects, arguments, Page.DEFAULT_LIMIT);

        ListResult<Project> result = ListResult.of(page, "projects") //
                                               .summary(projects.size() + " projects") //
                                               .line(ListProjectsTool::line) //
                                               .json(ListProjectsTool::json);
        String note = paths.note();
        if (note != null) {
            result.note(note);
        }

        return result.build();
    }

    private static Project describe(IProject project, PathContext paths) {
        List<String> kinds = new ArrayList<>();
        if (project.isOpen()) {
            for (var nature : NATURES.entrySet()) {
                if (hasNature(project, nature.getKey())) {
                    kinds.add(nature.getValue());
                }
            }

            kinds.sort(null);
        }

        return new Project(project.getName(), //
                           paths.output(project),
                           project.isOpen(),
                           kinds);
    }

    private static boolean hasNature(IProject project, String natureId) {
        try {
            return project.hasNature(natureId);
        }
        catch (CoreException _) {
            return false;
        }
    }

    private static String line(Project project) {
        String state = "";
        if (project.open() == false) {
            state = " (closed)";
        }

        String kinds = "";
        if (project.kinds().isEmpty() == false) {
            kinds = " [" + String.join(", ", project.kinds()) + "]";
        }

        return project.name() + " " + project.path() + kinds + state;
    }

    private static JsonObject json(Project project) {
        JsonArray kinds = new JsonArray();
        project.kinds().forEach(kinds::add);

        JsonObject json = new JsonObject();
        json.addProperty("name", project.name());
        json.addProperty("path", project.path());
        json.addProperty("open", project.open());
        json.add("kinds", kinds);

        return json;
    }
}
