package net.netzgut.eclipse.mcp.internal.eclipse.log;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class StackCutTest {

    private static final List<String> STACK = List.of("java.lang.IllegalStateException: outer",
                                                      "\tat a.A.one(A.java:1)",
                                                      "\tat a.A.two(A.java:2)",
                                                      "\tat a.A.three(A.java:3)",
                                                      "Caused by: java.io.IOException: inner",
                                                      "\tat b.B.one(B.java:1)",
                                                      "\tat b.B.two(B.java:2)",
                                                      "\t... 3 more");

    @Test
    void shouldKeepEveryThrowableAndCountTheCutFrames() {
        // ACT
        List<String> cut = StackCut.cut(STACK, 1);

        // ASSERT
        assertEquals(List.of("java.lang.IllegalStateException: outer",
                             "\tat a.A.one(A.java:1)",
                             "\t... 2 more frames",
                             "Caused by: java.io.IOException: inner",
                             "\tat b.B.one(B.java:1)",
                             "\t... 4 more frames"),
                     cut);
    }

    @Test
    void shouldKeepAStackWithinTheLimit() {
        // ACT
        List<String> cut = StackCut.cut(STACK, 20);

        // ASSERT
        assertEquals(STACK, cut);
    }

    @Test
    void shouldKeepOnlyTheThrowablesWithoutFrames() {
        // ACT
        List<String> cut = StackCut.cut(STACK, 0);

        // ASSERT
        assertEquals(List.of("java.lang.IllegalStateException: outer",
                             "\t... 3 more frames",
                             "Caused by: java.io.IOException: inner",
                             "\t... 5 more frames"),
                     cut);
    }
}
