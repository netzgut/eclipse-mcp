package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.Launches;

/// The debug support of the server: the agent's breakpoints, the gate that keeps them apart from the user's, the log of
/// the agent's logpoints, and the stops of suspended threads.
///
/// [#start] hooks it into Eclipse and [#stop] unhooks it. A debugger that was never started decides nothing, which suits
/// tools that do not debug.
@NullMarked
public final class Debugger {

    private final LaunchRegistry        launches;
    private final AgentBreakpoints      breakpoints;
    private final BooleanSupplier       userLaunchesAllowed;
    private final BreakpointGate        gate;
    private final Stops                 stops       = new Stops();
    private final ChangeMarks           marks       = new ChangeMarks();
    private final Evaluations           evaluations = new Evaluations(this.stops);
    private final HotCodeReplaceReports hotCodeReplace;
    private final Logpoints             logpoints;

    /// The stops the agent caused by a step or a suspend, by id. Guarded by itself.
    private final Set<String> held = ConcurrentHashMap.newKeySet();

    /// @param userLaunchesAllowed whether the agent may debug the user's launches, asked when needed
    public Debugger(LaunchRegistry launches, //
                    AgentBreakpoints breakpoints,
                    BooleanSupplier userLaunchesAllowed) {
        this.launches = launches;
        this.breakpoints = breakpoints;
        this.userLaunchesAllowed = userLaunchesAllowed;
        this.gate = new BreakpointGate(launches, breakpoints, userLaunchesAllowed);
        breakpoints.enforceWith(this.gate::enforce);
        this.hotCodeReplace = new HotCodeReplaceReports(launches);
        this.logpoints = new Logpoints(launches, this.gate::allows);
    }

    /// A debugger that is not started and refuses the user's launches. For an environment whose tools do not debug.
    public static Debugger idle(LaunchRegistry launches) {
        return new Debugger(launches, //
                            AgentBreakpoints.forWorkspace(),
                            () -> false);
    }

    public void start() {
        this.breakpoints.start();

        JDIDebugModel.addJavaBreakpointListener(this.gate);
        JDIDebugModel.addJavaBreakpointListener(this.logpoints);
        DebugPlugin.getDefault().getBreakpointManager().addBreakpointListener(this.gate);
        DebugPlugin.getDefault().addDebugEventListener(this.gate);

        this.stops.start();
        this.hotCodeReplace.start();
    }

    public void stop() {
        this.hotCodeReplace.stop();
        this.stops.stop();

        DebugPlugin.getDefault().removeDebugEventListener(this.gate);
        DebugPlugin.getDefault().getBreakpointManager().removeBreakpointListener(this.gate);
        JDIDebugModel.removeJavaBreakpointListener(this.logpoints);
        JDIDebugModel.removeJavaBreakpointListener(this.gate);

        this.breakpoints.stop();
    }

    public ChangeMarks changeMarks() {
        return this.marks;
    }

    public HotCodeReplaceReports hotCodeReplace() {
        return this.hotCodeReplace;
    }

    public LogpointLog logpoints() {
        return this.logpoints.log();
    }

    public Evaluations evaluations() {
        return this.evaluations;
    }

    public Stops stops() {
        return this.stops;
    }

    public LaunchRegistry launches() {
        return this.launches;
    }

    public AgentBreakpoints breakpoints() {
        return this.breakpoints;
    }

    /// Whether the agent may debug the launch.
    public boolean mayDebug(LaunchRegistry.Entry entry) {
        return BreakpointRules.mayDebug(entry.origin(), this.userLaunchesAllowed.getAsBoolean());
    }

    /// Installs or removes the agent breakpoints in the user's running launches after the setting for them changed.
    public void userLaunchesSettingChanged() {
        List<ILaunch> userLaunches = new ArrayList<>();
        for (LaunchRegistry.Entry entry : this.launches.entries()) {
            if (entry.origin() != LaunchRegistry.Origin.USER || entry.launch().isTerminated()) {
                continue;
            }

            userLaunches.add(entry.launch());
        }

        List<IBreakpoint> agent = new ArrayList<>(this.breakpoints.all().values());
        this.breakpoints.reinstall(agent, userLaunches);
    }

