package net.netzgut.eclipse.mcp.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.stream.IntStream;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

@NullMarked
class CallTimingsTest {

    @Test
    void shouldCountEveryChangeButListOnlyTheFirst() {
        // ARRANGE
        List<String> changes = IntStream.range(0, 25).mapToObj(i -> "refresh /p/F" + i + ".txt added").toList();
        CallTimings.begin();

        // ACT
        CallTimings.changed(changes, 30);
        JsonObject json = CallTimings.end(0);

        // ASSERT
        assertEquals(30, json.get("changeCount").getAsInt());
        assertEquals(CallTimings.MAX_CHANGES, json.getAsJsonArray("changes").size());
        assertEquals("refresh /p/F0.txt added", json.getAsJsonArray("changes").get(0).getAsString());
    }

    @Test
    void shouldLeaveOutChangesWhenThereWereNone() {
        // ARRANGE
        CallTimings.begin();

        // ACT
        JsonObject json = CallTimings.end(0);

        // ASSERT
        assertFalse(json.has("changes"));
        assertFalse(json.has("changeCount"));
    }
}
