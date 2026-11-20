package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class SteppingTest {

    @ParameterizedTest(name = "{0} against {1}")
    @CsvSource(textBlock = """
        sun.misc.Unsafe,            sun.*,                 true
        java.lang.ClassLoader,      java.lang.ClassLoader, true
        java.lang.ClassLoaderX,     java.lang.ClassLoader, false
        com.x.sun.Thing,            sun.*,                 false
        app.Outer$Inner,            app.Outer$*,           true
        app.Other,                  app.Outer$*,           false
        """)
    void shouldMatchAStepFilter(String type, String filter, boolean matches) {
        // ACT
        boolean result = Stepping.matches(type, new String[] { filter });

        // ASSERT
        assertEquals(matches, result);
    }
}