    /// Notes stops the agent caused by a step or a suspend, so a server stop resumes them in the user's launches.
    public void hold(Collection<Stops.Stop> stops) {
        stops.forEach(stop -> this.held.add(stop.id()));
    }

    /// What the agent left behind when the server stopped.
    ///
    /// @param releaseResults lets the JVMs collect the evaluation results
    /// @param breakpoints the ids of the agent breakpoints
    /// @param attached the agent's launches attached to a running JVM
    /// @param stopped the agent's other launches that are stopped
    /// @param held the stops in the user's launches that the agent holds: at an agent breakpoint, after a step of the
    ///            agent, or suspended by the agent
    public record Leftovers(Runnable releaseResults,
                            List<String> breakpoints,
                            List<ILaunch> attached,
                            List<ILaunch> stopped,
                            List<Stops.Stop> held) {
    }

    /// Notes what the agent leaves behind when the server stops. Only what is noted here is ended by [#cleanUp], so a
    /// server that starts again meanwhile keeps what its agent does. The evaluation results are forgotten at once.
    public Leftovers leftovers() {
        Runnable releaseResults = this.evaluations.takeAll();
        List<String> ids = List.copyOf(this.breakpoints.all().keySet());
        List<ILaunch> attached = new ArrayList<>();
        List<ILaunch> stopped = new ArrayList<>();
        List<Stops.Stop> held = new ArrayList<>();

        for (LaunchRegistry.Entry entry : this.launches.entries()) {
            ILaunch launch = entry.launch();
            if (launch.isTerminated()) {
                continue;
            }

            if (entry.origin() != LaunchRegistry.Origin.AGENT) {
                for (Stops.Stop stop : this.stops.of(launch)) {
                    if (stop.reason().breakpoint() != null || this.held.contains(stop.id())) {
                        held.add(stop);
                    }
                }
            }
            else if (Attach.isAttached(launch)) {
                attached.add(launch);
            }
            else if (this.stops.of(launch).isEmpty() == false) {
                stopped.add(launch);
            }
        }

        this.held.clear();

        return new Leftovers(releaseResults, //
                             ids,
                             List.copyOf(attached),
                             List.copyOf(stopped),
                             List.copyOf(held));
    }

    /// Ends what [#leftovers] noted. It releases the evaluation results, removes the agent breakpoints, disconnects the
    /// attached launches and terminates the stopped ones. The agent's running launches keep running. In the user's
    /// launches it resumes the held stops that are still open.
    ///
    /// @param errorLog receives what could not be removed, disconnected or terminated
    public void cleanUp(Leftovers leftovers, //
                        Consumer<Throwable> errorLog) {
        leftovers.releaseResults().run();

        for (String id : leftovers.breakpoints()) {
            try {
                this.breakpoints.remove(id);
            }
            catch (CoreException e) {
                errorLog.accept(e);
            }
        }

        for (ILaunch launch : leftovers.attached()) {
            try {
                Attach.disconnect(launch);
            }
            catch (CoreException e) {
                errorLog.accept(e);
            }
        }

        for (ILaunch launch : leftovers.stopped()) {
            try {
                if (launch.isTerminated() == false) {
                    Launches.terminate(launch);
                }
            }
            catch (CoreException e) {
                errorLog.accept(e);
            }
        }

        for (Stops.Stop stop : leftovers.held()) {
            if (this.stops.of(stop.launch()).contains(stop)) {
                try {
                    stop.thread().resume();
                }
                catch (DebugException e) {
                    errorLog.accept(e);
                }
            }
        }
    }

    /// Notes what the agent leaves behind and ends it at once.
    ///
    /// @param errorLog receives what could not be removed, disconnected or terminated
    public void serverStopped(Consumer<Throwable> errorLog) {
        cleanUp(leftovers(), errorLog);
    }
}
