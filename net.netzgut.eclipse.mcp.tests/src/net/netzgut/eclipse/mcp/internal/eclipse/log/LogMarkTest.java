package net.netzgut.eclipse.mcp.internal.eclipse.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@NullMarked
class LogMarkTest {

    private static final byte[] FILE = "!SESSION 2026-11-30 09:00:00.000\n!ENTRY org.a 4 0\n".getBytes(StandardCharsets.UTF_8);

    @Test
    void shouldSurviveATokenRoundTrip() {
        // ARRANGE
        LogMark mark = LogMark.at(FILE.length, FILE);

        // ACT
        LogMark decoded = LogMark.decode(mark.token());

        // ASSERT
        assertEquals(mark, decoded);
    }

    @ParameterizedTest
    @ValueSource(strings = { "nonsense", "djI6MTI6MzQ", "djE6LTE6MA", "djE6YTpi" })
    void shouldRefuseAForeignToken(String token) {
        // ACT
        LogMark decoded = LogMark.decode(token);

        // ASSERT
        assertNull(decoded);
    }

    @Test
    void shouldFitAFileThatGrew() {
        // ARRANGE
        LogMark mark = LogMark.at(10, FILE);

        // ACT
        boolean fits = mark.fits(FILE.length, FILE);

        // ASSERT
        assertTrue(fits);
    }

    @Test
    void shouldNotFitARotatedFile() {
        // ARRANGE
        LogMark mark = LogMark.at(FILE.length, FILE);
        byte[] rotated = "!SESSION 2026-12-01 08:00:00.000\n!ENTRY org.a 4 0\n".getBytes(StandardCharsets.UTF_8);

        // ACT
        boolean fits = mark.fits(rotated.length, rotated);

        // ASSERT
        assertFalse(fits);
    }

    @Test
    void shouldNotFitAShorterFile() {
        // ARRANGE
        LogMark mark = LogMark.at(FILE.length, FILE);

        // ACT
        boolean fits = mark.fits(FILE.length - 1, FILE);

        // ASSERT
        assertFalse(fits);
    }

    @Test
    void shouldFitAnyFileAtTheStart() {
        // ACT
        boolean fits = LogMark.START.fits(FILE.length, FILE);

        // ASSERT
        assertTrue(fits);
    }

    @Test
    void shouldUseUrlSafeTokens() {
        // ARRANGE
        LogMark mark = new LogMark(Long.MAX_VALUE, 0xFFFF_FFFFL);

        // ACT
        String token = mark.token();

        // ASSERT
        assertEquals("v1:" + Long.MAX_VALUE + ":4294967295",
                     new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8));
        assertTrue(token.matches("[A-Za-z0-9_-]+"), token);
    }
}
