package net.netzgut.eclipse.mcp.internal;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;

import net.netzgut.eclipse.mcp.internal.activity.ActivityLog;
import net.netzgut.eclipse.mcp.internal.approval.ApprovalAdmission;
import net.netzgut.eclipse.mcp.internal.approval.ClientApprovals;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.UnsavedFiles;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.AgentBreakpoints;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;
import net.netzgut.eclipse.mcp.internal.settings.SecureTokenSource;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.SettingsStore;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.settings.TokenSource;
import net.netzgut.eclipse.mcp.internal.settings.TierWatch;
import net.netzgut.eclipse.mcp.internal.tools.TierResources;
import net.netzgut.eclipse.mcp.internal.tools.TierTool;
import net.netzgut.eclipse.mcp.internal.tools.ToolRegistry;
import net.netzgut.eclipse.mcp.internal.tools.WithUnsavedFiles;
import net.netzgut.eclipse.mcp.internal.tools.debug.EvaluateTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.GetStackTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.GetThreadsTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.GetVariablesTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.ListBreakpointsTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.ReadLogpointsTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.RemoveBreakpointTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.ResumeTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.SetBreakpointTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.SetVariableTool;
import net.netzgut.eclipse.mcp.internal.tools.debug.SuspendTool;
import net.netzgut.eclipse.mcp.internal.tools.edit.OpenInEditorTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.BuildTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.GetTestResultsTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.LaunchTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.RunTestsTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.SyncGradleTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.SyncMavenTool;
import net.netzgut.eclipse.mcp.internal.tools.execute.TerminateTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.ApplyQuickFixTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.ApplySourceActionTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.ChangeSignatureTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.CleanUpTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.CreateTypeTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.ExtractCodeTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.FindImplementationsTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.FindReferencesTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.FindTypesTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.FormatCodeTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.GetCallHierarchyTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.GetDefinitionTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.GetJavadocTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.GetSourceTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.GetOutlineTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.GetQuickFixesTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.GetTypeHierarchyTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.InlineSymbolTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.MoveSymbolTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.OrganizeImportsTool;
import net.netzgut.eclipse.mcp.internal.tools.jdt.RenameSymbolTool;
import net.netzgut.eclipse.mcp.internal.tools.read.EclipseResources;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;
import net.netzgut.eclipse.mcp.internal.tools.read.GetClasspathTool;
import net.netzgut.eclipse.mcp.internal.tools.read.GetEditorContextTool;
import net.netzgut.eclipse.mcp.internal.tools.read.GetProblemsTool;
import net.netzgut.eclipse.mcp.internal.tools.read.GetProjectSettingsTool;
import net.netzgut.eclipse.mcp.internal.tools.read.GetServerInfoTool;
import net.netzgut.eclipse.mcp.internal.tools.read.ListLaunchConfigsTool;
import net.netzgut.eclipse.mcp.internal.tools.read.ListLaunchesTool;
import net.netzgut.eclipse.mcp.internal.tools.read.ListProjectsTool;
import net.netzgut.eclipse.mcp.internal.tools.read.ReadConsoleTool;
import net.netzgut.eclipse.mcp.internal.tools.read.ReadErrorLogTool;
import net.netzgut.eclipse.mcp.internal.tools.read.RefreshTool;
import net.netzgut.eclipse.mcp.internal.ui.DialogPrompt;

/// Bundle lifecycle. Holds the workspace's [ServerController] and [SettingsStore], and stops the server on shutdown.
///
/// The server itself is started by the startup hook, after the workbench is up.
@NullMarked
public class Activator implements BundleActivator {

    public static final String PLUGIN_ID = "net.netzgut.eclipse.mcp";

    private static final String SERVER_NAME  = "eclipse-mcp";
    private static final String INSTRUCTIONS =
        """
        Tools of the Eclipse IDE for the user's workspace. Paths are absolute paths as the client sees them; \
        workspace paths such as /project/src/A.java work as well.""";

    private static volatile @Nullable Activator instance;

    private @Nullable ServerController              controller;
    private @Nullable SettingsStore                 settingsStore;
    private @Nullable LaunchRegistry                launchRegistry;
    private @Nullable Debugger                      debugger;
    private final ActivityLog                       activityLog = new ActivityLog();
    private final ClientApprovals                   approvals   = new ClientApprovals(DialogPrompt.forWorkbench());
    private final Consumer<ServerController.Status> cleanup     = this::cleanUpAfterStop;
    private String                                  version     = "0.0.0";

