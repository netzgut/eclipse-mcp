package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.refactoring.CompilationUnitChange;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.text.edits.TextEdit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.Edits;
import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.tools.EditResult;

/// Applies text edits to compilation units as one undoable change, saved, under the rules of the
/// units' files.
///
/// The unsaved check, the contents before and the edits are all taken inside the job, under the
/// rule. No typing or disk change can then come between computing the edits and applying them.
@NullMarked
final class UnitEdits {

    /// The edits to apply, and what the tool reports about them.
    record Planned<T>(Map<ICompilationUnit, TextEdit> edits, //
                      T details) {
    }

    /// The diffs of the applied edits, and the details of the plan.
    record Applied<T>(List<EditResult.FileDiff> diffs, //
                      T details) {
    }

    /// Computes the edits, inside the job.
    @FunctionalInterface
    interface Plan<T> {

        Planned<T> compute(IProgressMonitor monitor) throws ToolFailure, CoreException;
    }

    /// Checks that no unit has unsaved changes, computes the edits and applies them, all in one
    /// job. Empty edits are skipped. Absent when the job was stopped before it changed anything.
    static <T> @Nullable Applied<T> apply(String name,
                                          List<ICompilationUnit> units,
                                          Plan<T> plan,
                                          JdtCall call) throws ToolFailure {
        List<IFile> files = files(units);
        IResourceRuleFactory factory = ResourcesPlugin.getWorkspace().getRuleFactory();
        ISchedulingRule rule = MultiRule.combine(files.stream() //
                                                      .map(factory::modifyRule) //
                                                      .toArray(ISchedulingRule[]::new));

        Jobs.Outcome<Applied<T>> outcome = Jobs.run(name, //
                                                    rule,
                                                    call.context(),
                                                    call.deadline(),
                                                    monitor -> {
                                                        Edits.requireSaved(files, call.paths());
                                                        Planned<T> planned = plan.compute(monitor);
                                                        return perform(name, planned, rule, call, monitor);
                                                    });

        Applied<T> applied = Jobs.value(outcome);
        if (applied != null) {
            return applied;
        }

        if (outcome instanceof Jobs.Outcome.StillRunning<Applied<T>>) {
            throw new ToolFailure(("%s is still running in Eclipse, so whether it changes the files is unknown. "
                                   + "Check them before calling again.").formatted(name));
        }

        return null;
    }

    private static <T> Applied<T> perform(String name,
                                          Planned<T> planned,
                                          ISchedulingRule rule,
                                          JdtCall call,
                                          IProgressMonitor monitor) throws ToolFailure, CoreException {
        Map<IFile, String> before = new LinkedHashMap<>();
        CompositeChange change = new CompositeChange(name);
        for (var entry : planned.edits().entrySet()) {
            TextEdit edit = entry.getValue();
            if (edit.hasChildren() == false && edit.getLength() == 0) {
                continue;
            }

            if (entry.getKey().getResource() instanceof IFile file) {
                before.putAll(Edits.read(List.of(file)));
                CompilationUnitChange unitChange = new CompilationUnitChange(name, entry.getKey());
                unitChange.setEdit(edit);
                change.add(unitChange);
            }
        }

        if (change.getChildren().length == 0) {
            return new Applied<>(List.of(), planned.details());
        }

        Map<IFile, IFile> moved = Edits.perform(change, name, rule, monitor);

        return new Applied<>(Edits.diffs(before, moved, call.paths()), planned.details());
    }

    private static List<IFile> files(List<ICompilationUnit> units) {
        List<IFile> files = new ArrayList<>();
        for (ICompilationUnit unit : units) {
            if (unit.getResource() instanceof IFile file) {
                files.add(file);
            }
        }

        return files;
    }

    private UnitEdits() {
        // Static functions only
    }
}
