package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@NullMarked
class UnifiedDiffTest {

    @Test
    void shouldBeEmptyForEqualTexts() {
        assertTrue(UnifiedDiff.of("a", //
                                  "a",
                                  "x\ny\n",
                                  "x\ny\n")
                              .isEmpty());
    }

    @Test
    void shouldShowAChangedLineWithContext() {
        // ARRANGE
        String before = "1\n2\n3\n4\n5\n6\n7\n8\n";
        String after = "1\n2\n3\n4\nfive\n6\n7\n8\n";

        // ACT
        String diff = UnifiedDiff.of("/p/A.java", //
                                     "/p/A.java",
                                     before,
                                     after)
                                 .text();

        // ASSERT
        assertEquals("""
            --- /p/A.java
            +++ /p/A.java
            @@ -2,7 +2,7 @@
             2
             3
             4
            -5
            +five
             6
             7
             8
            """, diff);
    }

    @Test
    void shouldSplitDistantChangesIntoHunks() {
        // ARRANGE
        StringBuilder before = new StringBuilder();
        for (int i = 1; i <= 20; i++) {
            before.append(i).append('\n');
        }
        String after = before.toString().replace("2\n", "two\n").replace("18\n", "eighteen\n");

        // ACT
        UnifiedDiff.Diff diff = UnifiedDiff.of("a", //
                                               "a",
                                               before.toString(),
                                               after);

        // ASSERT
        assertEquals(2, diff.hunks().size(), diff.text());
        assertEquals(2,
                     diff.text().lines() //
                         .filter(line -> line.startsWith("@@")) //
                         .count(),
                     diff.text());
    }

    @Test
    void shouldShowAnAddedImport() {
        // ACT
        String diff = UnifiedDiff.of("a",
                                     "a",
                                     "package p;\n\nclass A {}\n",
                                     "package p;\n\nimport java.util.List;\n\nclass A {}\n")
                                 .text();

        // ASSERT
        assertEquals("""
            --- a
            +++ a
            @@ -1,3 +1,5 @@
             package p;
            \s
            +import java.util.List;
            +
             class A {}
            """, diff);
    }

    @Test
    void shouldShowANewFile() {
        assertEquals("--- a\n+++ a\n@@ -0,0 +1,2 @@\n+x\n+y\n",
                     UnifiedDiff.of("a", //
                                    "a",
                                    "",
                                    "x\ny\n")
                                .text());
    }

    @Test
    void shouldShowAMoveWithoutChangesAsHeadersOnly() {
        // ACT
        UnifiedDiff.Diff diff = UnifiedDiff.of("a", //
                                               "b",
                                               "x\n",
                                               "x\n");

        // ASSERT
        assertEquals("--- a\n+++ b\n", diff.text());
        assertEquals(0, diff.changedLines());
    }

    @Nested
    class ChangedLines {

        @Test
        void shouldCountAddedAndRemovedLines() {
            assertEquals(2,
                         UnifiedDiff.of("a", //
                                        "b",
                                        "x\n",
                                        "y\n")
                                    .changedLines());
        }

        @Test
        void shouldCountLinesThatLookLikeHeaders() {
            // ACT
            UnifiedDiff.Diff diff = UnifiedDiff.of("a", //
                                                   "a",
                                                   "-- x\n++ y\n",
                                                   "z\n");

            // ASSERT
            assertEquals(3, diff.changedLines(), diff.text());
        }

        @Test
        void shouldCountPerHunk() {
            // ARRANGE
            String before = "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n11\n12\n13\n14\n15\n16\n17\n18\n19\n20\n";
            String after = before.replace("\n2\n", "\ntwo\n") //
                                 .replace("18\n", "eighteen\n") //
                                 .replace("19\n", "");

            // ACT
            UnifiedDiff.Diff diff = UnifiedDiff.of("a", //
                                                   "a",
                                                   before,
                                                   after);

            // ASSERT
            assertEquals(2, diff.hunks().get(0).changedLines());
            assertEquals(3, diff.hunks().get(1).changedLines());
            assertEquals(5, diff.changedLines());
        }
    }

    @Nested
    class LineEndings {

        @Test
        void shouldShowAChangeFromLfToCrlf() {
            // ACT
            String diff = UnifiedDiff.of("a", //
                                         "a",
                                         "x\ny\n",
                                         "x\r\ny\n")
                                     .text();

            // ASSERT
            assertEquals("--- a\n+++ a\n@@ -1,2 +1,2 @@\n-x\n+x\r\n y\n", diff);
        }

        @Test
        void shouldKeepCrlfLinesUnchangedWhenOnlyTextChanges() {
            // ACT
            String diff = UnifiedDiff.of("a", //
                                         "a",
                                         "x\r\ny\r\n",
                                         "x\r\nz\r\n")
                                     .text();

            // ASSERT
            assertEquals("--- a\n+++ a\n@@ -1,2 +1,2 @@\n x\r\n-y\r\n+z\r\n", diff);
        }

        @Test
        void shouldMarkAMissingFinalNewlineBefore() {
            // ACT
            String diff = UnifiedDiff.of("a", //
                                         "a",
                                         "x\ny",
                                         "x\ny\n")
                                     .text();

            // ASSERT
            assertEquals("--- a\n+++ a\n@@ -1,2 +1,2 @@\n x\n-y\n\\ No newline at end of file\n+y\n", diff);
        }

        @Test
        void shouldMarkAMissingFinalNewlineAfter() {
            // ACT
            String diff = UnifiedDiff.of("a", //
                                         "a",
                                         "x\ny\n",
                                         "x\ny")
                                     .text();

            // ASSERT
            assertEquals("--- a\n+++ a\n@@ -1,2 +1,2 @@\n x\n-y\n+y\n\\ No newline at end of file\n", diff);
        }

        @Test
        void shouldMarkAnUnchangedLastLineWithoutNewline() {
            // ACT
            String diff = UnifiedDiff.of("a", //
                                         "a",
                                         "x\ny",
                                         "z\ny")
                                     .text();

            // ASSERT
            assertEquals("--- a\n+++ a\n@@ -1,2 +1,2 @@\n-x\n+z\n y\n\\ No newline at end of file\n", diff);
        }
    }
}