    /// The parameters of framework callbacks are `@Nullable`: the unannotated OSGi API promises nothing.
    @Override
    public void start(@Nullable BundleContext context) {
        if (context == null) {
            throw new IllegalStateException("OSGi passes a bundle context");
        }

        this.version = context.getBundle().getVersion().toString();

        instance = this;
    }

    @Override
    public void stop(@Nullable BundleContext context) {
        ServerController running = this.controller;
        if (running != null) {
            // Eclipse ends every launch on exit, and the agent breakpoints are not saved
            running.removeListener(this.cleanup);
            running.stop();
        }

        Debugger debugging = this.debugger;
        if (debugging != null) {
            debugging.stop();
        }

        LaunchRegistry launches = this.launchRegistry;
        if (launches != null) {
            launches.stop();
        }

        instance = null;
    }

    /// The server controller of this workspace.
    public static ServerController controller() {
        return active().controllerInstance();
    }

    /// The settings of this workspace.
    public static SettingsStore settings() {
        return active().settingsInstance();
    }

    /// The clients approved or denied since Eclipse started.
    public static ClientApprovals approvals() {
        return active().approvals;
    }

    /// The recent tool calls and clients of this workspace's server.
    public static ActivityLog activity() {
        return active().activityLog;
    }

    /// Logs an unexpected exception to the Eclipse error log.
    public static void logError(String message, //
                                Throwable error) {
        ILog.of(Activator.class) //
            .error(message, error);
    }

    private static Activator active() {
        Activator active = instance;
        if (active == null) {
            throw new IllegalStateException(PLUGIN_ID + " is not active");
        }

        return active;
    }

    private synchronized ServerController controllerInstance() {
        ServerController existing = this.controller;
        if (existing != null) {
            return existing;
        }

        String workspacePath = workspaceFolder().getAbsolutePath();
        SecureTokenSource tokens = new SecureTokenSource(SecurePreferencesFactory.getDefault(), workspacePath, true);
        Path home = Path.of(System.getProperty("user.home"));
        ServerController created = new ServerController(tokens,
                                                        home,
                                                        workspacePath,
                                                        this::server,
                                                        error -> logError("MCP server error", error),
                                                        this.approvals::clear);
        created.addListener(this.cleanup);
        this.controller = created;

        return created;
    }

    private synchronized SettingsStore settingsInstance() {
        SettingsStore existing = this.settingsStore;
        if (existing != null) {
            return existing;
        }

        SettingsStore created =
            new SettingsStore(InstanceScope.INSTANCE.getNode(PLUGIN_ID), workspaceFolder().getName());
        this.settingsStore = created;

        return created;
    }

    /// The MCP server with every tool. The tool list follows the enabled tiers on every request.
    private McpServer server(Settings settings) {
        Environment environment = new Environment(() -> settingsInstance().load(), //
                                                  launchRegistryInstance(),
                                                  debuggerInstance(),
                                                  this.version);

        GetEditorContextTool editorContext = new GetEditorContextTool(environment);
        GetProblemsTool problems = new GetProblemsTool(environment);

        List<TierTool> tools = List.of(new GetServerInfoTool(environment),
                                       new ListProjectsTool(environment),
                                       new GetClasspathTool(environment),
                                       new GetProjectSettingsTool(environment),
                                       new RefreshTool(environment),
                                       problems,
                                       editorContext,
                                       new FindTypesTool(environment),
                                       new FindReferencesTool(environment),
                                       new FindImplementationsTool(environment),
                                       new GetDefinitionTool(environment),
                                       new GetTypeHierarchyTool(environment),
                                       new GetCallHierarchyTool(environment),
                                       new GetOutlineTool(environment),
                                       new GetJavadocTool(environment),
                                       new GetSourceTool(environment),
                                       new GetQuickFixesTool(environment),
                                       new ListLaunchConfigsTool(environment),
                                       new ListLaunchesTool(environment),
                                       new ReadConsoleTool(environment),
                                       new ReadErrorLogTool(environment, Activator::logFile, this::currentToken),
                                       new BuildTool(environment));

        List<TierTool> all = new ArrayList<>(tools);

        if (SyncGradleTool.isAvailable()) {
            all.add(new SyncGradleTool(environment));
        }

        if (SyncMavenTool.isAvailable()) {
            all.add(new SyncMavenTool(environment));
        }

        all.add(new LaunchTool(environment));
        all.add(new TerminateTool(environment));
        all.add(new RunTestsTool(environment));
        all.add(new GetTestResultsTool(environment));
        all.add(new RenameSymbolTool(environment));
        all.add(new MoveSymbolTool(environment));
        all.add(new InlineSymbolTool(environment));
        all.add(new ChangeSignatureTool(environment));
        all.add(new ExtractCodeTool(environment));
        all.add(new CreateTypeTool(environment));
        all.add(new ApplySourceActionTool(environment));
        all.add(new CleanUpTool(environment));
        all.add(new OrganizeImportsTool(environment));
        all.add(new FormatCodeTool(environment));
        all.add(new ApplyQuickFixTool(environment));
        all.add(new OpenInEditorTool(environment));
        all.add(new SetBreakpointTool(environment));
        all.add(new RemoveBreakpointTool(environment));
        all.add(new ListBreakpointsTool(environment));
        all.add(new ReadLogpointsTool(environment));
        all.add(new GetStackTool(environment));
        all.add(new SuspendTool(environment));
        all.add(new GetThreadsTool(environment));
        all.add(new GetVariablesTool(environment));
        all.add(new ResumeTool(environment));
        all.add(new EvaluateTool(environment));
        all.add(new SetVariableTool(environment));

        Supplier<List<String>> unsaved = () -> {
            PathContext paths = environment.paths();
            return UnsavedFiles.hostPaths() //
                               .stream() //
                               .map(paths::output) //
                               .toList();
        };

        List<TierTool> listed = all.stream() //
                                   .map(tool -> (TierTool) new WithUnsavedFiles(tool, unsaved)) //
                                   .toList();

        Supplier<Set<Tier>> tiers = () -> settingsInstance().load().tiers();

        ToolRegistry registry = new ToolRegistry(listed, tiers);
        TierResources resources = new TierResources(new EclipseResources(editorContext, problems), Tier.READ, tiers);

        return new McpServer(new Implementation(SERVER_NAME, this.version),
                             INSTRUCTIONS,
                             registry,
                             resources,
                             this.activityLog,
                             error -> logError("MCP tool failed", error),
                             new ApprovalAdmission(this.approvals,
                                                   () -> settingsInstance().load().askBeforeNewClients()));
    }

