package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.Arrays;
import java.util.List;

import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.eclipse.ltk.core.refactoring.RefactoringStatusEntry;
import org.jspecify.annotations.NullMarked;

/// Whether a refactoring goes on after Eclipse checked it: an error always refuses it, a warning refuses it unless the
/// agent accepted warnings, and an info never does.
@NullMarked
final class StatusPolicy {

    /// What happens to a checked refactoring.
    sealed interface Decision {

        /// The refactoring stops; nothing is changed.
        record Refuse(String message) implements Decision {
        }

        /// The refactoring goes on. The warnings were accepted; the infos are for the result.
        record Proceed(List<String> warnings, List<String> infos) implements Decision {
        }
    }

    private StatusPolicy() {
        // Static functions only
    }

    /// The decision on a checked refactoring.
    ///
    /// @param action what the refactoring does, for the refusal text, such as `rename` or `move`
    static Decision decide(RefactoringStatus status, //
                           boolean acceptWarnings,
                           String action) {
        List<RefactoringStatusEntry> entries = Arrays.asList(status.getEntries());
        if (status.hasError()) {
            return new Decision.Refuse("Eclipse refuses the %s: %s Nothing was changed.".formatted(action,
                                                                                                   join(entries)));
        }

        List<String> warnings = messages(entries, RefactoringStatus.WARNING);
        if (warnings.isEmpty() == false && acceptWarnings == false) {
            return new Decision.Refuse(("Eclipse warns about the %s: %s Nothing was changed. Repeat the call with "
                                        + "acceptWarnings: true to %s anyway.").formatted(action,
                                                                                          String.join(" ", warnings),
                                                                                          action));
        }

        return new Decision.Proceed(warnings, messages(entries, RefactoringStatus.INFO));
    }

    private static List<String> messages(List<RefactoringStatusEntry> entries, //
                                         int severity) {
        return entries.stream() //
                      .filter(entry -> entry.getSeverity() == severity).map(RefactoringStatusEntry::getMessage)
                      .toList();
    }

    private static String join(List<RefactoringStatusEntry> entries) {
        return String.join(" ", entries.stream().map(RefactoringStatusEntry::getMessage).toList());
    }
}
