package net.netzgut.eclipse.mcp.internal.eclipse.problems;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class ProblemDiffTest {

    private static final ProblemKey UNUSED = new ProblemKey("/p/A.java", "536870973", "x is unused", "int x = 1;");
    private static final ProblemKey BROKEN = new ProblemKey("/p/A.java", "16777218", "y cannot be resolved", "y();");

    private static final Function<ProblemKey, ProblemKey> SAME = Function.identity();

    @Test
    void shouldListAProblemThatIsNotInTheBaseline() {
        // ARRANGE
        Map<ProblemKey, Integer> baseline = ProblemDiff.counts(List.of(UNUSED), SAME);

        // ACT
        ProblemDiff<ProblemKey> diff = ProblemDiff.of(baseline, List.of(UNUSED, BROKEN), SAME);

        // ASSERT
        assertEquals(List.of(BROKEN), diff.added());
        assertEquals(0, diff.fixed());
    }

    @Test
    void shouldCountAProblemThatIsGone() {
        // ARRANGE
        Map<ProblemKey, Integer> baseline = ProblemDiff.counts(List.of(UNUSED, BROKEN), SAME);

        // ACT
        ProblemDiff<ProblemKey> diff = ProblemDiff.of(baseline, List.of(UNUSED), SAME);

        // ASSERT
        assertEquals(List.of(), diff.added());
        assertEquals(1, diff.fixed());
    }

    @Test
    void shouldCountEqualProblemsTwice() {
        // ARRANGE
        Map<ProblemKey, Integer> baseline = ProblemDiff.counts(List.of(UNUSED, UNUSED), SAME);

        // ACT
        ProblemDiff<ProblemKey> diff = ProblemDiff.of(baseline, List.of(UNUSED), SAME);

        // ASSERT
        assertEquals(List.of(), diff.added());
        assertEquals(1, diff.fixed());
    }

    @Test
    void shouldListASecondEqualProblemAsNew() {
        // ARRANGE
        Map<ProblemKey, Integer> baseline = ProblemDiff.counts(List.of(UNUSED), SAME);

        // ACT
        ProblemDiff<ProblemKey> diff = ProblemDiff.of(baseline, List.of(UNUSED, UNUSED), SAME);

        // ASSERT
        assertEquals(List.of(UNUSED), diff.added());
        assertEquals(0, diff.fixed());
    }
}
