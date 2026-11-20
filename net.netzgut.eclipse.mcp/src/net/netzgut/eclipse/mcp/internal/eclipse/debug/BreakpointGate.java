package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IMarkerDelta;
import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IBreakpointListener;
import org.eclipse.debug.core.IDebugEventSetListener;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.jdt.core.dom.Message;
import org.eclipse.jdt.debug.core.IJavaBreakpoint;
import org.eclipse.jdt.debug.core.IJavaBreakpointListener;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.IJavaThread;
import org.eclipse.jdt.debug.core.IJavaType;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;

/// Keeps agent breakpoints out of the user's launches and the user's breakpoints out of the agent's.
/// [BreakpointRules#allows] decides.
///
/// JDT asks this listener only when a class is prepared. A breakpoint added while its class is loaded already goes into
/// every target without a vote, and so do the breakpoints of a target that attached to a running JVM.
/// [#enforce(IBreakpoint)] and [#enforce(IJavaDebugTarget)] remove it from the targets the rules exclude: right after
/// the agent adds or reinstalls one, after every breakpoint added in Eclipse, and for every new target.
///
/// JDT installs a breakpoint unless a listener votes [#DONT_INSTALL] and none votes [#INSTALL]. This listener never
/// votes to install, so it only removes.
@NullMarked
public final class BreakpointGate implements IJavaBreakpointListener, IBreakpointListener, IDebugEventSetListener {

    private final LaunchRegistry   launches;
    private final AgentBreakpoints breakpoints;
    private final BooleanSupplier  userLaunchesAllowed;

    /// @param userLaunchesAllowed whether the agent may debug the user's launches, asked on every vote
    public BreakpointGate(LaunchRegistry launches, //
                          AgentBreakpoints breakpoints,
                          BooleanSupplier userLaunchesAllowed) {
        this.launches = launches;
        this.breakpoints = breakpoints;
        this.userLaunchesAllowed = userLaunchesAllowed;
    }

    @Override
    public int installingBreakpoint(@Nullable IJavaDebugTarget target,
                                    @Nullable IJavaBreakpoint breakpoint,
                                    @Nullable IJavaType type) {
        if (target == null || breakpoint == null) {
            return DONT_CARE;
        }

        return allows(target, breakpoint) ? DONT_CARE : DONT_INSTALL;
    }

    /// Whether the breakpoint may be installed in the target.
    public boolean allows(IJavaDebugTarget target, //
                          IBreakpoint breakpoint) {
        LaunchRegistry.Entry entry = this.launches.entry(target.getLaunch());
        LaunchRegistry.Origin origin = entry == null ? null : entry.origin();
        RunOptions options = entry == null ? RunOptions.DEFAULT : entry.options();

        String agentId = AgentBreakpoints.idOf(breakpoint);
        return BreakpointRules.allows(agentId,
                                      agentId == null ? null : this.breakpoints.scopeOf(agentId),
                                      entry == null ? null : entry.id(),
                                      origin,
                                      options,
                                      this.userLaunchesAllowed.getAsBoolean());
    }

    /// Removes the breakpoint from every running Java target the rules exclude.
    public void enforce(IBreakpoint breakpoint) {
        if (breakpoint instanceof IJavaBreakpoint == false) {
            return;
        }

        for (ILaunch launch : DebugPlugin.getDefault().getLaunchManager().getLaunches()) {
            for (IDebugTarget target : launch.getDebugTargets()) {
                if (target instanceof IJavaDebugTarget java
                    && java.isTerminated() == false
                    && allows(java, breakpoint) == false) {
                    java.breakpointRemoved(breakpoint, null);
                }
            }
        }
    }

    /// Removes every Java breakpoint the rules exclude from the target.
    public void enforce(IJavaDebugTarget target) {
        IBreakpoint[] all = DebugPlugin.getDefault() //
                                       .getBreakpointManager() //
                                       .getBreakpoints(JDIDebugModel.getPluginIdentifier());
        for (IBreakpoint breakpoint : all) {
            if (target.isTerminated() || allows(target, breakpoint)) {
                continue;
            }

            target.breakpointRemoved(breakpoint, null);
        }
    }

    /// A breakpoint added in Eclipse reaches the targets in the same notification, after this listener, so it is
    /// checked once that notification is over.
    @Override
    public void breakpointAdded(@Nullable IBreakpoint breakpoint) {
        if (breakpoint == null) {
            return;
        }

        DebugPlugin.getDefault().asyncExec(() -> enforce(breakpoint));
    }

    @Override
    public void breakpointRemoved(@Nullable IBreakpoint breakpoint, //
                                  @Nullable IMarkerDelta delta) {
        // Nothing to keep out
    }

    @Override
    public void breakpointChanged(@Nullable IBreakpoint breakpoint, //
                                  @Nullable IMarkerDelta delta) {
        // A change keeps the targets a breakpoint is installed in
    }

    /// Checks the breakpoints a new target installed, such as one that attached to a running JVM.
    @Override
    public void handleDebugEvents(DebugEvent @Nullable [] events) {
        if (events == null) {
            return;
        }

        for (DebugEvent event : events) {
            if (event != null
                && event.getKind() == DebugEvent.CREATE
                && event.getSource() instanceof IJavaDebugTarget target) {
                enforce(target);
            }
        }
    }

    @Override
    public void addingBreakpoint(@Nullable IJavaDebugTarget target, //
                                 @Nullable IJavaBreakpoint breakpoint) {
        // Only installation is decided here
    }

    @Override
    public void breakpointInstalled(@Nullable IJavaDebugTarget target, //
                                    @Nullable IJavaBreakpoint breakpoint) {
        // Only installation is decided here
    }

    /// Keeps a thread running at a breakpoint the rules exclude, for a hit before [#enforce] removed it. A breakpoint
    /// condition that holds outvotes this.
    @Override
    public int breakpointHit(@Nullable IJavaThread thread, //
                             @Nullable IJavaBreakpoint breakpoint) {
        if (thread == null || breakpoint == null || thread.getDebugTarget() instanceof IJavaDebugTarget == false) {
            return DONT_CARE;
        }

        return allows((IJavaDebugTarget) thread.getDebugTarget(), breakpoint) ? DONT_CARE : DONT_SUSPEND;
    }

    @Override
    public void breakpointRemoved(@Nullable IJavaDebugTarget target, //
                                  @Nullable IJavaBreakpoint breakpoint) {
        // Only installation is decided here
    }

    @Override
    public void breakpointHasRuntimeException(@Nullable IJavaLineBreakpoint breakpoint, //
                                              @Nullable DebugException exception) {
        // Only installation is decided here
    }

    @Override
    public void breakpointHasCompilationErrors(@Nullable IJavaLineBreakpoint breakpoint, //
                                               Message @Nullable [] errors) {
        // Only installation is decided here
    }
}
