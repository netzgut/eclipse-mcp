package net.netzgut.eclipse.mcp.internal.tools.execute;

import java.util.Optional;

import org.eclipse.buildship.core.GradleBuild;
import org.eclipse.buildship.core.GradleCore;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `sync_gradle`: a Buildship synchronization of the Gradle build a project belongs to.
///
/// This class uses Buildship, an optional dependency. Create it only when [#isAvailable] says Buildship is installed.
@NullMarked
public final class SyncGradleTool extends BaseTool {

    static final String BUILDSHIP = "org.eclipse.buildship.core";

    private static final String NAME  = "sync_gradle";
    private static final String TITLE = "Sync Gradle Project";

    private static final String DESCRIPTION =
        "Synchronizes a Gradle build with Eclipse through Buildship, like Gradle > Refresh Gradle Project: "
                                              + "projects, source folders and dependencies follow the build files. Needed after changing "
                                              + "build.gradle or settings.gradle. Synchronizes the whole build the given project belongs to.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "A Gradle project, or any file or folder in it; absolute client path or /project/... path"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800,
                              "description": "Stop after this long; default 300"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {"project": {"type": "string"}, "ok": {"type": "boolean"},
                                "message": {"type": "string"}}, "required": ["project", "ok"]}
                               """)
                  .getAsJsonObject();

    private final Environment environment;

    public SyncGradleTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.BUILD, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    /// Whether Buildship is installed.
    public static boolean isAvailable() {
        return Platform.getBundle(BUILDSHIP) != null;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        String path = arguments.string("path");
        IProject project = this.environment.paths().resource(path).getProject();
        if (project == null || project.isOpen() == false) {
            throw new ToolFailure(path + " is not inside an open project.");
        }

        Optional<GradleBuild> build = GradleCore.getWorkspace().getBuild(project);
        if (build.isEmpty()) {
            throw new ToolFailure(project.getName() + " is not a Gradle project imported with Buildship.");
        }

        Jobs.Outcome<IStatus> outcome = Jobs.run("Gradle sync " + project.getName(),
                                                 null,
                                                 context,
                                                 Jobs.deadline(arguments.optionalInteger("timeoutSeconds")),
                                                 monitor -> build.get().synchronize(monitor).getStatus());
        @Nullable
        IStatus status = null;
        if (outcome instanceof Jobs.Outcome.Completed<IStatus>(IStatus completed)) {
            status = completed;
        }

        if (status == null) {
            return ToolResult.error("The Gradle sync of %s was stopped before it finished.".formatted(project.getName()));
        }

        JsonObject json = new JsonObject();
        json.addProperty("project", project.getName());
        json.addProperty("ok", status.isOK());

        if (status.isOK()) {
            return ToolResult.of("Synchronized the Gradle build of %s. get_problems shows the compile errors.".formatted(project.getName()),
                                 json);
        }

        String message = status.getMessage();
        Throwable cause = status.getException();
        if (cause != null && cause.getMessage() != null) {
            message = message + ": " + cause.getMessage();
        }

        json.addProperty("message", message);

        return new ToolResult("The Gradle sync of %s failed: %s".formatted(project.getName(), message), json, true);
    }
}
