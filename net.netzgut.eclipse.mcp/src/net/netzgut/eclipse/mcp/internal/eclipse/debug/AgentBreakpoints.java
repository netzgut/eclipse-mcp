package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IMarkerDelta;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IBreakpointListener;
import org.eclipse.debug.core.IBreakpointManager;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.jdt.debug.core.IJavaBreakpoint;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The breakpoints the agent set, with ids such as `B1`.
///
/// An agent breakpoint is a normal Eclipse breakpoint whose marker carries [#ATTRIBUTE_ID]. It is not saved with the
/// workspace. It shows in the Breakpoints view, where the user can delete it; [#wasDeleted] then says so. Ids are not
/// reused while Eclipse runs.
@NullMarked
public final class AgentBreakpoints implements IBreakpointListener {

    /// The marker attribute that holds the id of an agent breakpoint.
    public static final String ATTRIBUTE_ID = "net.netzgut.eclipse.mcp.agentBreakpoint";

    /// The marker attribute that holds the expression of a logpoint, an agent breakpoint that logs instead of stopping.
    public static final String ATTRIBUTE_LOG = "net.netzgut.eclipse.mcp.log";

    /// Creates a breakpoint without registering it, with the given marker attributes.
    @FunctionalInterface
    public interface Factory<T extends IJavaBreakpoint> {

        T create(Map<String, Object> attributes) throws CoreException;
    }

    /// Changes a breakpoint before it is registered, such as its condition.
    @FunctionalInterface
    public interface Setup<T extends IJavaBreakpoint> {

        void apply(T breakpoint) throws CoreException;
    }

    private final IBreakpointManager           manager;
    private final AtomicInteger                counter     = new AtomicInteger();
    private final Map<String, IJavaBreakpoint> breakpoints = new LinkedHashMap<>();
    private final Set<String>                  deleted     = new HashSet<>();
    private final Map<String, Set<String>>     scopes      = new HashMap<>();
    private volatile Consumer<IBreakpoint>     enforcer    = _ -> {
                                                           };

    public AgentBreakpoints(IBreakpointManager manager) {
        this.manager = manager;
    }

    public static AgentBreakpoints forWorkspace() {
        return new AgentBreakpoints(DebugPlugin.getDefault().getBreakpointManager());
    }

    /// Sets what removes a breakpoint from the targets that must not have it, called after each breakpoint is added
    /// or reinstalled.
    public void enforceWith(Consumer<IBreakpoint> check) {
        this.enforcer = check;
    }

    public void start() {
        this.manager.addBreakpointListener(this);
    }

    public void stop() {
        this.manager.removeBreakpointListener(this);
    }

    /// Creates an agent breakpoint, sets it up and registers it. Registering installs it in every running debug target,
    /// so the setup and the scope are complete before any target sees it.
    ///
    /// @param scope the ids of the only launches the breakpoint applies to, such as `L4`; absent for a breakpoint that
    ///            applies by the launches' own lists
    /// @return the id of the new breakpoint
    public <T extends IJavaBreakpoint> String create(Factory<T> factory, //
                                                     Setup<T> setup,
                                                     @Nullable Set<String> scope) throws CoreException {
        String id = "B" + this.counter.incrementAndGet();
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(ATTRIBUTE_ID, id);
        attributes.put(IBreakpoint.PERSISTED, Boolean.FALSE);

        T breakpoint = factory.create(attributes);
        setup.apply(breakpoint);

        synchronized (this) {
            this.breakpoints.put(id, breakpoint);
            if (scope != null) {
                this.scopes.put(id, Set.copyOf(scope));
            }
        }

        this.manager.addBreakpoint(breakpoint);
        this.enforcer.accept(breakpoint);
        return id;
    }

    /// The id of an agent breakpoint, absent for any other breakpoint.
    public static @Nullable String idOf(IBreakpoint breakpoint) {
        IMarker marker = breakpoint.getMarker();
        if (marker == null || marker.exists() == false) {
            return null;
        }

        return marker.getAttribute(ATTRIBUTE_ID, null);
    }

    /// The expression a logpoint logs, absent for a breakpoint that stops.
    public static @Nullable String logOf(IBreakpoint breakpoint) {
        IMarker marker = breakpoint.getMarker();
        if (marker == null || marker.exists() == false) {
            return null;
        }

        return marker.getAttribute(ATTRIBUTE_LOG, null);
    }

    /// The agent breakpoint with that id. Absent when it was removed or never existed.
    public synchronized @Nullable IJavaBreakpoint find(String id) {
        return this.breakpoints.get(id);
    }

    /// The ids of the only launches an agent breakpoint applies to, absent when it applies by the launches' own lists.
    public synchronized @Nullable Set<String> scopeOf(String id) {
        return this.scopes.get(id);
    }

    /// Whether the user deleted that agent breakpoint in Eclipse.
    public synchronized boolean wasDeleted(String id) {
        return this.deleted.contains(id);
    }

    /// The agent breakpoints by id, oldest first.
    public synchronized Map<String, IJavaBreakpoint> all() {
        return new LinkedHashMap<>(this.breakpoints);
    }

    /// Removes an agent breakpoint from Eclipse.
    ///
    /// @return false when there is no agent breakpoint with that id
    public boolean remove(String id) throws CoreException {
        IJavaBreakpoint breakpoint;
        synchronized (this) {
            breakpoint = this.breakpoints.remove(id);
            this.scopes.remove(id);
        }

        if (breakpoint == null) {
            return false;
        }

        breakpoint.delete();
        return true;
    }

    /// Makes every running debug target of the launches decide again whether to install the breakpoints. A target keeps
    /// a breakpoint it once refused, so it is removed from the target and added again. Adding installs it without a
    /// vote, so the enforcer then removes it where the rules exclude it.
    public void reinstall(List<IBreakpoint> breakpoints, //
                          List<ILaunch> launches) {
        for (ILaunch launch : launches) {
            for (IDebugTarget target : launch.getDebugTargets()) {
                if (target instanceof IJavaDebugTarget && target.isTerminated() == false) {
                    for (IBreakpoint breakpoint : breakpoints) {
                        target.breakpointRemoved(breakpoint, null);
                        target.breakpointAdded(breakpoint);
                    }
                }
            }
        }

        breakpoints.forEach(this.enforcer);
    }

    @Override
    public void breakpointAdded(@Nullable IBreakpoint breakpoint) {
        // Created through this class, which records it
    }

    @Override
    public synchronized void breakpointRemoved(@Nullable IBreakpoint breakpoint, //
                                               @Nullable IMarkerDelta delta) {
        // The marker is gone by now, so the breakpoint is found by identity
        for (var entry : this.breakpoints.entrySet()) {
            if (entry.getValue() == breakpoint) {
                this.breakpoints.remove(entry.getKey());
                this.deleted.add(entry.getKey());
                return;
            }
        }
    }

    @Override
    public void breakpointChanged(@Nullable IBreakpoint breakpoint, //
                                  @Nullable IMarkerDelta delta) {
        // Enabled state and condition are read from the breakpoint when needed
    }
}
