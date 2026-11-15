package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class GlobsTest {

    @ParameterizedTest
    @CsvSource(textBlock = """
        App?        	| App1        | true
        App?         	| App         | false
        ?            	| ''          | false
        a?c          	| abc         | true
        *            	| ''          | true
        a*b*c        	| aXbYc       | true
        a*b*c        	| aXbY        | false
        *Server      	| My Server	  | true
        '  Server  ' 	| Server      | true
        """, delimiter = '|')
    void shouldMatch(String pattern, String name, boolean expected) {
        assertEquals(expected, Globs.matches(pattern, name));
    }

    @Test
    void shouldMatchAPathologicalPatternInLinearTime() {
        // ARRANGE
        String pattern = "a*".repeat(40) + "b";
        String name = "a".repeat(200);

        // ACT & ASSERT
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> assertFalse(Globs.matches(pattern, name)));
    }

    @Test
    void shouldMatchNothingWithAnEmptyList() {
        assertFalse(Globs.anyMatches(List.of(), "App"));
    }

    @Test
    void shouldMatchWhenAnyPatternMatches() {
        assertTrue(Globs.anyMatches(List.of("Other", "Ap*"), "App"));
    }
}
