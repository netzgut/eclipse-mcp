package net.netzgut.eclipse.mcp.internal.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.protocol.Caller;

@NullMarked
class ClientApprovalsTest {

    private static final Instant NOW    = Instant.parse("2026-11-29T10:00:00Z");
    private static final Caller  CLAUDE = new Caller("claude-code", "2.1", "172.17.0.2");

    /// Records the questions and keeps their responders for the test to answer.
    private static final class RecordingPrompt implements Prompt {

        final List<Question>  questions  = new ArrayList<>();
        final List<Responder> responders = new ArrayList<>();
        boolean               available  = true;

        @Override
        public boolean show(Question question, Responder responder) {
            if (this.available == false) {
                return false;
            }

            this.questions.add(question);
            this.responders.add(responder);

            return true;
        }

        Responder last() {
            return this.responders.getLast();
        }
    }

    private final RecordingPrompt prompt    = new RecordingPrompt();
    private final ClientApprovals approvals = new ClientApprovals(this.prompt, Clock.fixed(NOW, ZoneOffset.UTC));

    @Nested
    class Asking {

        @Test
        void shouldShowAQuestionForAnUnknownClient() {
            // ACT
            ClientApprovals.State state = ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");

            // ASSERT
            assertInstanceOf(ClientApprovals.State.Pending.class, state);
            assertEquals(List.of(new Prompt.Question(CLAUDE, "get_problems")),
                         ClientApprovalsTest.this.prompt.questions);
        }

        @Test
        void shouldShowOneQuestionForTwoCallsOfOneClient() {
            // ARRANGE
            ClientApprovals.State first = ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");

            // ACT
            ClientApprovals.State second = ClientApprovalsTest.this.approvals.ask(CLAUDE, "build");

            // ASSERT
            assertEquals(1, ClientApprovalsTest.this.prompt.questions.size());
            assertEquals(pending(first).answer(), pending(second).answer());
        }

        @Test
        void shouldAskAgainAfterTheQuestionWasClosedWithoutAnAnswer() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().dismiss();

            // ACT
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "build");

