package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import java.util.function.Consumer;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.Refactoring;
import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// A refactoring whose options can only be set after its initial check, as Eclipse's dialogs do: the dialog checks
/// the selection first and then offers the options. The options are applied once the initial check passed.
@NullMarked
final class ConfiguredAfterInitialCheck<R extends Refactoring> extends Refactoring {

    private final R           refactoring;
    private final Consumer<R> options;

    ConfiguredAfterInitialCheck(R refactoring, //
                                Consumer<R> options) {
        this.refactoring = refactoring;
        this.options = options;
    }

    @Override
    public String getName() {
        return this.refactoring.getName();
    }

    @Override
    public RefactoringStatus checkInitialConditions(@Nullable IProgressMonitor monitor) throws CoreException,
                                                                             OperationCanceledException {
        RefactoringStatus status = this.refactoring.checkInitialConditions(monitor);
        if (status.hasFatalError() == false) {
            this.options.accept(this.refactoring);
        }

        return status;
    }

    @Override
    public RefactoringStatus checkFinalConditions(@Nullable IProgressMonitor monitor) throws CoreException,
                                                                           OperationCanceledException {
        return this.refactoring.checkFinalConditions(monitor);
    }

    @Override
    public Change createChange(@Nullable IProgressMonitor monitor) throws CoreException, OperationCanceledException {
        return this.refactoring.createChange(monitor);
    }
}
