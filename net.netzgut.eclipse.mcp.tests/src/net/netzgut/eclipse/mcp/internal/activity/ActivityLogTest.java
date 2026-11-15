package net.netzgut.eclipse.mcp.internal.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.Exchange;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;

@NullMarked
class ActivityLogTest {

    private static final Instant NOW = Instant.parse("2026-11-14T10:00:00Z");

    private final ActivityLog log = new ActivityLog(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void shouldRecordAToolCallWithItsClient() {
        // ACT
        this.log.answered(exchange(NOW, "claude-code", "get_problems", "{\"path\":\"/p\"}"));

        // ASSERT
        ActivityLog.Call call = this.log.calls().getFirst();
        assertEquals("claude-code 2.1", call.client());
        assertEquals("get_problems", call.tool());
        assertEquals("{\"path\":\"/p\"}", call.arguments());
    }

    @Test
    void shouldRecordOnlyTheClientOfAList() {
        // ACT
        this.log.answered(exchange(NOW, "claude-code", null, null));

        // ASSERT
        assertTrue(this.log.calls().isEmpty());
        assertEquals(List.of("claude-code 2.1"), this.log.recentClients());
    }

    @Test
    void shouldListRecentClientsNewestFirst() {
        // ARRANGE
        this.log.answered(exchange(NOW.minusSeconds(60), "older", null, null));
        this.log.answered(exchange(NOW.minusSeconds(10), "newer", null, null));
        this.log.answered(exchange(NOW.minus(ActivityLog.RECENT).minusSeconds(1), "gone", null, null));

        // ACT
        List<String> clients = this.log.recentClients();

        // ASSERT
        assertEquals(List.of("newer 2.1", "older 2.1"), clients);
    }

    @Test
    void shouldCountALongCallFromItsEnd() {
        // ARRANGE: started before the recent window, ended within it
        Instant started = NOW.minus(ActivityLog.RECENT).minusSeconds(60);
        RequestMeta meta = new RequestMeta(Protocol.VERSION, new JsonObject(), new Implementation("slow", "2.1"), null);
        this.log.answered(new Exchange(started,
                                       meta,
                                       "tools/call",
                                       "build",
                                       new JsonObject(),
                                       Duration.ofMinutes(5),
                                       Exchange.Outcome.OK,
                                       ""));

        // ACT
        List<String> clients = this.log.recentClients();

        // ASSERT
        assertEquals(List.of("slow 2.1"), clients);
    }

    @Test
    void shouldKeepTheLatestSightingOfAClient() {
        // ARRANGE
        this.log.answered(exchange(NOW.minusSeconds(10), "client", null, null));
        this.log.answered(exchange(NOW.minus(ActivityLog.RECENT).minusSeconds(60), "client", null, null));

        // ACT
        List<String> clients = this.log.recentClients();

        // ASSERT
        assertEquals(List.of("client 2.1"), clients);
    }

    @Test
    void shouldKeepTheNewestCalls() {
        // ARRANGE
        for (int i = 0; i <= ActivityLog.CAPACITY; i++) {
            this.log.answered(exchange(NOW, "c", "tool" + i, null));
        }

        // ACT
        List<ActivityLog.Call> calls = this.log.calls();

        // ASSERT
        assertEquals(ActivityLog.CAPACITY, calls.size());
        assertEquals("tool" + ActivityLog.CAPACITY, calls.getFirst().tool());
    }

    @Test
    void shouldCutLongArguments() {
        // ACT
        this.log.answered(exchange(NOW, "c", "t", "{\"text\":\"" + "x".repeat(1000) + "\"}"));

        // ASSERT
        assertEquals(ActivityLog.MAX_ARGUMENTS + 3, this.log.calls().getFirst().arguments().length());
    }

    @Test
    void shouldNotifyListeners() {
        // ARRANGE
        AtomicInteger notified = new AtomicInteger();
        this.log.addListener(notified::incrementAndGet);

        // ACT
        this.log.answered(exchange(NOW, "c", "t", null));
        this.log.clear();

        // ASSERT
        assertEquals(2, notified.get());
    }

    private static Exchange exchange(Instant started,
                                     String client,
                                     @Nullable String tool,
                                     @Nullable String arguments) {
        RequestMeta meta = new RequestMeta(Protocol.VERSION, new JsonObject(), new Implementation(client, "2.1"), null);
        JsonObject argumentsJson = null;
        if (arguments != null) {
            argumentsJson = JsonParser.parseString(arguments).getAsJsonObject();
        }
        String method = "tools/list";
        if (tool != null) {
            method = "tools/call";
        }
        return new Exchange(started, meta, method, tool, argumentsJson, Duration.ofMillis(5), Exchange.Outcome.OK, "");
    }
}