            // ASSERT
            assertEquals(2, ClientApprovalsTest.this.prompt.questions.size());
        }

        @Test
        void shouldBeUnavailableWithoutAPrompt() {
            // ARRANGE
            ClientApprovalsTest.this.prompt.available = false;

            // ACT
            ClientApprovals.State state = ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");

            // ASSERT
            assertInstanceOf(ClientApprovals.State.Unavailable.class, state);
        }
    }

    @Nested
    class Answers {

        @Test
        void shouldApproveTheClientAndAnswerTheWaitingCalls() {
            // ARRANGE
            ClientApprovals.State waiting = ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");

            // ACT
            ClientApprovalsTest.this.prompt.last().allow();

            // ASSERT
            assertEquals(ClientApprovals.Answer.ALLOW, pending(waiting).answer().getNow(null));
            assertEquals(new ClientApprovals.State.Approved(NOW),
                         ClientApprovalsTest.this.approvals.ask(CLAUDE, "build"));
            assertEquals(1, ClientApprovalsTest.this.prompt.questions.size());
        }

        @Test
        void shouldDenyTheClientWithoutAskingAgain() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");

            // ACT
            ClientApprovalsTest.this.prompt.last().deny();

            // ASSERT
            assertEquals(new ClientApprovals.State.Denied(NOW),
                         ClientApprovalsTest.this.approvals.ask(CLAUDE, "build"));
            assertEquals(1, ClientApprovalsTest.this.prompt.questions.size());
        }

        @Test
        void shouldKeepTheFirstAnswer() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().allow();

            // ACT
            ClientApprovalsTest.this.prompt.last().deny();

            // ASSERT
            assertEquals(List.of(new ClientApprovals.Entry(ClientApprovals.Client.of(CLAUDE), true, NOW)),
                         ClientApprovalsTest.this.approvals.entries());
        }

        @Test
        void shouldKeepClientsApart() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().allow();

            // ACT
            ClientApprovals.State other =
                ClientApprovalsTest.this.approvals.ask(new Caller("opencode", "1", null), "build");

            // ASSERT
            assertInstanceOf(ClientApprovals.State.Pending.class, other);
            assertEquals(2, ClientApprovalsTest.this.prompt.questions.size());
        }
    }

    @Nested
    class Limits {

        @Test
        void shouldRefuseANewQuestionWhileThreeAreOpen() {
            // ARRANGE
            for (String name : List.of("a", "b", "c")) {
                ClientApprovalsTest.this.approvals.ask(new Caller(name, "1", null), "build");
            }

            // ACT
            ClientApprovals.State fourth = ClientApprovalsTest.this.approvals.ask(new Caller("d", "1", null), "build");

            // ASSERT
            assertInstanceOf(ClientApprovals.State.Busy.class, fourth);
            assertEquals(3, ClientApprovalsTest.this.prompt.questions.size());
        }

        @Test
        void shouldAnswerTheWaitingCallsAndFreeTheSlotWhenAQuestionIsClosedWithoutAnAnswer() {
            // ARRANGE
            ClientApprovals.State.Pending waiting = assertInstanceOf(ClientApprovals.State.Pending.class,
                                                                     ClientApprovalsTest.this.approvals.ask(CLAUDE,
                                                                                                            "build"));

            // ACT
            ClientApprovalsTest.this.prompt.last().dismiss();

            // ASSERT
            assertEquals(ClientApprovals.Answer.DISMISSED, waiting.answer().getNow(null));
        }
    }

    @Nested
    class TellingClientsApart {

        @Test
        void shouldAskAgainForTheSameNameFromAnotherAddress() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().allow();

            // ACT
            ClientApprovals.State other =
                ClientApprovalsTest.this.approvals.ask(new Caller("claude-code", "2.1", "10.0.0.9"), "build");

            // ASSERT
            assertInstanceOf(ClientApprovals.State.Pending.class, other);
        }

        @Test
        void shouldKeepANamelessClientApartFromOneNamedUnnamed() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(new Caller(Caller.UNNAMED, null, "127.0.0.1"), "get_problems");
            ClientApprovalsTest.this.prompt.last().allow();

            // ACT
            ClientApprovals.State named =
                ClientApprovalsTest.this.approvals.ask(new Caller(Caller.UNNAMED, "1", "127.0.0.1"), "build");

            // ASSERT
            assertInstanceOf(ClientApprovals.State.Pending.class, named);
        }
    }

    @Nested
    class TheList {

        @Test
        void shouldMakeARevokedClientAskAgain() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().allow();

            // ACT
            boolean revoked = ClientApprovalsTest.this.approvals.revoke(ClientApprovals.Client.of(CLAUDE));

            // ASSERT
            assertTrue(revoked);
            assertInstanceOf(ClientApprovals.State.Pending.class,
                             ClientApprovalsTest.this.approvals.ask(CLAUDE, "build"));
        }

        @Test
        void shouldNotRevokeADeniedClient() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().deny();

            // ACT
            boolean revoked = ClientApprovalsTest.this.approvals.revoke(ClientApprovals.Client.of(CLAUDE));

            // ASSERT
            assertFalse(revoked);
            assertEquals(new ClientApprovals.State.Denied(NOW),
                         ClientApprovalsTest.this.approvals.ask(CLAUDE, "build"));
        }

        @Test
        void shouldMakeALiftedClientAskAgain() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().deny();

            // ACT
            boolean lifted = ClientApprovalsTest.this.approvals.lift(ClientApprovals.Client.of(CLAUDE));

            // ASSERT
            assertTrue(lifted);
            assertInstanceOf(ClientApprovals.State.Pending.class,
                             ClientApprovalsTest.this.approvals.ask(CLAUDE, "build"));
        }

        @Test
        void shouldForgetEveryClientAndAnswerTheWaitingCallsWhenCleared() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            ClientApprovalsTest.this.prompt.last().allow();
            ClientApprovals.State waiting =
                ClientApprovalsTest.this.approvals.ask(new Caller("opencode", "1", null), "build");

            // ACT
            ClientApprovalsTest.this.approvals.clear();

            // ASSERT
            assertEquals(List.of(), ClientApprovalsTest.this.approvals.entries());
            assertEquals(ClientApprovals.Answer.CLEARED, pending(waiting).answer().getNow(null));
        }

        @Test
        void shouldIgnoreAnAnswerToAQuestionFromBeforeTheClear() {
            // ARRANGE
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");
            Prompt.Responder old = ClientApprovalsTest.this.prompt.last();
            ClientApprovalsTest.this.approvals.clear();

            // ACT
            old.allow();

            // ASSERT
            assertEquals(List.of(), ClientApprovalsTest.this.approvals.entries());
        }

        @Test
        void shouldTellListenersAboutEveryChange() {
            // ARRANGE
            List<String> seen = new ArrayList<>();
            ClientApprovalsTest.this.approvals.addListener(() -> seen.add("changed"));
            ClientApprovalsTest.this.approvals.ask(CLAUDE, "get_problems");

            // ACT
            ClientApprovalsTest.this.prompt.last().allow();
            ClientApprovalsTest.this.approvals.revoke(ClientApprovals.Client.of(CLAUDE));

            // ASSERT
            assertEquals(List.of("changed", "changed"), seen);
        }
    }

    private static ClientApprovals.State.Pending pending(ClientApprovals.State state) {
        return assertInstanceOf(ClientApprovals.State.Pending.class, state);
    }
}
