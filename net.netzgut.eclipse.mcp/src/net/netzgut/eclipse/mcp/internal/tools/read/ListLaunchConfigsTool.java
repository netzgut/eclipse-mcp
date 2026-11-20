package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.Globs;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;

/// `list_launch_configs`: the run configurations, without arguments or environment, which can hold secrets.
@NullMarked
public final class ListLaunchConfigsTool extends BaseTool {

    private static final String PROJECT_ATTRIBUTE   = "org.eclipse.jdt.launching.PROJECT_ATTR";
    private static final String MAIN_TYPE_ATTRIBUTE = "org.eclipse.jdt.launching.MAIN_TYPE";
    private static final String PRIVATE_ATTRIBUTE   = "org.eclipse.debug.ui.private";

    /// A launch configuration as reported. Arguments and environment are left out: they can hold secrets.
    record Config(String name, String type, String project, String mainClass, boolean allowed) {
    }

    private static final String NAME  = "list_launch_configs";
    private static final String TITLE = "List Launch Configurations";

    private static final String DESCRIPTION =
        "Lists the run configurations of the workspace: name, type, project, main class and whether the agent "
                                              + "may start it (the launch allowlist in Preferences > MCP Server). Arguments and environment "
                                              + "variables are never shown.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        ListResult.outputSchema("configurations",
                                """
                                {"type": "object", "properties": {"name": {"type": "string"}, "type": {"type": "string"},
                                 "project": {"type": "string"}, "mainClass": {"type": "string"}, "allowed": {"type": "boolean"}},
                                 "required": ["name", "type", "allowed"]}
                                """);

    private final Environment environment;

    public ListLaunchConfigsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        List<String> allowlist = this.environment.settings().get().launchAllowlist();
        List<Config> configs = new ArrayList<>();
        try {
            for (ILaunchConfiguration config : DebugPlugin.getDefault().getLaunchManager().getLaunchConfigurations()) {
                if (config.getAttribute(PRIVATE_ATTRIBUTE, false)) {
                    continue;
                }
                configs.add(new Config(config.getName(),
                                       config.getType().getName(),
                                       config.getAttribute(PROJECT_ATTRIBUTE, ""),
                                       config.getAttribute(MAIN_TYPE_ATTRIBUTE, ""),
                                       Globs.anyMatches(allowlist, config.getName())));
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot read the launch configurations: " + e.getStatus().getMessage());
        }

        configs.sort(Comparator.comparing(Config::name));

        Page<Config> page = Page.of(configs, arguments, Page.DEFAULT_LIMIT);
        long allowed = configs.stream().filter(Config::allowed).count();
        return ListResult.of(page, "configurations") //
                         .summary("%d launch configurations, %d allowed for the agent".formatted(configs.size(),
                                                                                                 allowed)) //
                         .line(ListLaunchConfigsTool::line) //
                         .json(ListLaunchConfigsTool::json) //
                         .build();
    }

    private static String line(Config config) {
        StringBuilder line = new StringBuilder(config.name()).append(" (").append(config.type());
        if (config.project().isEmpty() == false) {
            line.append(", project ").append(config.project());
        }

        if (config.mainClass().isEmpty() == false) {
            line.append(", main ").append(config.mainClass());
        }

        line.append(")");
        if (config.allowed() == false) {
            line.append(" not allowed");
        }

        return line.toString();
    }

    private static JsonObject json(Config config) {
        JsonObject json = new JsonObject();
        json.addProperty("name", config.name());
        json.addProperty("type", config.type());
        if (config.project().isEmpty() == false) {
            json.addProperty("project", config.project());
        }

        if (config.mainClass().isEmpty() == false) {
            json.addProperty("mainClass", config.mainClass());
        }

        json.addProperty("allowed", config.allowed());

        return json;
    }
}
