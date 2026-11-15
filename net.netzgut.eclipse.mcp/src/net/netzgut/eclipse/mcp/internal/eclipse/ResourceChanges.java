package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Records the files the workspace reports as changed, added, removed or moved, while it is open.
///
/// Derived files, such as compiler output, are left out. A workspace operation reports its changes
/// when it ends, in the thread that ran it. So an operation that ends before [#close] is recorded
/// in full.
@NullMarked
final class ResourceChanges implements IResourceChangeListener, AutoCloseable {

    private final IWorkspace        workspace;
    private final Set<IFile>        touched = new LinkedHashSet<>();
    private final Map<IFile, IFile> moves   = new LinkedHashMap<>();
    private final Set<IFile>        added   = new LinkedHashSet<>();

    private ResourceChanges(IWorkspace workspace) {
        this.workspace = workspace;
    }

    /// Starts recording.
    static ResourceChanges record() {
        ResourceChanges changes = new ResourceChanges(ResourcesPlugin.getWorkspace());
        changes.workspace.addResourceChangeListener(changes, IResourceChangeEvent.POST_CHANGE);
        return changes;
    }

    /// Every file that was changed, added, removed or moved, by its old path, in the
    /// order reported.
    synchronized Set<IFile> touched() {
        return new LinkedHashSet<>(this.touched);
    }

    /// The files that did not exist before, without the targets of moves.
    synchronized Set<IFile> added() {
        return new LinkedHashSet<>(this.added);
    }

    /// The moved files, from their old to their new file.
    synchronized Map<IFile, IFile> moves() {
        return new LinkedHashMap<>(this.moves);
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

        try {
            delta.accept(this::visit);
        }
        catch (CoreException _) {
            // The visitor throws nothing
        }
    }

    private synchronized boolean visit(@Nullable IResourceDelta current) {
        if (current == null) {
            return true;
        }

        if (current.getResource() instanceof IFile file && file.isDerived() == false) {
            int kind = current.getKind();
            boolean content = (current.getFlags() & (IResourceDelta.CONTENT | IResourceDelta.REPLACED)) != 0;
            if (kind == IResourceDelta.ADDED && (current.getFlags() & IResourceDelta.MOVED_FROM) != 0) {
                return true;
            }

            if (kind == IResourceDelta.REMOVED && (current.getFlags() & IResourceDelta.MOVED_TO) != 0) {
                IPath target = current.getMovedToPath();
                if (target != null) {
                    this.moves.put(file, this.workspace.getRoot().getFile(target));
                }
            }

            if (kind == IResourceDelta.ADDED) {
                this.added.add(file);
            }

            if (kind != IResourceDelta.CHANGED || content) {
                this.touched.add(file);
            }
        }

        return true;
    }

    @Override
    public void close() {
        this.workspace.removeResourceChangeListener(this);
    }
}
