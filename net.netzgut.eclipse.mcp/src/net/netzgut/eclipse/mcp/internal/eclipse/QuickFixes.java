package net.netzgut.eclipse.mcp.internal.eclipse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFileState;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IMarkerResolution;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.ide.ResourceUtil;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// Problem markers by id and the quick fixes Eclipse offers for them.
///
/// The fixes come from the marker resolution generators of the installed plugins, such as JDT's.
/// They are computed on the UI thread, where those generators expect to run.
@NullMarked
public final class QuickFixes {

    /// How long a call waits for the UI thread to compute the fixes.
    public static final Duration WAIT = Duration.ofSeconds(30);

    private QuickFixes() {
        // Static functions only
    }

    /// The problem marker with this id, absent when there is none.
    public static @Nullable IMarker marker(long id) throws CoreException {
        IResource root = ResourcesPlugin.getWorkspace().getRoot();
        for (IMarker marker : root.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE)) {
            if (marker.getId() == id) {
                return marker;
            }
        }
        return null;
    }

    /// What applying a fix did.
    ///
    /// @param before the contents before the fix of each file it changed, empty for a new file
    /// @param moved the files the fix moved, from their old to their new file
    /// @param notes files that could not be saved, or whose contents before are unknown
    public record Applied(Map<IFile, String> before, //
                          Map<IFile, IFile> moved,
                          List<String> notes) {
    }

    /// Applies fix `index`, counted from 1, on the UI thread, and saves every file it left unsaved.
    ///
    /// The checks run on the UI thread directly before the fix, so no typing comes in between. A fix
    /// may change files Eclipse cannot name beforehand, so it is refused while any editor has
    /// unsaved changes. Eclipse applies the fix to the file's editor and opens one when needed. That
    /// editor keeps the fix on its undo stack. Files the fix writes without an editor are found in
    /// the resource delta. Their contents before come from Eclipse's local history.
    ///
    /// @param label the label the fix must still have
    public static Applied apply(IMarker marker, int index, String label, PathContext paths) throws ToolFailure {
        try {
            return run(marker, index, label, paths);
        }
        catch (UncheckedToolFailure e) {
            throw e.failure;
        }
    }

    private static Applied run(IMarker marker, //
                               int index,
                               String label,
                               PathContext paths) throws ToolFailure {
        return Ui.call(() -> {
            requireNoUnsavedEditor(paths);
            IMarkerResolution fix = resolution(marker, index, label);

            ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
            Map<IFile, String> before = new LinkedHashMap<>();
            List<String> notes = new ArrayList<>();
            Set<IFile> added;
            Set<IFile> touched;
            Map<IFile, IFile> moved;
            try (ResourceChanges changes = ResourceChanges.record()) {
                fix.run(marker);

                IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
                for (IFileBuffer buffer : manager.getFileBuffers()) {
                    IPath location = buffer.getLocation();
                    if (buffer.isDirty() && location != null) {
                        save(root.getFile(location), buffer, before, notes, paths);
                    }
                }

                added = changes.added();
                touched = changes.touched();
                moved = changes.moves();
            }

            for (IFile file : touched) {
                if (before.containsKey(file)) {
                    continue;
                }

                if (added.contains(file)) {
                    before.put(file, "");
                }
                else {
                    String earlier = fromHistory(file);
                    if (earlier == null) {
                        notes.add("%s changed, but its contents before are unknown, so the diff is missing.".formatted(paths.output(file)));
                    }
                    else {
                        before.put(file, earlier);
                    }
                }
            }

            return new Applied(before, moved, notes);
        }, WAIT);
    }

    /// The fixes offered for a marker, in Eclipse's order.
    public static List<IMarkerResolution> of(IMarker marker) throws ToolFailure {
        IMarkerResolution[] resolutions = Ui.call(() -> IDE.getMarkerHelpRegistry().getResolutions(marker), WAIT);
        return Arrays.asList(resolutions);
    }

    /// Fails when any editor of the workbench has unsaved changes, and names them. Runs on the
    /// UI thread.
    private static void requireNoUnsavedEditor(PathContext paths) {
        Set<String> dirty = new LinkedHashSet<>();
        for (IFileBuffer buffer : FileBuffers.getTextFileBufferManager().getFileBuffers()) {
            IPath location = buffer.getLocation();
            if (buffer.isDirty() && location != null) {
                dirty.add(paths.output(ResourcesPlugin.getWorkspace().getRoot().getFile(location)));
            }
        }

        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                for (IEditorPart editor : page.getDirtyEditors()) {
                    IFile file = ResourceUtil.getFile(editor.getEditorInput());
                    dirty.add(file == null ? editor.getTitle() : paths.output(file));
                }
            }
        }

        if (dirty.isEmpty() == false) {
            throw new UncheckedToolFailure(new ToolFailure(("A quick fix may change any file, and these have unsaved changes in Eclipse: %s. Ask the user to "
                                                            + "save or revert them first; nothing was changed.").formatted(String.join(", ",
                                                                                                                                       dirty))));
        }
    }

    private static IMarkerResolution resolution(IMarker marker, //
                                                int index,
                                                String label) {
        IMarkerResolution[] fixes = IDE.getMarkerHelpRegistry().getResolutions(marker);
        if (index > fixes.length) {
            ToolFailure toolFailure =
                new ToolFailure("Marker %d has %d quick fixes, so there is no fix %d. get_quick_fixes lists them.".formatted(marker.getId(),
                                                                                                                             fixes.length,
                                                                                                                             index));
            throw new UncheckedToolFailure(toolFailure);
        }

        IMarkerResolution fix = fixes[index - 1];
        if (label.equals(fix.getLabel()) == false) {
            ToolFailure toolFailure =
                new ToolFailure("Fix %d of marker %d is now \"%s\", not \"%s\". Call get_quick_fixes again; nothing was changed.".formatted(index,
                                                                                                                                            marker.getId(),
                                                                                                                                            fix.getLabel(),
                                                                                                                                            label));
            throw new UncheckedToolFailure(toolFailure);
        }

        return fix;
    }

    /// Records the file's contents on disk, empty for a file that does not exist yet, then saves
    /// the buffer.
    private static void save(IFile file,
                             IFileBuffer buffer,
                             Map<IFile, String> before,
                             List<String> notes,
                             PathContext paths) {
        try {
            before.put(file, file.exists() ? Edits.read(file) : "");
            buffer.commit(new NullProgressMonitor(), true);
        }
        catch (ToolFailure e) {
            notes.add(e.getMessage());
        }
        catch (CoreException e) {
            notes.add("Cannot save %s: %s".formatted(paths.output(file), e.getStatus().getMessage()));
        }
    }

    /// The newest state of the file in Eclipse's local history, which a save puts there. Absent
    /// without one.
    private static @Nullable String fromHistory(IFile file) {
        try {
            IFileState[] states = file.getHistory(new NullProgressMonitor());
            if (states.length == 0) {
                return null;
            }

            IFileState newest = states[0];
            try (InputStream contents = newest.getContents()) {
                return new String(contents.readAllBytes(), Charset.forName(newest.getCharset()));
            }
        }
        catch (CoreException | IOException | IllegalArgumentException _) {
            return null;
        }
    }

    /// Carries a [ToolFailure] out of a UI action, which may throw unchecked exceptions only.
    private static final class UncheckedToolFailure extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final transient ToolFailure failure;

        UncheckedToolFailure(ToolFailure failure) {
            super(failure.getMessage(), failure);
            this.failure = failure;
        }
    }
}
