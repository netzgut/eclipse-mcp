package net.netzgut.eclipse.mcp.internal.activity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.Exchange;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;

/// The server's recent activity, in memory: the last [#CAPACITY] tool calls and the clients seen lately.
///
/// Listeners run on the request's thread after every change; a UI listener hands the update to its own thread.
@NullMarked
public final class ActivityLog implements McpServer.Observer {

    /// How many tool calls are kept.
    public static final int CAPACITY = 500;

    /// A client counts as recent this long after its last request ended.
    public static final Duration RECENT = Duration.ofMinutes(10);

    /// Arguments are cut to this many characters.
    static final int MAX_ARGUMENTS = 500;

    static final String UNKNOWN_CLIENT = "unknown client";

    /// One tool call.
    ///
    /// @param arguments the arguments as compact JSON, cut at [#MAX_ARGUMENTS] characters
    /// @param summary the first line of the result or the error
    public record Call(Instant time,
                       String client,
                       String tool,
                       String arguments,
                       Duration duration,
                       Exchange.Outcome outcome,
                       String summary) {
    }

    private final Clock                clock;
    private final Deque<Call>          calls     = new ArrayDeque<>();
    private final Map<String, Instant> clients   = new HashMap<>();
    private final List<Runnable>       listeners = new CopyOnWriteArrayList<>();

    public ActivityLog() {
        this(Clock.systemUTC());
    }

    ActivityLog(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void answered(Exchange exchange) {
        String client = client(exchange.meta().clientInfo());

        synchronized (this) {
            Instant ended = exchange.started().plus(exchange.duration());
            this.clients.merge(client, //
                               ended,
                               (seen, now) -> now.isAfter(seen) ? now : seen);

            String tool = exchange.tool();
            if (tool != null) {
                JsonObject given = exchange.arguments();
                String arguments = given != null ? cut(given.toString()) //
                                                 : "{}";

                this.calls.addFirst(new Call(exchange.started(),
                                             client,
                                             tool,
                                             arguments,
                                             exchange.duration(),
                                             exchange.outcome(),
                                             exchange.summary()));

                while (this.calls.size() > CAPACITY) {
                    this.calls.removeLast();
                }
            }
        }

        this.listeners.forEach(Runnable::run);
    }

    /// The kept tool calls, newest first.
    public synchronized List<Call> calls() {
        return List.copyOf(this.calls);
    }

    /// The clients seen within [#RECENT], most recent first, such as `claude-code 2.1.316`.
    public synchronized List<String> recentClients() {
        Instant since = this.clock.instant() //
                                  .minus(RECENT);

        List<Map.Entry<String, Instant>> recent = new ArrayList<>();
        for (var entry : this.clients.entrySet()) {
            if (entry.getValue().isAfter(since)) {
                recent.add(entry);
            }
        }

        return recent.stream() //
                     .sorted(Map.Entry.<String, Instant> comparingByValue(Comparator.reverseOrder()))
                     .map(Map.Entry::getKey) //
                     .toList();
    }

    /// Forgets every call and client.
    public void clear() {
        synchronized (this) {
            this.calls.clear();
            this.clients.clear();
        }

        this.listeners.forEach(Runnable::run);
    }

    public void addListener(Runnable listener) {
        this.listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        this.listeners.remove(listener);
    }

    private static String client(@Nullable Implementation info) {
        if (info == null) {
            return UNKNOWN_CLIENT;
        }
        return info.name() + " " + info.version();
    }

    private static String cut(String text) {
        if (text.length() <= MAX_ARGUMENTS) {
            return text;
        }
        return text.substring(0, MAX_ARGUMENTS) + "...";
    }
}
