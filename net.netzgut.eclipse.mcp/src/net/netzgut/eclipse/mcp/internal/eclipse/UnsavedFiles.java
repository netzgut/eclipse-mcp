package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Files with unsaved changes in an editor.
///
/// Reads Eclipse's file buffers, which every text editor uses. That needs no UI thread, so a modal
/// dialog cannot block it.
@NullMarked
public final class UnsavedFiles {

    /// The host locations of every file whose buffer is dirty, sorted.
    public static List<String> hostPaths() {
        List<String> paths = new ArrayList<>();
        for (IFileBuffer buffer : FileBuffers.getTextFileBufferManager().getFileBuffers()) {
            if (buffer.isDirty()) {
                IPath location = buffer.getLocation();
                if (location != null) {
                    paths.add(hostPath(location));
                }
            }
        }
        paths.sort(null);
        return paths;
    }

    /// The note for a run of `project` when it has files with unsaved changes. Absent when it has
    /// none. The run uses the files on disk, so those changes are not part of it.
    public static @Nullable String runNote(IProject project, //
                                           PathContext paths) {
        IPath location = project.getLocation();
        if (location == null) {
            return null;
        }
        String folder = location.toString() + "/";
        List<String> unsaved = hostPaths().stream() //
                                          .filter(path -> path.startsWith(folder)) //
                                          .map(paths::output) //
                                          .toList();
        if (unsaved.isEmpty()) {
            return null;
        }

        return "Unsaved changes in %s are not part of this run: %s".formatted(project.getName(),
                                                                              String.join(", ", unsaved));
    }

    /// A buffer's location is a workspace path for a workspace file and a file system
    /// path otherwise.
    private static String hostPath(IPath location) {
        IResource resource = ResourcesPlugin.getWorkspace().getRoot().findMember(location);
        if (resource != null) {
            IPath fileLocation = resource.getLocation();
            if (fileLocation != null) {
                return fileLocation.toString();
            }
        }

        return location.toString();
    }

    private UnsavedFiles() {
        // Static functions only
    }
}
