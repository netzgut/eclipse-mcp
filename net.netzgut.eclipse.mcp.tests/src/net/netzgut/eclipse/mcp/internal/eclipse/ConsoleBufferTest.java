package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class ConsoleBufferTest {

    private final ConsoleBuffer buffer = new ConsoleBuffer();

    @Test
    void shouldReturnTheLastLines() {
        // ARRANGE
        this.buffer.append("a\nb\nc\n");

        // ACT
        ConsoleBuffer.Slice slice = this.buffer.read(null, 2);

        // ASSERT
        assertEquals(new ConsoleBuffer.Slice("b\nc\n", 2, 6, false, false, false), slice);
    }

    @Test
    void shouldReadFromAnOffsetAndSayWhereToContinue() {
        // ARRANGE
        this.buffer.append("a\nb\nc\n");

        // ACT
        ConsoleBuffer.Slice slice = this.buffer.read(2L, 1);

        // ASSERT
        assertEquals(new ConsoleBuffer.Slice("b\n", 2, 4, false, true, false), slice);
    }

    @Test
    void shouldReturnNothingAtTheEnd() {
        // ARRANGE
        this.buffer.append("a\n");

        // ACT
        ConsoleBuffer.Slice slice = this.buffer.read(2L, 10);

        // ASSERT
        assertEquals(new ConsoleBuffer.Slice("", 2, 2, false, false, false), slice);
    }

    @Test
    void shouldKeepOffsetsAfterDroppingOldOutput() {
        // ARRANGE
        this.buffer.append("x".repeat(ConsoleBuffer.CAPACITY));
        this.buffer.append("\nlast\n");

        // ACT
        ConsoleBuffer.Slice slice = this.buffer.read(0L, 1);

        // ASSERT
        assertTrue(slice.lostBefore());
        assertEquals(6, slice.offset());
        assertFalse(slice.text().isEmpty());
    }

    @Test
    void shouldIgnoreNullAndEmptyChunks() {
        // ACT
        this.buffer.append(null);
        this.buffer.append("");

        // ASSERT
        assertEquals(new ConsoleBuffer.Slice("", 0, 0, false, false, false), this.buffer.read(null, 10));
    }

    @Nested
    class Ring {

        @Test
        void shouldAppendInConstantTimeOnceFull() {
            // ARRANGE
            String chunk = "x".repeat(999) + "\n";

            // ACT & ASSERT
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                for (int i = 0; i < 20_000; i++) {
                    ConsoleBufferTest.this.buffer.append(chunk);
                }
            });
            assertEquals(20_000_000, ConsoleBufferTest.this.buffer.read(null, 1).nextOffset());
        }

        @Test
        void shouldSayWhenATailReadMissesDroppedOutput() {
            // ARRANGE
            ConsoleBuffer small = new ConsoleBuffer(10, 100);
            small.append("a\nb\nc\nd\ne\nf\n");

            // ACT
            ConsoleBuffer.Slice slice = small.read(null, 10);

            // ASSERT
            assertEquals(new ConsoleBuffer.Slice("b\nc\nd\ne\nf\n", 2, 12, true, false, false), slice);
        }

        @Test
        void shouldNotReportLossWhenTheTailIsComplete() {
            // ARRANGE
            ConsoleBuffer small = new ConsoleBuffer(10, 100);
            small.append("a\nb\nc\nd\ne\nf\n");

            // ACT
            ConsoleBuffer.Slice slice = small.read(null, 2);

            // ASSERT
            assertFalse(slice.lostBefore());
            assertEquals("e\nf\n", slice.text());
        }

        @Test
        void shouldKeepTheEndOfAChunkLargerThanTheCapacity() {
            // ARRANGE
            ConsoleBuffer small = new ConsoleBuffer(4, 100);
            small.append("ab");
            small.append("cdefgh");

            // ACT
            ConsoleBuffer.Slice slice = small.read(0L, 10);

            // ASSERT
            assertEquals(new ConsoleBuffer.Slice("efgh", 4, 8, true, false, false), slice);
        }
    }

    @Nested
    class Caps {

        @Test
        void shouldCapAReadFromAnOffset() {
            // ARRANGE
            ConsoleBuffer small = new ConsoleBuffer(100, 5);
            small.append("abcdefghij");

            // ACT
            ConsoleBuffer.Slice slice = small.read(0L, 10);

            // ASSERT
            assertEquals(new ConsoleBuffer.Slice("abcde", 0, 5, false, true, true), slice);
        }

        @Test
        void shouldCapATailRead() {
            // ARRANGE
            ConsoleBuffer small = new ConsoleBuffer(100, 5);
            small.append("abcdefghij");

            // ACT
            ConsoleBuffer.Slice slice = small.read(null, 1);

            // ASSERT
            assertEquals(new ConsoleBuffer.Slice("fghij", 5, 10, false, false, true), slice);
        }
    }

    @Nested
    class LineEnds {

        @ParameterizedTest
        @CsvSource(textBlock = """
            'a\\rb\\rc'      | c
            'a\\r\\nb\\r\\n'  | 'b\\r\\n'
            'a\\nb\\r'       | 'b\\r'
            """, delimiter = '|')
        void shouldEndALineAtEveryBreak(String output, String last) {
            // ARRANGE
            ConsoleBufferTest.this.buffer.append(unescape(output));

            // ACT
            ConsoleBuffer.Slice slice = ConsoleBufferTest.this.buffer.read(null, 1);

            // ASSERT
            assertEquals(unescape(last), slice.text());
        }

        @Test
        void shouldReadOneLineEndedByALoneCarriageReturn() {
            // ARRANGE
            ConsoleBufferTest.this.buffer.append("a\rb\rc");

            // ACT
            ConsoleBuffer.Slice slice = ConsoleBufferTest.this.buffer.read(0L, 1);

            // ASSERT
            assertEquals(new ConsoleBuffer.Slice("a\r", 0, 2, false, true, false), slice);
        }

        private static String unescape(String text) {
            return text.replace("\\r", "\r").replace("\\n", "\n");
        }
    }
}
