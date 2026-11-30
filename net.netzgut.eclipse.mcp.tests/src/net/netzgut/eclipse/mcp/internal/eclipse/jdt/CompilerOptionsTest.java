package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class CompilerOptionsTest {

    private static final String UNUSED_IMPORT = CompilerOptions.PROBLEM_PREFIX + "unusedImport";
    private static final String DEAD_CODE     = CompilerOptions.PROBLEM_PREFIX + "deadCode";
    private static final String FORBIDDEN     = CompilerOptions.PROBLEM_PREFIX + "forbiddenReference";

    private static final Map<String, String> DEFAULTS = Map.of(UNUSED_IMPORT, "warning",
                                                               DEAD_CODE, "warning",
                                                               FORBIDDEN, "error");

    @Test
    void shouldListAProblemRaisedToError() {
        // ARRANGE
        Map<String, String> options = Map.of(UNUSED_IMPORT, "error", DEAD_CODE, "warning", FORBIDDEN, "error");

        // ACT
        List<String> raised = CompilerOptions.raisedToError(options, DEFAULTS);

        // ASSERT
        assertEquals(List.of(UNUSED_IMPORT), raised);
    }

    @Test
    void shouldNotListAProblemLoweredFromError() {
        // ARRANGE
        Map<String, String> options = Map.of(UNUSED_IMPORT, "warning", FORBIDDEN, "warning");

        // ACT
        List<String> raised = CompilerOptions.raisedToError(options, DEFAULTS);

        // ASSERT
        assertEquals(List.of(), raised);
    }

    @Test
    void shouldIgnoreOptionsThatAreNoProblems() {
        // ARRANGE
        Map<String, String> options = Map.of("org.eclipse.jdt.core.compiler.compliance", "error");

        // ACT
        List<String> raised = CompilerOptions.raisedToError(options, Map.of());

        // ASSERT
        assertEquals(List.of(), raised);
    }

    @Test
    void shouldShortenAProblemKey() {
        // ACT
        String name = CompilerOptions.shortName(UNUSED_IMPORT);

        // ASSERT
        assertEquals("unusedImport", name);
    }
}
