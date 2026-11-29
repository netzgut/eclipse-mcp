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
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.Caller;

/// The clients the user approved or denied, and the questions still open, by [Client]: name and address.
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
        CLEARED,
        /// The user closed the question without an answer. The next call asks again.
        DISMISSED
    }

    /// How many questions may be open at once. A client that would open another is refused at once, so a process
    /// that declares ever new names cannot stack dialogs in Eclipse.
    public static final int MAX_OPEN = 3;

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

        /// [#MAX_OPEN] questions are open already, so none is shown for this client.
        record Busy() implements State {
        }
    }

    /// A client as approvals tell clients apart: by the name it declared and the address it calls from. Any process can
    /// declare any name, so an approval for one address does not admit the same name from another. A client that
    /// declared no name is kept apart from one that declared the name `unnamed`.
    ///
    /// @param named whether the client declared a name
    /// @param address the address it calls from, absent when the transport did not tell
    public record Client(String name, //
                         boolean named,
                         @Nullable String address) {

        public static Client of(Caller caller) {
            return new Client(caller.name(), caller.isUnnamed() == false, caller.remoteAddress());
        }
    }

    /// An approved or denied client, for display.
    public record Entry(Client client, //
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
    private final Map<Client, State>    decided   = new LinkedHashMap<>();
    private final Map<Client, Question> open      = new LinkedHashMap<>();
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
        Client client = Client.of(caller);
        Question question;
        synchronized (this) {
            State known = this.decided.get(client);
            if (known != null) {
                return known;
            }

            Question existing = this.open.get(client);
            if (existing == null && this.open.size() >= MAX_OPEN) {
                return new State.Busy();
            }

            question = this.open.computeIfAbsent(client, _ -> new Question());
            if (question.shown) {
                return new State.Pending(question.answer);
            }

            question.shown = true;
        }

        boolean shown = this.prompt.show(new Prompt.Question(caller, target), responder(client, question));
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
    public boolean revoke(Client client) {
        return forget(client, State.Approved.class);
    }

    /// Makes a denied client unknown, so its next call asks again.
    ///
    /// @return false when the client was not denied
    public boolean lift(Client client) {
        return forget(client, State.Denied.class);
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
        this.decided.forEach((client, state) -> {
            switch (state) {
                case State.Approved(Instant since) -> entries.add(new Entry(client, true, since));
                case State.Denied(Instant since) -> entries.add(new Entry(client, false, since));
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

    private boolean forget(Client client, //
                           Class<? extends State> kind) {
        synchronized (this) {
            if (kind.isInstance(this.decided.get(client)) == false) {
                return false;
            }

            this.decided.remove(client);
        }

        changed();

        return true;
    }

    private Prompt.Responder responder(Client name, //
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
                    if (ClientApprovals.this.open.get(name) != question) {
                        return;
                    }

                    ClientApprovals.this.open.remove(name);
                }

                question.answer.complete(Answer.DISMISSED);
            }
        };
    }

    /// Stores the answer, unless the question was answered already or the list was cleared since.
    private void decide(Client name, //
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
