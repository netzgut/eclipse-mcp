package net.netzgut.eclipse.mcp.internal.eclipse;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.ltk.core.refactoring.MultiStateTextFileChange;
import org.eclipse.ltk.core.refactoring.NullChange;
import org.eclipse.ltk.core.refactoring.PerformChangeOperation;
import org.eclipse.ltk.core.refactoring.RefactoringCore;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.eclipse.ltk.core.refactoring.RefactoringStatusEntry;
import org.eclipse.ltk.core.refactoring.TextFileChange;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.paths.Location;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;
import net.netzgut.eclipse.mcp.internal.tools.UnifiedDiff;

/// Applies changes to files as Eclipse's refactorings do: through LTK, saved, and on the refactoring undo stack, so
/// Edit > Undo reverts them.
///
/// A file with unsaved changes in an editor is never changed: the edit would mix with the user's typing.
@NullMarked
public final class Edits {

    /// Whether an editor holds unsaved changes of the file.
    public static boolean isDirty(IFile file) {
        ITextFileBuffer buffer = FileBuffers.getTextFileBufferManager() //
                                            .getTextFileBuffer(file.getFullPath(), LocationKind.IFILE);
        return buffer != null && buffer.isDirty();
    }

    /// Fails when any of the files has unsaved changes in an editor, and names them.
    public static void requireSaved(Collection<IFile> files, //
                                    PathContext paths) throws ToolFailure {
        List<String> dirty = files.stream() //
                                  .filter(Edits::isDirty) //
                                  .map(paths::output) //
                                  .toList();
        if (dirty.isEmpty() == false) {
            throw new ToolFailure(("These files have unsaved changes in Eclipse: %s. Ask the user to save or revert "
                                   + "them first; nothing was changed.").formatted(String.join(", ", dirty)));
        }
    }

    /// The files a change touches, collected from the leaves of the change tree.
    ///
    /// A composite change reports no affected objects as soon as one child reports none, as a file rename does. A
    /// renamed package counts with every file in its folder: JDT moves them and rewrites their package declarations
    /// without a text change.
    public static Set<IFile> files(Change change) throws CoreException {
        Set<IFile> files = new LinkedHashSet<>();
        collect(change, files);
        return files;
    }

    private static void collect(Change change, //
                                Set<IFile> files) throws CoreException {
        if (change instanceof CompositeChange composite) {
            for (Change child : composite.getChildren()) {
                collect(child, files);
            }
            return;
        }

        if (change instanceof TextFileChange textFileChange) {
            files.add(textFileChange.getFile());
        }

        List<Object> objects = new ArrayList<>();
        Object[] affected = change.getAffectedObjects();
        if (affected != null) {
            objects.addAll(Arrays.asList(affected));
        }
        objects.add(change.getModifiedElement());

        for (Object object : objects) {
            switch (object) {
                case IFile file -> files.add(file);
                case ICompilationUnit unit when unit.getResource() instanceof IFile file -> files.add(file);
                case IPackageFragment fragment when fragment.getResource() instanceof IContainer folder -> {
                    for (IResource member : folder.members()) {
                        if (member instanceof IFile file) {
                            files.add(file);
                        }
                    }
                }
                case null, default -> {
                    // Not a file
                }
            }
        }
    }

    /// The contents of the files on disk.
    public static Map<IFile, String> read(Collection<IFile> files) throws ToolFailure {
        Map<IFile, String> contents = new LinkedHashMap<>();
        for (IFile file : files) {
            String text = text(file);
            if (text != null) {
                contents.put(file, text);
            }
        }
        return contents;
    }

    /// Validates and performs the change with the given rule, and puts it on the refactoring undo stack.
    ///
    /// @param name the name of the undo entry, such as "Rename greet"
    /// @return the files the change moved, from their old to their new file, as the resource delta reports them
    public static Map<IFile, IFile> perform(Change change,
                                            String name,
                                            ISchedulingRule rule,
                                            IProgressMonitor monitor) throws ToolFailure, CoreException {
        change.initializeValidationData(monitor);
        RefactoringStatus valid = change.isValid(monitor);
        if (valid.hasFatalError()) {
            change.dispose();
            throw new ToolFailure("The change cannot be applied: " + messages(valid));
        }

        PerformChangeOperation operation = new PerformChangeOperation(change);
        operation.setUndoManager(RefactoringCore.getUndoManager(), name);
        operation.setSchedulingRule(rule);
        Map<IFile, IFile> moves;
        try (ResourceChanges changes = ResourceChanges.record()) {
            // Once started, a change runs to its end: stopped between two files it would stay half applied, and
            // Eclipse would drop its undo history
            operation.run(new NullProgressMonitor());
            moves = changes.moves();
        }

        RefactoringStatus validation = operation.getValidationStatus();
        if (validation != null && validation.hasFatalError()) {
            throw new ToolFailure("The change was not applied: " + messages(validation));
        }

        if (operation.changeExecuted() == false) {
            throw new ToolFailure("The change was not applied.");
        }

        return moves;
    }

