package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class SourceLinesTest {

    @Test
    void shouldStartALineAfterEachKindOfLineBreak() {
        assertArrayEquals(new int[] { 0, 2, 5, 7 }, SourceLines.starts("a\nb\r\nc\rd"));
    }

    @ParameterizedTest
    @CsvSource({ "0,1", "1,1", "2,2", "4,2", "5,3", "100,4" })
    void shouldFindTheLineOfAnOffset(int offset, int line) {
        assertEquals(line, SourceLines.lineOf(new int[] { 0, 2, 5, 7 }, offset));
    }
}
