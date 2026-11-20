package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class ChangeMarksTest {

    @Test
    void shouldMarkAChangedValue() {
        // ACT
        Set<String> changed = ChangeMarks.diff(Map.of("i", "int:0", "total", "int:0"), Map.of("i", "int:1", "total", "int:0"));

        // ASSERT
        assertEquals(Set.of("i"), changed);
    }

    @Test
    void shouldMarkAVariableThatAppeared() {
        // ACT
        Set<String> changed = ChangeMarks.diff(Map.of("i", "int:0"), Map.of("i", "int:0", "sum", "int:3"));

        // ASSERT
        assertEquals(Set.of("sum"), changed);
    }

    @Test
    void shouldNotMarkAVariableThatWentOutOfScope() {
        // ACT
        Set<String> changed = ChangeMarks.diff(Map.of("i", "int:0", "tmp", "int:1"), Map.of("i", "int:0"));

        // ASSERT
        assertEquals(Set.of(), changed);
    }
}
