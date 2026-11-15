package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.CallTimings;

/// Records every workspace change while it is open, derived files and markers included, for the
/// call's timings.
///
/// Each entry names the phase it happened in, the path and the kind, such as `build /p/bin/A.class
/// added`. A change can arrive on the thread of a build job, so the entries are collected here and
/// handed to [CallTimings] on the call's thread by [#close].
@NullMarked
final class ChangeLog implements IResourceChangeListener, AutoCloseable {

    private final IWorkspace   workspace;
    private final List<String> entries = new ArrayList<>();
    private int                count;
    private volatile String    phase   = "refresh";

    private ChangeLog(IWorkspace workspace) {
        this.workspace = workspace;
    }

    /// Starts recording, in the phase `refresh`.
    static ChangeLog record(IWorkspace workspace) {
        ChangeLog log = new ChangeLog(workspace);
        workspace.addResourceChangeListener(log, IResourceChangeEvent.POST_CHANGE);
        return log;
    }

    /// Names the phase of the changes that follow, such as `build`.
    void phase(String name) {
        this.phase = name;
    }

    @Override
    public void resourceChanged(@Nullable IResourceChangeEvent event) {
        if (event == null) {
            return;
        }

        IResourceDelta delta = event.getDelta();
        if (delta == null) {
            return;
        }

        String current = this.phase;
        try {
            delta.accept(child -> {
                if (child != null) {
                    visit(current, child);
                }
                return true;
            });
        }
        catch (CoreException _) {
            // The visitor throws nothing
        }
    }

    private synchronized void visit(String current, //
                                    IResourceDelta delta) {
        String kind = kind(delta);
        if (kind == null) {
            return;
        }

        this.count++;

        if (this.entries.size() < CallTimings.MAX_CHANGES) {
            this.entries.add(current + " " + delta.getFullPath() + " " + kind);
        }
    }

    /// The entries so far, for tests.
    synchronized List<String> entries() {
        return List.copyOf(this.entries);
    }

    /// The kind of a change, or absent for a parent that only holds changed children.
    static @Nullable String kind(IResourceDelta delta) {
        int flags = delta.getFlags();
        return switch (delta.getKind()) {
            case IResourceDelta.ADDED -> "added";
            case IResourceDelta.REMOVED -> "removed";
            case IResourceDelta.CHANGED -> {
                if ((flags & (IResourceDelta.CONTENT | IResourceDelta.REPLACED)) != 0) {
                    yield "content";
                }
                if ((flags & IResourceDelta.MARKERS) != 0) {
                    yield "markers";
                }
                if (flags != 0) {
                    yield "flags 0x" + Integer.toHexString(flags);
                }
                yield null;
            }
            default -> "kind " + delta.getKind();
        };
    }

    /// Stops recording and hands the entries to the call's timings.
    @Override
    public void close() {
        this.workspace.removeResourceChangeListener(this);
        synchronized (this) {
            CallTimings.changed(List.copyOf(this.entries), this.count);
        }
    }
}
