package net.netzgut.eclipse.mcp.internal.tools.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// The code `extract_code` names, found in a source by lines and text.
@NullMarked
class CodeRangeTest {

    private static final String SOURCE = """
        class A {
            int f(int a, int b) {
                int sum = a + b;
                return sum
                    * 2;
            }
            int g(int a, int b) { return a + b; }
        }
        """;

    @Test
    void shouldFindAnExpressionOnOneLine() throws ToolFailure {
        // ACT
        CodeRange range = CodeRange.find(SOURCE, 3, 3, "a + b");

        // ASSERT
        assertEquals("a + b", text(range));
        assertEquals(SOURCE.indexOf("a + b"), range.offset());
    }

    @Test
    void shouldMatchCodeOverSeveralLinesGivenOnOne() throws ToolFailure {
        // ACT
        CodeRange range = CodeRange.find(SOURCE, 4, 5, "return sum * 2;");

        // ASSERT
        assertEquals("return sum\n            * 2;", text(range));
    }

    @Test
    void shouldIgnoreLeadingAndTrailingWhitespaceAndMatchAnyRun() throws ToolFailure {
        // ACT
        CodeRange range = CodeRange.find(SOURCE, 3, 3, "  int   sum =\ta + b;\n");

        // ASSERT
        assertEquals("int sum = a + b;", text(range));
    }

    @Test
    void shouldSearchOnlyWithinTheLines() throws ToolFailure {
        // ACT
        CodeRange range = CodeRange.find(SOURCE, 7, 7, "a + b");

        // ASSERT
        assertEquals(SOURCE.lastIndexOf("a + b"), range.offset());
    }

    @Test
    void shouldReadWindowsLineBreaks() throws ToolFailure {
        // ARRANGE
        String source = SOURCE.replace("\n", "\r\n");

        // ACT
        CodeRange range = CodeRange.find(source, 4, 5, "return sum * 2;");

        // ASSERT
        assertEquals("return sum\r\n            * 2;", source.substring(range.offset(), range.offset() + range.length()));
    }

    @Test
    void shouldNotMatchInsideAnIdentifier() throws ToolFailure {
        // ARRANGE
        String source = "int discount = count + 1;\n";

        // ACT
        CodeRange range = CodeRange.find(source, 1, 1, "count");

        // ASSERT
        assertEquals(source.indexOf(" count") + 1, range.offset());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|',
               value = { "call(a, b);|call(a,b)", //
                         "call(a,b);|call( a , b )",
                         "x = y+1;|y + 1",
                         "x = y + 1;|y+1",
                         "list.get(0).size();|list . get ( 0 ) . size()" })
    void shouldMatchWithOrWithoutWhitespaceNextToPunctuation(String source, String text) throws ToolFailure {
        // ACT
        CodeRange range = CodeRange.find(source, 1, 1, text);

        // ASSERT
        assertEquals(text.replace(" ", ""),
                     source.substring(range.offset(), range.offset() + range.length()).replace(" ", ""));
    }

    @Test
    void shouldKeepTwoOperatorsApartThatTheTextSeparates() {
        // ACT
        ToolFailure failure = assertThrows(ToolFailure.class, () -> CodeRange.find("x = a++ + b;\n", 1, 1, "a + + b"));

        // ASSERT
        assertTrue(failure.getMessage().startsWith("The text is not in lines 1 to 1."), failure.getMessage());
    }

    @Test
    void shouldRefuseMissingTextWithTheLinesAsTheyAre() {
        // ACT
        ToolFailure failure = assertThrows(ToolFailure.class, () -> CodeRange.find(SOURCE, 2, 3, "a * b"));

        // ASSERT
        assertEquals("The text is not in lines 2 to 3. The lines are now:\n"
                     + "2:     int f(int a, int b) {\n"
                     + "3:         int sum = a + b;",
                     failure.getMessage());
    }

    @Test
    void shouldRefuseTextFoundTwice() {
        // ACT
        ToolFailure failure = assertThrows(ToolFailure.class, () -> CodeRange.find(SOURCE, 3, 7, "a + b"));

        // ASSERT
        assertTrue(failure.getMessage().startsWith("The text occurs more than once in lines 3 to 7."),
                   failure.getMessage());
    }

    @Test
    void shouldRefuseLinesBeyondTheEnd() {
        // ACT
        ToolFailure failure = assertThrows(ToolFailure.class, () -> CodeRange.find(SOURCE, 8, 9, "}"));

        // ASSERT
        assertEquals("The file has 8 lines; lines 8 to 9 are no range in it.", failure.getMessage());
    }

    @Test
    void shouldRefuseBlankText() {
        // ACT & ASSERT
        assertThrows(ToolFailure.class, () -> CodeRange.find(SOURCE, 1, 2, "  "));
    }

    private static String text(CodeRange range) {
        return SOURCE.substring(range.offset(), range.offset() + range.length());
    }
}
