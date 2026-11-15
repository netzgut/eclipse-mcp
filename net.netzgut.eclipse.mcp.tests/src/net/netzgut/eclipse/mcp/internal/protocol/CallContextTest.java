package net.netzgut.eclipse.mcp.internal.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

@NullMarked
class CallContextTest {

    private final List<JsonObject> sent = new ArrayList<>();

    @Test
    void shouldSendNothingWithoutAProgressToken() {
        // ARRANGE
        CallContext context = context(null);

        // ACT
        context.progress(1, null, null);

        // ASSERT
        assertTrue(this.sent.isEmpty());
    }

    @Test
    void shouldSendAProgressNotification() {
        // ARRANGE
        CallContext context = context(new JsonPrimitive("p-1"));

        // ACT
        context.progress(2, 10.0, "Building a");

        // ASSERT
        assertEquals(List.of(JsonParser.parseString("""
            {"jsonrpc":"2.0","method":"notifications/progress",
             "params":{"progressToken":"p-1","progress":2.0,"total":10.0,"message":"Building a"}}
            """)), this.sent);
    }

    @Test
    void shouldDropProgressThatDoesNotIncrease() {
        // ARRANGE
        CallContext context = context(new JsonPrimitive(7));

        // ACT
        context.progress(3, null, null);
        context.progress(3, null, null);
        context.progress(2, null, null);
        context.progress(4, null, null);

        // ASSERT
        List<Double> values = this.sent.stream() //
                                       .map(n -> n.getAsJsonObject("params").get("progress").getAsDouble()) //
                                       .toList();
        assertEquals(List.of(3.0, 4.0), values);
    }

    @Test
    void shouldAskTheCancellationSupplier() {
        // ARRANGE
        RequestMeta meta = new RequestMeta("2026-07-28", new JsonObject(), null, null);
        CallContext context = CallContext.of(meta, this.sent::add, () -> true);

        // ACT
        boolean cancelled = context.isCancelled();

        // ASSERT
        assertTrue(cancelled);
    }

    private CallContext context(@Nullable JsonPrimitive token) {
        RequestMeta meta = new RequestMeta("2026-07-28", new JsonObject(), null, token);
        return CallContext.of(meta, this.sent::add, () -> false);
    }
}
