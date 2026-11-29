package net.netzgut.eclipse.mcp.internal.tools.execute;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.Freshness;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchGroups;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.Launches;
import net.netzgut.eclipse.mcp.internal.eclipse.UnsavedFiles;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Attach;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.RunOptions;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.Globs;
import net.netzgut.eclipse.mcp.internal.tools.debug.RunOptionArguments;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `launch`: starts a launch configuration on the allowlist and returns its launch id at once.
///
/// With `restart`, the agent's running launches of the same configuration are stopped first. A Java configuration whose
/// project has compile errors is refused: Eclipse would ask the user in a dialog.
@NullMarked
public final class LaunchTool extends BaseTool {

    private static final String PRIVATE_ATTRIBUTE = "org.eclipse.debug.ui.private";

    /// One lock per configuration name, so two restarts of it do not interleave their stop and start.
    private static final Map<String, Object> RESTARTS = new ConcurrentHashMap<>();

    private static final String NAME  = "launch";
    private static final String TITLE = "Launch";

    private static final String DESCRIPTION =
        "Starts a run configuration from list_launch_configs and returns its launch id, such as L4, at once. "
                                              + "read_console follows its output, terminate stops it. Only configurations on the launch allowlist "
                                              + "(Preferences > MCP Server) may be started. restart stops this configuration's running launches "
                                              + "that the agent started first. Refused while the project has compile errors. Debug mode needs the debug "
                                              + "tier. In debug mode every agent breakpoint applies, or those named in breakpoints; the user's "
                                              + "breakpoints apply only with userBreakpoints. Eclipse's suspend on uncaught exceptions applies as its "
                                              + "preferences say. A Remote Java Application configuration may attach to "
                                              + "localhost or 127.0.0.1 only.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "configuration": {"type": "string", "description": "Name of the launch configuration"},
           "mode": {"type": "string", "enum": ["run", "debug"], "description": "Default run"},
           "restart": {"type": "boolean", "description": "Stop the agent's running launches of it first; default false"},
           %s},
         "required": ["configuration"], "additionalProperties": false}
        """.formatted(RunOptionArguments.SCHEMA_PROPERTIES);

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {"launch": {"type": "string"}, "configuration": {"type": "string"},
                                "mode": {"type": "string"}, "stopped": {"type": "array", "items": {"type": "string"},
                                "description": "Launch ids stopped by restart"},
                                "members": {"type": "array", "items": {"type": "string"},
                                "description": "Launch ids a launch group started"}},
                                "required": ["launch", "configuration", "mode"]}
                               """)
                  .getAsJsonObject();

    private final Environment environment;

    public LaunchTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.LAUNCH, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        String name = arguments.string("configuration");
        String mode = arguments.optionalString("mode");
        if (mode == null) {
            mode = ILaunchManager.RUN_MODE;
        }

        String launchMode = mode;
        boolean debug = ILaunchManager.DEBUG_MODE.equals(launchMode);
        if (debug && this.environment.settings().get().tiers().contains(Tier.DEBUG) == false) {
            throw new ToolFailure("Debug mode needs the debug tier. The user can switch it on in Preferences > MCP "
                                  + "Server.");
        }

        RunOptions options = RunOptions.DEFAULT;
        if (debug) {
            options = RunOptionArguments.parse(arguments, this.environment.debugger().breakpoints());
        }
        else if (arguments.has("breakpoints") || arguments.has("userBreakpoints")) {
            throw new ToolFailure("breakpoints and userBreakpoints apply in debug mode only.");
        }

        List<String> allowlist = this.environment.settings().get().launchAllowlist();
        if (Globs.anyMatches(allowlist, name) == false) {
            throw new ToolFailure(("%s is not on the launch allowlist. The user can add it in Preferences > MCP "
                                   + "Server.").formatted(name));
        }

        Jobs.Deadline deadline = Jobs.Deadline.after(Jobs.DEFAULT_TIMEOUT);
        ILaunchConfiguration configuration = configuration(name);
        Set<String> members;
        try {
            members = LaunchGroups.members(configuration);
            List<String> refused = members.stream() //
                                          .filter(member -> Globs.anyMatches(allowlist, member) == false) //
                                          .toList();
            if (refused.isEmpty() == false) {
                throw new ToolFailure(("%s is a launch group that also starts %s. Every configuration of a group must "
                                       + "be on the launch allowlist. The user can add it in Preferences > MCP "
                                       + "Server.").formatted(name, String.join(", ", refused)));
            }

            if (debug == false && this.environment.settings().get().tiers().contains(Tier.DEBUG) == false) {
                Set<String> debugMembers = LaunchGroups.debugMembers(configuration, launchMode);
                if (debugMembers.isEmpty() == false) {
                    throw new ToolFailure(("%s is a launch group that starts %s in debug mode, which needs the debug "
                                           + "tier. The user can switch it on in Preferences > MCP Server.").formatted(name,
                                                                                                                       String.join(", ",
                                                                                                                                   debugMembers)));
                }
            }

            if (configuration.supportsMode(launchMode) == false) {
                throw new ToolFailure("%s cannot be started in %s mode.".formatted(name, launchMode));
            }

            for (String member : members) {
                ILaunchConfiguration memberConfiguration = configuration(member);
                String refusal = Attach.refusal(memberConfiguration);
                if (refusal != null) {
                    throw new ToolFailure(refusal);
                }

                IProject project = project(memberConfiguration);
                if (project != null) {
                    Freshness.ensure(List.of(project), this.environment.build(), Jobs.monitor(context, deadline));
                    Launches.requireNoErrors(memberConfiguration, this.environment.paths());
                }
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot prepare %s: %s".formatted(name, e.getStatus().getMessage()));
        }

        Object lock = RESTARTS.computeIfAbsent(name, _ -> new Object());
        if (arguments.bool("restart", false)) {
            synchronized (lock) {
                return start(name,
                             launchMode,
                             options,
                             configuration,
                             members,
                             stopAgentLaunches(configuration),
                             context,
                             deadline);
            }
        }
        return start(name, launchMode, options, configuration, members, List.of(), context, deadline);
    }

    private ToolResult start(String name,
                             String mode,
                             RunOptions options,
                             ILaunchConfiguration configuration,
                             Set<String> members,
                             List<String> stopped,
                             CallContext context,
                             Jobs.Deadline deadline) throws ToolFailure {
        Set<ILaunch> before = Set.of(DebugPlugin.getDefault().getLaunchManager().getLaunches());
        List<Runnable> announcements = new ArrayList<>();
        for (String member : members) {
            announcements.add(this.environment.launches().expectAgent(member, options));
        }

        Jobs.Outcome<ILaunch> outcome;
        try {
            outcome = Jobs.run("Launch " + name,
                               null,
                               context,
                               deadline,
                               monitor -> configuration.launch(mode, monitor, false),
                               late -> {
                                   this.environment.launches().markAgent(late);
                                   markGroupMembers(late, members, before);
                               });
        }
        catch (ToolFailure | RuntimeException e) {
            announcements.forEach(Runnable::run);
            throw e;
        }

        if (outcome instanceof Jobs.Outcome.StillRunning<ILaunch> == false) {
            // Whatever did not start by now never will; a user launch must not take its place
            announcements.forEach(Runnable::run);
        }

        ILaunch launch = Jobs.value(outcome);
        if (launch != null) {
            return started(name, mode, launch, stopped, markGroupMembers(launch, members, before));
        }

        if (outcome instanceof Jobs.Outcome.StillRunning<ILaunch>) {
            return ToolResult.error(("Eclipse is still starting %s. It counts as the agent's launch once it has "
                                     + "started; list_launches shows it.").formatted(name));
        }

        return ToolResult.error("Starting %s was stopped before it finished.".formatted(name));
    }

    /// Marks the launches a group started as the agent's: new launches of the group's configurations.
    private List<String> markGroupMembers(ILaunch group, Set<String> members, Set<ILaunch> before) {
        List<String> ids = new ArrayList<>();
        for (ILaunch launch : DebugPlugin.getDefault().getLaunchManager().getLaunches()) {
            ILaunchConfiguration configuration = launch.getLaunchConfiguration();
            if (launch != group
                && before.contains(launch) == false
                && configuration != null
                && members.contains(configuration.getName())) {
                ids.add(this.environment.launches().markAgent(launch).id());
            }
        }

        return ids;
    }

    private ToolResult started(String name, //
                               String mode,
                               ILaunch launch,
                               List<String> stopped,
                               List<String> members) {
        LaunchRegistry.Entry entry = this.environment.launches() //
                                                     .markAgent(launch);

        JsonObject json = new JsonObject();
        json.addProperty("launch", entry.id());
        json.addProperty("configuration", name);
        json.addProperty("mode", mode);

        StringBuilder text =
            new StringBuilder("Started %s as %s in %s mode. read_console with launch %s shows ".formatted(name,
                                                                                                          entry.id(),
                                                                                                          mode,
                                                                                                          entry.id())
                              + "its output.");
        if (ILaunchManager.DEBUG_MODE.equals(mode)) {
            text.append(" Breakpoints apply as passed; list_launches says when the launch is suspended.");
        }

        if (stopped.isEmpty() == false) {
            JsonArray ids = new JsonArray();
            stopped.forEach(ids::add);
            json.add("stopped", ids);
            text.append(" Stopped first: ").append(String.join(", ", stopped)).append('.');
        }

        if (members.isEmpty() == false) {
            JsonArray ids = new JsonArray();
            members.forEach(ids::add);
            json.add("members", ids);
            text.append(" The group started: ").append(String.join(", ", members)).append('.');
        }

        ILaunchConfiguration configuration = launch.getLaunchConfiguration();
        try {
            IProject project = configuration == null ? null : project(configuration);
            String unsaved = project == null ? null : UnsavedFiles.runNote(project, this.environment.paths());
            if (unsaved != null) {
                text.append(' ').append(unsaved).append('.');
            }
        }
        catch (CoreException _) {
            // Without the project, there is no note to add
        }

        return ToolResult.of(text.toString(), json);
    }

    private static ILaunchConfiguration configuration(String name) throws ToolFailure {
        try {
            for (ILaunchConfiguration configuration : DebugPlugin.getDefault().getLaunchManager()
                                                                 .getLaunchConfigurations()) {
                if (configuration.getName().equals(name)
                    && configuration.getAttribute(PRIVATE_ATTRIBUTE, false) == false) {
                    return configuration;
                }
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot read the launch configurations: " + e.getStatus().getMessage());
        }

        throw new ToolFailure("There is no launch configuration named %s. list_launch_configs lists them.".formatted(name));
    }

    private static @Nullable IProject project(ILaunchConfiguration configuration) throws CoreException {
        String name = configuration.getAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "");
        if (name.isEmpty()) {
            return null;
        }

        IProject project = ResourcesPlugin.getWorkspace() //
                                          .getRoot() //
                                          .getProject(name);
        if (project.isOpen() == false) {
            return null;
        }

        return project;
    }

    /// Stops the running launches of the configuration that the agent started, and returns their ids.
    private List<String> stopAgentLaunches(ILaunchConfiguration configuration) throws ToolFailure {
        List<String> stopped = new ArrayList<>();
        for (LaunchRegistry.Entry entry : this.environment.launches().entries()) {
            boolean same = configuration.getName().equals(entry.configurationName());
            if (same && entry.origin() == LaunchRegistry.Origin.AGENT && entry.launch().isTerminated() == false) {
                try {
                    ILaunch launch = entry.launch();
                    boolean ended = Attach.isAttached(launch) ? Attach.disconnect(launch) : Launches.terminate(launch);
                    if (ended == false) {
                        throw new ToolFailure("%s did not stop within %d seconds, so %s was not started again.".formatted(entry.id(),
                                                                                                                          Launches.TERMINATE_WAIT.toSeconds(),
                                                                                                                          configuration.getName()));
                    }
                }
                catch (DebugException e) {
                    throw new ToolFailure("Cannot stop %s: %s".formatted(entry.id(), e.getStatus().getMessage()));
                }

                stopped.add(entry.id());
            }
        }

        return stopped;
    }
}
