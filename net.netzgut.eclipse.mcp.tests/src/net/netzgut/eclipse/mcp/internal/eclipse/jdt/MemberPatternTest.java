package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class MemberPatternTest {

    @Test
    void shouldMatchAnyParametersWithoutParentheses() {
        // ARRANGE
        MemberPattern pattern = MemberPattern.parse("run");

        // ACT
        boolean matches = pattern.matches("run", List.of("java.lang.String", "int"));

        // ASSERT
        assertTrue(matches);
        assertNull(pattern.parameters());
    }

    @Test
    void shouldMatchSimpleAndQualifiedTypes() {
        // ARRANGE
        MemberPattern simple = MemberPattern.parse("compareTo(Object)");
        MemberPattern qualified = MemberPattern.parse("compareTo(java.lang.Object)");

        // ACT
        boolean bySimple = simple.matches("compareTo", List.of("java.lang.Object"));
        boolean byQualified = qualified.matches("compareTo", List.of("java.lang.Object"));

        // ASSERT
        assertTrue(bySimple);
        assertTrue(byQualified);
    }

    @Test
    void shouldEraseTypeArgumentsAndTurnVarargsIntoAnArray() {
        // ACT
        MemberPattern pattern = MemberPattern.parse("put(Map<String, List<Integer>>, @Nullable String...)");

        // ASSERT
        assertEquals(List.of("Map", "String[]"), pattern.parameters());
        assertTrue(pattern.matches("put", List.of("java.util.Map", "java.lang.String[]")));
    }

    @Test
    void shouldMatchAConstructorByItsParametersAlone() {
        // ARRANGE
        MemberPattern pattern = MemberPattern.parse("()");

        // ACT
        boolean none = pattern.matches("Base", List.of());
        boolean one = pattern.matches("Base", List.of("int"));

        // ASSERT
        assertTrue(none);
        assertFalse(one);
    }

    @Test
    void shouldNotMatchAnotherNameOrASuffixWithoutADot() {
        // ARRANGE
        MemberPattern pattern = MemberPattern.parse("equals(Object)");

        // ACT
        boolean otherName = pattern.matches("same", List.of("java.lang.Object"));
        boolean noDot = pattern.matches("equals", List.of("com.x.MyObject"));

        // ASSERT
        assertFalse(otherName);
        assertFalse(noDot);
    }

    @Test
    void shouldReduceTypesToSimpleNames() {
        // ACT
        MemberPattern pattern = MemberPattern.parse("greet(java.lang.String, int)").simple();

        // ASSERT
        assertEquals("greet(String, int)", pattern.text());
    }
}
