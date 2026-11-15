package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

@NullMarked
class ListResultTest {

    private static final List<Integer> NUMBERS = IntStream.rangeClosed(1, 5).boxed().toList();
    private static final String        QUERY   = "find_types {\"pattern\":\"A\"}";

    @Nested
    class Paging {

        @Test
        void shouldWalkThroughAllPages() throws ToolFailure {
            // ARRANGE
            Page<Integer> first = Page.of(NUMBERS, null, QUERY, 2);
            Page<Integer> second = Page.of(NUMBERS, first.nextCursor(), QUERY, 2);

            // ACT
            Page<Integer> third = Page.of(NUMBERS, second.nextCursor(), QUERY, 2);

            // ASSERT
            assertEquals(List.of(1, 2), first.items());
            assertEquals(List.of(3, 4), second.items());
            assertEquals(List.of(5), third.items());
            assertNull(third.nextCursor());
        }

        @Test
        void shouldRejectAForeignCursor() {
            // ACT & ASSERT
            assertThrows(ToolFailure.class, () -> Page.of(NUMBERS, "bm9wZQ", QUERY, 2));
        }

        @Test
        void shouldRejectACursorOfAnotherQuery() throws ToolFailure {
            // ARRANGE
            String cursor = Page.of(NUMBERS, null, QUERY, 2).nextCursor();

            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class, () -> Page.of(NUMBERS, cursor, "find_types {\"pattern\":\"B\"}", 2));

            // ASSERT
            assertTrue(failure.getMessage().contains("another call"), failure.getMessage());
        }

        @Test
        void shouldGiveAnEmptyLastPageWhenTheListShrank() throws ToolFailure {
            // ARRANGE
            String cursor = Page.of(NUMBERS, null, QUERY, 4).nextCursor();

            // ACT
            Page<Integer> page = Page.of(NUMBERS.subList(0, 2), cursor, QUERY, 4);

            // ASSERT
            assertEquals(List.of(), page.items());
            assertTrue(page.shrunk());
            assertNull(page.nextCursor());
        }

        @Test
        void shouldRejectALimitBelowOne() {
            // ACT & ASSERT
            assertThrows(IllegalArgumentException.class, () -> Page.of(NUMBERS, null, QUERY, 0));
        }
    }

    @Nested
    class Build {

        @Test
        void shouldWriteSummaryItemsAndTheWayToContinue() throws ToolFailure {
            // ARRANGE
            Page<Integer> page = Page.of(NUMBERS, null, QUERY, 2);

            // ACT
            ToolResult result = result(page);

            // ASSERT
            assertEquals("""
                5 numbers
                n=1
                n=2
                Showing 1-2 of 5. Call again with cursor "%s" for more.""".formatted(page.nextCursor()), result.text());
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertEquals(JsonParser.parseString("[1,2]"), structured.get("numbers"));
            assertEquals(5, structured.get("total").getAsInt());
            assertEquals(page.nextCursor(), structured.get("nextCursor").getAsString());
        }

        @Test
        void shouldAddUnsavedFilesAndNotes() throws ToolFailure {
            // ARRANGE
            Page<Integer> page = Page.of(NUMBERS, null, QUERY, 100);

            // ACT
            ToolResult result = ListResult.of(page, "numbers") //
                                          .unsavedFiles(List.of("/workspace/a/A.java")) //
                                          .note("Paths are workspace paths.") //
                                          .build();

            // ASSERT
            JsonObject structured = assertInstanceOf(JsonObject.class, result.structuredContent());
            assertEquals(JsonParser.parseString("[\"/workspace/a/A.java\"]"), structured.get("unsavedFiles"));
            assertEquals(JsonParser.parseString("[\"Paths are workspace paths.\"]"), structured.get("notes"));
            assertFalse(structured.has("nextCursor"));
        }

        @Test
        void shouldDescribeTheStructuredContentInItsOutputSchema() {
            // ACT
            JsonObject schema = ListResult.outputSchema("numbers", "{\"type\":\"integer\"}");

            // ASSERT
            assertEquals(JsonParser.parseString("[\"numbers\",\"total\"]"), schema.get("required"));
        }
    }

    private static ToolResult result(Page<Integer> page) {
        return ListResult.of(page, "numbers") //
                         .summary(page.total() + " numbers") //
                         .line(n -> "n=" + n) //
                         .json(n -> (JsonElement) new JsonPrimitive(n)) //
                         .build();
    }
}
