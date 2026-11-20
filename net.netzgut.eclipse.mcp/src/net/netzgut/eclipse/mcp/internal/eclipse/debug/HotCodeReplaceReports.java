package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IDebugEventSetListener;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaHotCodeReplaceListener;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;

/// Collects what Eclipse's hot code replace did in the agent's launches, until a debug tool reports it.
///
/// Eclipse replaces changed classes in a running debug launch after a build. It tells the listeners of the launch's
/// debug target, and only when the target has none, the global ones. The global ones include the dialog for a failed
/// replace. Every agent launch gets this listener, so it opens no dialog. The user's launches keep Eclipse's behavior.
@NullMarked
public final class HotCodeReplaceReports implements IDebugEventSetListener, IJavaHotCodeReplaceListener {

    /// What happened, as Eclipse reports it. Eclipse names no classes.
    public enum Kind {
        /// The changed classes were replaced.
        REPLACED,

        /// The JVM refused the change, such as an added field. The old classes keep running.
        FAILED,

        /// Frames run methods that were replaced; they finish with the old code.
        OBSOLETE
    }

    /// One report.
    ///
    /// @param message Eclipse's reason for a failure, absent otherwise
    public record Report(Kind kind, //
                         @Nullable String message) {
    }

    private final LaunchRegistry             launches;
    private final Map<ILaunch, List<Report>> pending = new WeakHashMap<>();

    public HotCodeReplaceReports(LaunchRegistry launches) {
        this.launches = launches;
    }

    public void start() {
        DebugPlugin.getDefault().addDebugEventListener(this);
    }

    public void stop() {
        DebugPlugin.getDefault().removeDebugEventListener(this);
    }

    /// The reports of a launch since the last call, oldest first. Taking them clears them.
    public synchronized List<Report> take(ILaunch launch) {
        List<Report> reports = this.pending.remove(launch);
        return reports == null ? List.of() //
                               : List.copyOf(reports);
    }

    /// Listens to the debug target of every agent launch, once it exists.
    @Override
    public void handleDebugEvents(DebugEvent @Nullable [] events) {
        if (events == null) {
            return;
        }

        for (DebugEvent event : events) {
            if (event != null
                && event.getKind() == DebugEvent.CREATE
                && event.getSource() instanceof IJavaDebugTarget target) {
                watch(target);
            }
        }
    }

    /// Listens to the target when it belongs to an agent launch.
    void watch(IJavaDebugTarget target) {
        ILaunch launch = target.getLaunch();
        LaunchRegistry.Entry entry = launch == null ? null //
                                                    : this.launches.entry(launch);
        if (entry == null || entry.origin() != LaunchRegistry.Origin.AGENT) {
            return;
        }

        target.addHotCodeReplaceListener(this);
    }

    @Override
    public void hotCodeReplaceSucceeded(@Nullable IJavaDebugTarget target) {
        add(target, new Report(Kind.REPLACED, null));
    }

    @Override
    public void hotCodeReplaceFailed(@Nullable IJavaDebugTarget target, //
                                     @Nullable DebugException exception) {
        String message = exception == null ? "The JVM cannot replace classes while it runs" //
                                           : exception.getStatus().getMessage();
        add(target, new Report(Kind.FAILED, message));
    }

    @Override
    public void obsoleteMethods(@Nullable IJavaDebugTarget target) {
        add(target, new Report(Kind.OBSOLETE, null));
    }

    private synchronized void add(@Nullable IDebugTarget target, //
                                  Report report) {
        ILaunch launch = target == null ? null : target.getLaunch();
        if (launch != null) {
            this.pending.computeIfAbsent(launch, _ -> new ArrayList<>()) //
                        .add(report);
        }
    }
}
