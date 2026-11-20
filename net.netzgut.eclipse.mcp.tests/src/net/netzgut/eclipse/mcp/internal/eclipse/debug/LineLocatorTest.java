package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;

import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class LineLocatorTest {

    /// Line numbers in the comments are the ones the tests use.
    private static final String SOURCE = """
        package app;                                   // 1
                                                       // 2
        public class Sample {                          // 3
                                                       // 4
            private int count;                         // 5
            private int start = 3;                     // 6
                                                       // 7
            public int run(int limit) {                // 8
                int total;                             // 9
                                                       // 10
                total = 0;                             // 11
                try {                                  // 12
                    total += limit;                    // 13
                } finally {                            // 14
                    this.count++;                      // 15
                }                                      // 16
                return total;                          // 17
            }                                          // 18
                                                       // 19
            public void tick() {                       // 20
                this.count++;                          // 21
            }                                          // 22
                                                       // 23
            Runnable task = () ->                      // 24
                this.count++;                          // 25
        }                                              // 26
        """;

    @ParameterizedTest(name = "line {0} -> {1}")
    @CsvSource(textBlock = """
        11, 11
        10, 11
        9,  11
        8,  11
        12, 13
        14, 15
        6,  6
        20, 21
        22, 22
        25, 25
        """)
    void shouldFindTheLineWithCode(int line, int expected) {
        // ARRANGE
        CompilationUnit unit = parse(SOURCE);

        // ACT
        LineLocator.Location location = LineLocator.codeLine(unit, line);

        // ASSERT
        assertEquals(expected, location == null ? -1 : location.line());
    }

    @ParameterizedTest(name = "line {0}")
    @CsvSource(textBlock = """
        1
        3
        5
        18
        26
        """)
    void shouldFindNoneOutsideCode(int line) {
        // ARRANGE
        CompilationUnit unit = parse(SOURCE);

        // ACT
        LineLocator.Location location = LineLocator.codeLine(unit, line);

        // ASSERT
        assertNull(location);
    }

    @Test
    void shouldPointAtTheStartOfTheCode() {
        // ARRANGE
        CompilationUnit unit = parse(SOURCE);

        // ACT
        LineLocator.Location location = LineLocator.codeLine(unit, 21);

        // ASSERT
        int expected = SOURCE.indexOf("this.count++;", SOURCE.indexOf("// 20"));
        assertEquals(expected, location == null ? -1 : location.offset());
    }

    private static CompilationUnit parse(String source) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(source.toCharArray());
        Map<String, String> options = JavaCore.getOptions();
        JavaCore.setComplianceOptions(JavaCore.latestSupportedJavaVersion(), options);
        parser.setCompilerOptions(options);
        return (CompilationUnit) parser.createAST(null);
    }
}
