package net.netzgut.eclipse.mcp.internal.approval;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.Caller;

/// The clients the user approved or denied, and the questions still open, by client name.
///
/// It lives in memory only. A client without a state is unknown, and its first [#ask] shows a question. While a question
/// is shown, further calls of that client wait for the same answer.
@NullMarked
public final class ClientApprovals {

    /// How a question ended.
    public enum Answer {
        ALLOW,
        DENY,
        /// The list was cleared before an answer.
        CLEARED
    }

    /// What [#ask] found for a client.
    public sealed interface State {

        record Approved(Instant since) implements State {
        }

        record Denied(Instant since) implements State {
        }

        /// A question is open. `answer` completes when the user answers or the list is cleared.
        record Pending(CompletableFuture<Answer> answer) implements State {
        }

        /// No question could be shown.
        record Unavailable() implements State {
        }
    }

    /// An approved or denied client, for display.
    public record Entry(String name, //
                        boolean approved,
                        Instant since) {
    }

    /// An open question. `shown` is false after the user closed it without an answer.
    private static final class Question {

        private final CompletableFuture<Answer> answer = new CompletableFuture<>();
        private boolean                         shown;
    }

    private final Prompt                prompt;
    private final Clock                 clock;
    private final Map<String, State>    decided   = new LinkedHashMap<>();
    private final Map<String, Question> open      = new LinkedHashMap<>();
    private final List<Runnable>        listeners = new CopyOnWriteArrayList<>();

    public ClientApprovals(Prompt prompt) {
        this(prompt, Clock.systemUTC());
    }

    ClientApprovals(Prompt prompt, //
                    Clock clock) {
        this.prompt = prompt;
        this.clock = clock;
    }

    /// The state of the caller's client. Shows a question for an unknown client, or for one whose question was closed
    /// without an answer.
    ///
    /// @param target the tool or resource of the call, shown in the question
    public State ask(Caller caller, //
                     String target) {
        Question question;
        synchronized (this) {
            State known = this.decided.get(caller.name());
            if (known != null) {
                return known;
            }

            question = this.open.computeIfAbsent(caller.name(), _ -> new Question());
            if (question.shown) {
                return new State.Pending(question.answer);
            }

            question.shown = true;
        }

        boolean shown = this.prompt.show(new Prompt.Question(caller, target), responder(caller.name(), question));
        if (shown == false) {
            synchronized (this) {
                question.shown = false;
            }
            return new State.Unavailable();
        }

        return new State.Pending(question.answer);
    }

    /// Makes an approved client unknown, so its next call asks again.
    ///
    /// @return false when the client was not approved
    public boolean revoke(String name) {
        return forget(name, State.Approved.class);
    }

    /// Makes a denied client unknown, so its next call asks again.
    ///
    /// @return false when the client was not denied
    public boolean lift(String name) {
        return forget(name, State.Denied.class);
    }

    /// Forgets every client. Calls still waiting for an answer get [Answer#CLEARED].
    public void clear() {
        List<Question> questions;
        synchronized (this) {
            questions = new ArrayList<>(this.open.values());
            this.open.clear();
            this.decided.clear();
        }

        questions.forEach(question -> question.answer.complete(Answer.CLEARED));

        changed();
    }

    /// The approved and denied clients, in the order they were decided.
    public synchronized List<Entry> entries() {
        List<Entry> entries = new ArrayList<>();
        this.decided.forEach((name, state) -> {
            switch (state) {
                case State.Approved(Instant since) -> entries.add(new Entry(name, true, since));
                case State.Denied(Instant since) -> entries.add(new Entry(name, false, since));
                default -> {
                    // Only decisions are stored here
                }
            }
        });

        return List.copyOf(entries);
    }

    /// Runs `listener` after every change of [#entries].
    public void addListener(Runnable listener) {
        this.listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        this.listeners.remove(listener);
    }

    private boolean forget(String name, //
                           Class<? extends State> kind) {
        synchronized (this) {
            if (kind.isInstance(this.decided.get(name)) == false) {
                return false;
            }

            this.decided.remove(name);
        }

        changed();

        return true;
    }

    private Prompt.Responder responder(String name, //
                                       Question question) {
        return new Prompt.Responder() {

            @Override
            public void allow() {
                decide(name, question, Answer.ALLOW);
            }

            @Override
            public void deny() {
                decide(name, question, Answer.DENY);
            }

            @Override
            public void dismiss() {
                synchronized (ClientApprovals.this) {
                    if (ClientApprovals.this.open.get(name) == question) {
                        question.shown = false;
                    }
                }
            }
        };
    }

    /// Stores the answer, unless the question was answered already or the list was cleared since.
    private void decide(String name, //
                        Question question,
                        Answer answer) {
        synchronized (this) {
            if (this.open.get(name) != question) {
                return;
            }

            this.open.remove(name);
            Instant now = this.clock.instant();
            this.decided.put(name, answer == Answer.ALLOW ? new State.Approved(now) : new State.Denied(now));
        }

        question.answer.complete(answer);
        changed();
    }

    private void changed() {
        for (Runnable listener : this.listeners) {
            try {
                listener.run();
            }
            catch (RuntimeException _) {
                // A failing listener must not change the list
            }
        }
    }
}
