package net.netzgut.eclipse.mcp.internal.tools.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.ltk.core.refactoring.RefactoringStatus;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

/// The decision on a checked refactoring, from statuses built by hand.
@NullMarked
class StatusPolicyTest {

    @Test
    void shouldProceedWithoutEntries() {
        // ACT
        StatusPolicy.Decision decision = StatusPolicy.decide(new RefactoringStatus(), false, "move");

        // ASSERT
        assertEquals(new StatusPolicy.Decision.Proceed(List.of(), List.of()), decision);
    }

    @Test
    void shouldRefuseAnError() {
        // ARRANGE
        RefactoringStatus status = RefactoringStatus.createErrorStatus("Name clash.");
        status.addWarning("Discouraged name.");

        // ACT
        StatusPolicy.Decision decision = StatusPolicy.decide(status, true, "move");

        // ASSERT
        StatusPolicy.Decision.Refuse refuse = assertInstanceOf(StatusPolicy.Decision.Refuse.class, decision);
        assertEquals("Eclipse refuses the move: Name clash. Discouraged name. Nothing was changed.", refuse.message());
    }

    @Test
    void shouldRefuseAFatalError() {
        // ACT
        StatusPolicy.Decision decision =
            StatusPolicy.decide(RefactoringStatus.createFatalErrorStatus("No selection."), true, "extract");

        // ASSERT
        assertInstanceOf(StatusPolicy.Decision.Refuse.class, decision);
    }

    @Test
    void shouldRefuseAWarningUntilWarningsAreAccepted() {
        // ACT
        StatusPolicy.Decision decision =
            StatusPolicy.decide(RefactoringStatus.createWarningStatus("Discouraged name."), false, "rename");

        // ASSERT
        StatusPolicy.Decision.Refuse refuse = assertInstanceOf(StatusPolicy.Decision.Refuse.class, decision);
        assertTrue(refuse.message().contains("Discouraged name."), refuse.message());
        assertTrue(refuse.message().contains("acceptWarnings: true to rename anyway"), refuse.message());
    }

    @Test
    void shouldProceedWithAcceptedWarningsAndInfos() {
        // ARRANGE
        RefactoringStatus status = RefactoringStatus.createWarningStatus("Discouraged name.");
        status.addInfo("Imports were added.");

        // ACT
        StatusPolicy.Decision decision = StatusPolicy.decide(status, true, "rename");

        // ASSERT
        assertEquals(new StatusPolicy.Decision.Proceed(List.of("Discouraged name."), List.of("Imports were added.")),
                     decision);
    }

    @Test
    void shouldNeverRefuseAnInfo() {
        // ACT
        StatusPolicy.Decision decision =
            StatusPolicy.decide(RefactoringStatus.createInfoStatus("Imports were added."), false, "inline");

        // ASSERT
        assertEquals(new StatusPolicy.Decision.Proceed(List.of(), List.of("Imports were added.")), decision);
    }
}
