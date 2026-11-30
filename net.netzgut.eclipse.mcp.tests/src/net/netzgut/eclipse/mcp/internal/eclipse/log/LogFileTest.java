package net.netzgut.eclipse.mcp.internal.eclipse.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@NullMarked
class LogFileTest {

    private final Path log;

    LogFileTest(@TempDir Path directory) {
        this.log = directory.resolve(".log");
    }

    @Test
    void shouldReadAMissingFileAsEmpty() throws IOException {
        // ACT
        LogFile.Read read = LogFile.read(this.log, null);

        // ASSERT
        assertEquals("", read.text());
        assertEquals(LogMark.START, read.end());
        assertNull(read.note());
    }

    @Test
    void shouldReadFromAMark() throws IOException {
        // ARRANGE
        Files.writeString(this.log, "first\n", StandardCharsets.UTF_8);
        LogMark mark = LogFile.read(this.log, null).end();
        Files.writeString(this.log, "second\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        // ACT
        LogFile.Read read = LogFile.read(this.log, mark);

        // ASSERT
        assertEquals("second\n", read.text());
        assertNull(read.note());
    }

    @Test
    void shouldReadFromTheStartWhenTheMarkDoesNotFit() throws IOException {
        // ARRANGE
        Files.writeString(this.log, "old session\n", StandardCharsets.UTF_8);
        LogMark mark = LogFile.read(this.log, null).end();
        Files.writeString(this.log, "new session, longer than before\n", StandardCharsets.UTF_8);

        // ACT
        LogFile.Read read = LogFile.read(this.log, mark);

        // ASSERT
        assertEquals("new session, longer than before\n", read.text());
        String note = read.note();
        assertNotNull(note);
        assertTrue(note.contains("rotated or emptied"), note);
    }
}