    /// The diff of each file against its contents before. A file in `moved` is compared with its new file. A file that
    /// no longer exists is compared with an empty text.
    public static List<EditResult.FileDiff> diffs(Map<IFile, String> before,
                                                  Map<IFile, IFile> moved,
                                                  PathContext paths) throws ToolFailure {
        List<EditResult.FileDiff> diffs = new ArrayList<>();
        for (var entry : before.entrySet()) {
            IFile file = moved.getOrDefault(entry.getKey(), entry.getKey());
            String oldPath = paths.output(entry.getKey());
            Location newLocation = paths.locate(file);
            String newPath = newLocation.path();
            String after = "";
            if (file.exists()) {
                after = read(file);
            }

            UnifiedDiff.Diff diff = UnifiedDiff.of(oldPath, newPath, entry.getValue(), after);
            if (diff.isEmpty() == false) {
                diffs.add(new EditResult.FileDiff(newLocation, diff));
            }
        }

        return diffs;
    }

    /// What a change would do, without applying it.
    ///
    /// @param diffs the text changes per file, under the file's current path
    /// @param moves the files the change would move or rename, as Eclipse names those steps
    /// @param other the other steps, such as a created package, as Eclipse names them
    public record Preview(List<EditResult.FileDiff> diffs, List<String> moves, List<String> other) {
    }

    /// The diffs a change would make, read from its text changes. Nothing is applied.
    ///
    /// A text change is compared with the file on disk. A step that moves or renames a file goes into
    /// [Preview#moves], any other step without text into [Preview#other].
    public static Preview previewDiffs(Change change, //
                                       PathContext paths,
                                       IProgressMonitor monitor) throws ToolFailure, CoreException {
        List<EditResult.FileDiff> diffs = new ArrayList<>();
        List<String> moves = new ArrayList<>();
        List<String> other = new ArrayList<>();
        preview(change, paths, monitor, diffs, moves, other);
        return new Preview(diffs, moves, other);
    }

    private static void preview(Change change,
                                PathContext paths,
                                IProgressMonitor monitor,
                                List<EditResult.FileDiff> diffs,
                                List<String> moves,
                                List<String> other) throws ToolFailure, CoreException {
        switch (change) {
            case CompositeChange composite -> {
                for (Change child : composite.getChildren()) {
                    preview(child, paths, monitor, diffs, moves, other);
                }
            }
            case NullChange _ -> {
                // Changes nothing
            }
            case TextFileChange text -> diff(text.getFile(), text.getPreviewContent(monitor), paths, diffs);
            // Clean Up's several passes over one file
            case MultiStateTextFileChange text when text.getModifiedElement() instanceof IFile file ->
                diff(file, text.getPreviewContent(monitor), paths, diffs);
            default -> {
                Object element = change.getModifiedElement();
                if (element instanceof IFile || element instanceof ICompilationUnit) {
                    moves.add(change.getName());
                }
                else {
                    other.add(change.getName());
                }
            }
        }
    }

    private static void diff(IFile file,
                             String after,
                             PathContext paths,
                             List<EditResult.FileDiff> diffs) throws ToolFailure {
        String path = paths.output(file);
        UnifiedDiff.Diff diff = UnifiedDiff.of(path, path, read(file), after);
        if (diff.isEmpty() == false) {
            diffs.add(new EditResult.FileDiff(paths.locate(file), diff));
        }
    }

    /// The messages of a status, one per entry.
    public static String messages(RefactoringStatus status) {
        return Arrays.stream(status.getEntries()) //
                     .map(RefactoringStatusEntry::getMessage) //
                     .collect(Collectors.joining(" "));
    }

    /// The contents of a file on disk.
    static String read(IFile file) throws ToolFailure {
        String text = text(file);
        if (text == null) {
            throw new ToolFailure("Cannot read %s: it is no text in its charset.".formatted(file.getFullPath()));
        }

        return text;
    }

    /// The contents of a file on disk, or `null` for a file that is no text in its charset, such as an image.
    private static @Nullable String text(IFile file) throws ToolFailure {
        IPath location = file.getLocation();
        if (location == null) {
            throw new ToolFailure(file.getFullPath() + " has no location on disk.");
        }

        try {
            return Files.readString(location.toPath(), Charset.forName(file.getCharset()));
        }
        catch (CharacterCodingException _) {
            return null;
        }
        catch (IOException | CoreException e) {
            throw new ToolFailure("Cannot read %s: %s".formatted(file.getFullPath(), e.getMessage()));
        }
    }

    private Edits() {
        // Static functions only
    }
}
