package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.Edits;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.Problems;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;

/// Runs a refactoring the same way for every refactoring tool: Eclipse checks it, [StatusPolicy] decides, unsaved files
/// refuse it, and then it is either previewed or applied, saved and put on the undo stack. After applying, it waits for
/// the build and collects the compile errors in the changed files.
@NullMarked
final class Refactorings {

    /// The properties every refactoring tool's input schema adds, to splice into it.
    static final String SCHEMA_PROPERTIES =
        """
        "preview": {"type": "boolean", "description": "Return the diff without changing anything; default false"},
        "acceptWarnings": {"type": "boolean",
                           "description": "Apply although Eclipse warns about the result; default false. Errors always refuse."}""";

    /// One refactoring to run.
    ///
    /// @param action what it does, for messages, such as `rename`
    /// @param undoName the name of the undo entry in Eclipse, such as `Rename greet`
    record Request(Refactoring refactoring, String action, String undoName, boolean preview, boolean acceptWarnings) {

        /// A request with `preview` and `acceptWarnings` from the call's arguments.
        static Request of(Refactoring refactoring, //
                          String action,
                          String undoName,
                          Arguments arguments) {
            return new Request(refactoring,
                               action,
                               undoName,
                               arguments.bool("preview", false),
                               arguments.bool("acceptWarnings", false));
        }
    }

    /// What a refactoring did, or would do for a preview.
    record Outcome(List<EditResult.FileDiff> diffs, EditResult.Refactored refactored, List<String> notes) {

        /// The number of files with a diff.
        int fileCount() {
            return this.diffs.size();
        }

        boolean preview() {
            return this.refactored.preview();
        }

        /// The tool's result: the summary, prefixed for a preview, then everything the outcome holds.
        ToolResult result(String summary, //
                          JdtCall call) {
            String text = summary;
            if (preview()) {
                text = "Preview, nothing was changed. " + summary;
            }

            List<String> notes = new ArrayList<>(this.notes);
            notes.addAll(call.notes());
            return EditResult.of(text, this.diffs, notes, this.refactored);
        }
    }

    /// What the job hands back.
    private record Done(List<EditResult.FileDiff> diffs,
                        List<String> moves,
                        List<String> other,
                        List<IFile> changed,
                        StatusPolicy.Decision.Proceed decision) {
    }

    /// The note when the change was applied but the time ran out while waiting for the build.
    static final String NOT_WAITED = "The time ran out while Eclipse was building, so the compile errors after the "
                                     + "change were not collected. The change is applied. Call get_problems on the "
                                     + "changed files once the build ends.";

    private Refactorings() {
        // Static functions only
    }

    /// Runs the refactoring in a job under the workspace rule, then waits for the build outside it.
    ///
    /// @throws ToolFailure when Eclipse refuses it, a file has unsaved changes, or the job did not finish
    static Outcome run(JdtCall call, //
                       Request request) throws ToolFailure, CoreException {
        ISchedulingRule rule = ResourcesPlugin.getWorkspace().getRoot();
        PathContext paths = call.paths();

        Jobs.Outcome<Done> outcome = Jobs.run(request.undoName(),
                                              rule,
                                              call.context(),
                                              call.deadline(),
                                              monitor -> perform(request, rule, paths, monitor));
        if (outcome instanceof Jobs.Outcome.StillRunning<Done>) {
            throw new ToolFailure(("The %s is still running in Eclipse, so whether it changes files is unknown. "
                                   + "Check them before calling again.").formatted(request.action()));
        }

        Done done = Jobs.value(outcome);
        if (done == null) {
            throw new ToolFailure("The %s was stopped before it finished; nothing was changed.".formatted(request.action()));
        }

        if (request.preview()) {
            return new Outcome(done.diffs(),
                               new EditResult.Refactored(true,
                                                         done.moves(),
                                                         done.decision().warnings(),
                                                         done.decision().infos(),
                                                         List.of(),
                                                         true),
                               done.other());
        }

        // Outside the job: waiting for the build from inside one that holds a rule can deadlock
        boolean checked;
        try {
            checked = call.buildAfterChange(List.<IResource> copyOf(done.changed()));
        }
        catch (OperationCanceledException _) {
            // The change is applied; the agent must learn that even when the wait for the build ran out
            call.note(NOT_WAITED);
            checked = false;
        }

        List<Problems.Problem> errors = new ArrayList<>();
        if (checked) {
            for (IFile file : done.changed()) {
                errors.addAll(Problems.collect(file, IMarker.SEVERITY_ERROR, paths));
            }
        }

        return new Outcome(done.diffs(),
                           new EditResult.Refactored(false,
                                                     done.moves(),
                                                     done.decision().warnings(),
                                                     done.decision().infos(),
                                                     errors,
                                                     checked),
                           done.other());
    }

    /// The failure of a change that stopped part way: what went wrong, and the files it changed already. Absent when it
    /// changed no file.
    private static @Nullable ToolFailure partly(Request request, //
                                                Exception failure,
                                                Map<IFile, String> before,
                                                PathContext paths) throws ToolFailure {
        List<String> touched = new ArrayList<>();
        for (Map.Entry<IFile, String> entry : before.entrySet()) {
            IFile file = entry.getKey();
            if (file.exists() == false || entry.getValue().equals(Edits.read(List.of(file)).get(file)) == false) {
                touched.add(paths.output(file));
            }
        }

        if (touched.isEmpty()) {
            return null;
        }

        String reason = failure instanceof CoreException core ? core.getStatus().getMessage() : failure.getMessage();
        return new ToolFailure(("The %s failed part way: %s These files were changed already, and Edit > Undo may not "
                                + "revert them: %s").formatted(request.action(), reason, String.join(", ", touched)));
    }

    private static Done perform(Request request,
                                ISchedulingRule rule,
                                PathContext paths,
                                IProgressMonitor monitor) throws ToolFailure, CoreException {
        Refactoring refactoring = request.refactoring();
        RefactoringStatus status = refactoring.checkAllConditions(monitor);
        StatusPolicy.Decision decision = StatusPolicy.decide(status, request.acceptWarnings(), request.action());
        if (decision instanceof StatusPolicy.Decision.Refuse(String message)) {
            throw new ToolFailure(message);
        }

        StatusPolicy.Decision.Proceed proceed = (StatusPolicy.Decision.Proceed) decision;
        Change change = refactoring.createChange(monitor);
        Set<IFile> files;
        try {
            files = Edits.files(change);
            Edits.requireSaved(files, paths);
        }
        catch (ToolFailure | CoreException e) {
            change.dispose();
            throw e;
        }

        if (request.preview()) {
            try {
                Edits.Preview preview = Edits.previewDiffs(change, paths, monitor);
                return new Done(preview.diffs(), preview.moves(), preview.other(), List.of(), proceed);
            }
            finally {
                change.dispose();
            }
        }

        Map<IFile, String> before = Edits.read(files);
        Map<IFile, IFile> moved;
        try {
            moved = Edits.perform(change, request.undoName(), rule, monitor);
        }
        catch (ToolFailure | CoreException | RuntimeException e) {
            ToolFailure partial = partly(request, e, before, paths);
            if (partial != null) {
                throw partial;
            }

            throw e;
        }

        List<String> moves = new ArrayList<>();
        moved.forEach((from, to) -> moves.add(paths.output(from) + " -> " + paths.output(to)));

        List<IFile> changed = files.stream() //
                                   .map(file -> moved.getOrDefault(file, file)).filter(IResource::exists).toList();

        return new Done(Edits.diffs(before, moved, paths), moves, List.of(), changed, proceed);
    }
}