    /// The location of the Eclipse log file, absent when Eclipse has none.
    private static @Nullable Path logFile() {
        IPath location = Platform.getLogFileLocation();
        return location == null ? null : location.toPath();
    }

    /// The server's token, absent when secure storage cannot be read.
    private @Nullable String currentToken() {
        try {
            return controllerInstance().token();
        }
        catch (TokenSource.TokenException _) {
            return null;
        }
    }

    private synchronized LaunchRegistry launchRegistryInstance() {
        LaunchRegistry existing = this.launchRegistry;
        if (existing != null) {
            return existing;
        }

        LaunchRegistry created = LaunchRegistry.start(DebugPlugin.getDefault().getLaunchManager());
        this.launchRegistry = created;
        return created;
    }

    /// The debug support, started with the registry it depends on. A change of the setting for the user's launches
    /// installs or removes the agent breakpoints in them at once.
    private synchronized Debugger debuggerInstance() {
        Debugger existing = this.debugger;
        if (existing != null) {
            return existing;
        }

        SettingsStore store = settingsInstance();
        Debugger created = new Debugger(launchRegistryInstance(),
                                        AgentBreakpoints.forWorkspace(),
                                        () -> store.load().agentMayDebugUserLaunches());
        created.start();
        store.onUserLaunchDebuggingChanged(created::userLaunchesSettingChanged);
        // Switched off, the tier refuses the tools that would undo what the agent left, so it is ended here
        TierWatch debugTier = new TierWatch(Tier.DEBUG,
                                            () -> store.load().tiers(),
                                            () -> cleanUp(created, "the debug tier was switched off"));
        store.onTiersChanged(debugTier::changed);
        this.debugger = created;
        return created;
    }

    /// Ends what the agent left behind once the server no longer serves, in a job: terminating a launch can take
    /// seconds, and the user may have stopped the server from the UI thread.
    private void cleanUpAfterStop(ServerController.Status status) {
        Debugger debugging;
        synchronized (this) {
            debugging = this.debugger;
        }

        if (debugging == null || status instanceof ServerController.Status.Running) {
            return;
        }

        cleanUp(debugging, "the MCP server stopped");
    }

    /// Ends what the agent left behind in the debugger, in a job.
    ///
    /// @param why what made it necessary, such as "the MCP server stopped"
    private static void cleanUp(Debugger debugging, //
                                String why) {
        // Noted now, so a server that starts again before the job runs keeps what its agent does
        Debugger.Leftovers leftovers = debugging.leftovers();
        Job job = Job.create("Clean up after " + why, _ -> {
            debugging.cleanUp(leftovers, error -> logError("Cannot clean up after " + why, error));
            return Status.OK_STATUS;
        });
        job.setSystem(true);
        job.schedule();
    }

    private static File workspaceFolder() {
        return ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile();
    }
}
