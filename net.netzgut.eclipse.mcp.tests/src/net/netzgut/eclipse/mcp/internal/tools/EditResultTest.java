package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.paths.Location;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

@NullMarked
class EditResultTest {

    @Test
    void shouldShowSmallDiffsInFull() {
        // ARRANGE
        EditResult.FileDiff diff = fileDiff("/p/A.java", 1, 3);

        // ACT
        ToolResult result = EditResult.of("Done.", List.of(diff), List.of("A note"));

        // ASSERT
        assertEquals("Done.\n" + diff.diff().text() + "A note", result.text());
    }

    @Test
    void shouldCutOnlyAtHunkBoundaries() {
        // ARRANGE: hunks of about 147 lines each, so the third one crosses the limit of 400
        EditResult.FileDiff diff = fileDiff("/p/A.java", 4, 70);

        // ACT
        ToolResult result = EditResult.of("Done.", List.of(diff), List.of());

        // ASSERT
        String text = result.text();
        assertEquals(2, text.lines().filter(line -> line.startsWith("@@")).count(), text);
        String last = text.lines().toList().getLast();
        assertEquals("Not shown here, but in the structured content: /p/A.java (280 more changed lines).", last);
    }

    @Test
    void shouldNameEveryFileItDoesNotShow() {
        // ARRANGE
        EditResult.FileDiff big = fileDiff("/p/A.java", 1, 450);
        EditResult.FileDiff small = fileDiff("/p/B.java", 1, 2);

        // ACT
        ToolResult result = EditResult.of("Done.", List.of(big, small), List.of());

        // ASSERT
        assertEquals("Done.\nNot shown here, but in the structured content: /p/A.java (900 changed lines), "
                     + "/p/B.java (4 changed lines).",
                     result.text());
    }

    @Test
    void shouldKeepEveryDiffInTheStructuredContent() {
        // ARRANGE
        EditResult.FileDiff big = fileDiff("/p/A.java", 1, 450);

        // ACT
        ToolResult result = EditResult.of("Done.", List.of(big), List.of());

        // ASSERT
        JsonObject json = assertInstanceOf(JsonObject.class, result.structuredContent());
        assertEquals(big.diff().text(),
                     json.getAsJsonArray("files").get(0).getAsJsonObject().get("diff").getAsString());
        assertEquals(900, json.get("changedLines").getAsInt());
        assertTrue(result.text().contains("A.java"));
    }

    /// A diff with `hunks` hunks, each replacing `size` lines, far enough apart to stay separate.
    private static EditResult.FileDiff fileDiff(String path, int hunks, int size) {
        StringBuilder before = new StringBuilder();
        StringBuilder after = new StringBuilder();
        for (int hunk = 0; hunk < hunks; hunk++) {
            for (int i = 0; i < size; i++) {
                before.append("line ").append(hunk).append(' ').append(i).append('\n');
                after.append("line ").append(hunk).append(' ').append(i).append(" x\n");
            }

            for (int i = 0; i < 10; i++) {
                before.append("gap\n");
                after.append("gap\n");
            }
        }

        return new EditResult.FileDiff(Location.of(path),
                                       UnifiedDiff.of(path, //
                                                      path,
                                                      before.toString(),
                                                      after.toString()));
    }
}
