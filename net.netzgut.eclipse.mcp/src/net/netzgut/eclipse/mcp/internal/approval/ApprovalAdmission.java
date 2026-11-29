package net.netzgut.eclipse.mcp.internal.approval;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.Admission;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Caller;

/// Lets a tool call or resource read run only for a client the user approved, while the setting is on.
///
/// A call of an unknown client waits for the user's answer, at most [#DEFAULT_WAIT], and reports progress meanwhile.
@NullMarked
public final class ApprovalAdmission implements Admission {

    /// How long a call waits for the user's answer. Claude Code ends an HTTP request after 60 seconds by default, so
    /// the refusal with its retry hint arrives before that.
    public static final Duration DEFAULT_WAIT = Duration.ofSeconds(45);

    /// How often a waiting call reports progress.
    static final Duration PROGRESS_INTERVAL = Duration.ofSeconds(5);

    /// How many calls of one client may wait for an answer at once. Each holds a thread of the HTTP server.
    static final int MAX_WAITING_PER_CLIENT = 4;

    /// How many calls may wait for an answer at once, of all clients together.
    static final int MAX_WAITING = 8;

    private static final long POLL_MILLIS = 100;

    private final ClientApprovals                        approvals;
    private final BooleanSupplier                        enabled;
    private final Duration                               wait;
    private final int                                    perClient;
    private final int                                    total;
    private final Map<ClientApprovals.Client, Integer>   waiting = new HashMap<>();
    private int                                          waitingTotal;

    /// @param enabled whether the setting is on, asked on every call
    public ApprovalAdmission(ClientApprovals approvals, //
                             BooleanSupplier enabled) {
        this(approvals, enabled, DEFAULT_WAIT);
    }

    ApprovalAdmission(ClientApprovals approvals, //
                      BooleanSupplier enabled,
                      Duration wait) {
        this(approvals, enabled, wait, MAX_WAITING_PER_CLIENT, MAX_WAITING);
    }

    ApprovalAdmission(ClientApprovals approvals, //
                      BooleanSupplier enabled,
                      Duration wait,
                      int perClient,
                      int total) {
        this.approvals = approvals;
        this.enabled = enabled;
        this.wait = wait;
        this.perClient = perClient;
        this.total = total;
    }

    @Override
    public @Nullable String refusal(Caller caller, //
                                    String target,
                                    CallContext context) {
        if (this.enabled.getAsBoolean() == false) {
            return null;
        }

        return switch (this.approvals.ask(caller, target)) {
            case ClientApprovals.State.Approved _ -> null;
            case ClientApprovals.State.Denied _ -> denied(caller);
            case ClientApprovals.State.Unavailable _ -> ("%s needs approval in Eclipse, but Eclipse runs without a "
                                                         + "workbench.").formatted(caller.name());
            case ClientApprovals.State.Busy _ -> ("Eclipse asks about %d other clients already, so %s was not asked. "
                                                  + "Ask the user to answer those dialogs in Eclipse, then retry the "
                                                  + "call.").formatted(ClientApprovals.MAX_OPEN, caller.name());
            case ClientApprovals.State.Pending(var answer) -> awaitWithin(answer, caller, context);
        };
    }

    /// Waits for the answer, unless too many calls wait already: each holds a thread of the HTTP server.
    private @Nullable String awaitWithin(CompletableFuture<ClientApprovals.Answer> answer, //
                                         Caller caller,
                                         CallContext context) {
        ClientApprovals.Client client = ClientApprovals.Client.of(caller);
        synchronized (this) {
            int mine = this.waiting.getOrDefault(client, 0);
            if (mine >= this.perClient || this.waitingTotal >= this.total) {
                return ("Approval for %s is pending in Eclipse, and another call already waits for it. Ask the user "
                        + "to answer the dialog in Eclipse, then retry the call.").formatted(caller.name());
            }

            this.waiting.put(client, mine + 1);
            this.waitingTotal++;
        }

        try {
            return await(answer, caller, context);
        }
        finally {
            synchronized (this) {
                this.waiting.computeIfPresent(client, (_, count) -> count > 1 ? count - 1 : null);
                this.waitingTotal--;
            }
        }
    }

    private @Nullable String await(CompletableFuture<ClientApprovals.Answer> answer, //
                                   Caller caller,
                                   CallContext context) {
        long start = System.nanoTime();
        long deadline = start + this.wait.toNanos();
        long nextProgress = start;

        while (System.nanoTime() < deadline && context.isCancelled() == false) {
            long now = System.nanoTime();
            if (now >= nextProgress) {
                context.progress(Duration.ofNanos(now - start).toSeconds(),
                                 null,
                                 "Waiting for approval of %s in Eclipse".formatted(caller.name()));
                nextProgress = now + PROGRESS_INTERVAL.toNanos();
            }

            try {
                return switch (answer.get(POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                    case ALLOW -> null;
                    case DENY -> denied(caller);
                    case CLEARED, DISMISSED -> pending(caller);
                };
            }
            catch (TimeoutException _) {
                // Check the deadline and the client again
            }
            catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return pending(caller);
            }
            catch (ExecutionException _) {
                return pending(caller);
            }
        }

        return pending(caller);
    }

    private static String denied(Caller caller) {
        return ("%s was denied in Eclipse until Eclipse closes. Do not retry. The user can lift the denial in the MCP "
                + "Activity view.").formatted(caller.name());
    }

    private static String pending(Caller caller) {
        return ("Approval for %s is pending in Eclipse. Ask the user to answer the dialog in Eclipse, then retry the "
                + "call.").formatted(caller.name());
    }
}
