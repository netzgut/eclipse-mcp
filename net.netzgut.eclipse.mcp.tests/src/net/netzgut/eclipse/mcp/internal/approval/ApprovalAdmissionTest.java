package net.netzgut.eclipse.mcp.internal.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Caller;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;

@NullMarked
class ApprovalAdmissionTest {

    private static final Duration SHORT_WAIT = Duration.ofMillis(300);
    private static final Caller   CLAUDE     = new Caller("claude-code", "2.1", "172.17.0.2");

    /// Answers each question as told, or keeps it open for the test.
    private static final class ScriptedPrompt implements Prompt {

        @Nullable
        String    answer;
        boolean   available = true;
        int       shown;
        @Nullable
        Responder open;

        @Override
        public boolean show(Question question, Responder responder) {
            if (this.available == false) {
                return false;
            }

            this.shown++;
            this.open = responder;
            if ("allow".equals(this.answer)) {
                responder.allow();
            }
            else if ("deny".equals(this.answer)) {
                responder.deny();
            }

            return true;
        }
    }

    private final ScriptedPrompt    prompt    = new ScriptedPrompt();
    private final ClientApprovals   approvals = new ClientApprovals(this.prompt);
    private final AtomicBoolean     enabled   = new AtomicBoolean(true);
    private final ApprovalAdmission admission = new ApprovalAdmission(this.approvals, this.enabled::get, SHORT_WAIT);
    private final List<JsonObject>  progress  = new ArrayList<>();
    private final AtomicBoolean     cancelled = new AtomicBoolean();

    @Nested
    class SettingOff {

        @Test
        void shouldLetEveryCallRunWithoutAsking() {
            // ARRANGE
            ApprovalAdmissionTest.this.enabled.set(false);

            // ACT
            String refusal = ApprovalAdmissionTest.this.admission.refusal(CLAUDE, "get_problems", context());

            // ASSERT
            assertNull(refusal);
            assertEquals(0, ApprovalAdmissionTest.this.prompt.shown);
        }
    }

    @Nested
    class SettingOn {

        @Test
        void shouldRunTheCallOfAnApprovedClient() {
            // ARRANGE
            ApprovalAdmissionTest.this.prompt.answer = "allow";

            // ACT
            String refusal = ApprovalAdmissionTest.this.admission.refusal(CLAUDE, "get_problems", context());

            // ASSERT
            assertNull(refusal);
        }

        @Test
        void shouldRefuseADeniedClientWithoutAskingAgain() {
            // ARRANGE
            ApprovalAdmissionTest.this.prompt.answer = "deny";
            ApprovalAdmissionTest.this.admission.refusal(CLAUDE, "get_problems", context());

            // ACT
            String refusal = ApprovalAdmissionTest.this.admission.refusal(CLAUDE, "build", context());

            // ASSERT
            assertRefusal("claude-code was denied in Eclipse", refusal);
            assertEquals(1, ApprovalAdmissionTest.this.prompt.shown);
        }

        @Test
        void shouldRunTheCallOnceTheUserAllowsIt() throws Exception {
            // ARRANGE
            ApprovalAdmission patient = new ApprovalAdmission(ApprovalAdmissionTest.this.approvals,
                                                              ApprovalAdmissionTest.this.enabled::get,
                                                              Duration.ofSeconds(10));
            CompletableFuture<@Nullable String> call =
                CompletableFuture.supplyAsync(() -> patient.refusal(CLAUDE, "get_problems", context()));
            awaitQuestion();

            // ACT
            openQuestion().allow();

            // ASSERT
            assertNull(call.get(5, TimeUnit.SECONDS));
        }

        @Test
        void shouldRefuseWithARetryHintWhenNobodyAnswers() {
            // ACT
            String refusal = ApprovalAdmissionTest.this.admission.refusal(CLAUDE, "get_problems", context());

            // ASSERT
            assertRefusal("Approval for claude-code is pending in Eclipse. Ask the user to answer the dialog in Eclipse, "
                          + "then retry the call.",
                          refusal);
        }

        @Test
        void shouldReportProgressWhileWaiting() {
            // ACT
            ApprovalAdmissionTest.this.admission.refusal(CLAUDE, "get_problems", context());

            // ASSERT
            assertTrue(ApprovalAdmissionTest.this.progress.isEmpty() == false, "No progress was reported");
            String message =
                ApprovalAdmissionTest.this.progress.getFirst().getAsJsonObject("params").get("message").getAsString();
            assertEquals("Waiting for approval of claude-code in Eclipse", message);
        }

        @Test
        void shouldStopWaitingWhenTheClientGivesUp() {
            // ARRANGE
            ApprovalAdmission patient = new ApprovalAdmission(ApprovalAdmissionTest.this.approvals,
                                                              ApprovalAdmissionTest.this.enabled::get,
                                                              Duration.ofMinutes(5));
            ApprovalAdmissionTest.this.cancelled.set(true);

            // ACT
            long start = System.nanoTime();
            patient.refusal(CLAUDE, "get_problems", context());

            // ASSERT
            assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5, "The call kept waiting");
        }

        @Test
        void shouldRefuseAtOnceWhileTheClientHasTooManyCallsWaiting() throws Exception {
            // ARRANGE
            ApprovalAdmission patient = new ApprovalAdmission(ApprovalAdmissionTest.this.approvals,
                                                              ApprovalAdmissionTest.this.enabled::get,
                                                              Duration.ofSeconds(10),
                                                              1,
                                                              8);
            CountDownLatch waiting = new CountDownLatch(1);
            RequestMeta meta = new RequestMeta("2026-07-28", new JsonObject(), null, new JsonPrimitive("p2"));
            CallContext first = CallContext.of(meta, _ -> waiting.countDown(), () -> false, "172.17.0.2");
            CompletableFuture<@Nullable String> call =
                CompletableFuture.supplyAsync(() -> patient.refusal(CLAUDE, "get_problems", first));
            assertTrue(waiting.await(5, TimeUnit.SECONDS), "The first call did not wait");

            // ACT
            long start = System.nanoTime();
            String refusal = patient.refusal(CLAUDE, "build", context());

            // ASSERT
            assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 2, "The call waited");
            assertRefusal("already waits", refusal);
            openQuestion().allow();
            assertNull(call.get(5, TimeUnit.SECONDS));
        }

        @Test
        void shouldRefuseAtOnceWithoutAWorkbench() {
            // ARRANGE
            ApprovalAdmissionTest.this.prompt.available = false;

            // ACT
            String refusal = ApprovalAdmissionTest.this.admission.refusal(CLAUDE, "get_problems", context());

            // ASSERT
            assertRefusal("Eclipse runs without a workbench", refusal);
        }

        @Test
        void shouldRefuseTheWaitingCallsWhenTheListIsCleared() throws Exception {
            // ARRANGE
            ApprovalAdmission patient = new ApprovalAdmission(ApprovalAdmissionTest.this.approvals,
                                                              ApprovalAdmissionTest.this.enabled::get,
                                                              Duration.ofSeconds(10));
            CompletableFuture<@Nullable String> call =
                CompletableFuture.supplyAsync(() -> patient.refusal(CLAUDE, "get_problems", context()));
            awaitQuestion();

            // ACT
            ApprovalAdmissionTest.this.approvals.clear();

            // ASSERT
            assertRefusal("is pending in Eclipse", call.get(5, TimeUnit.SECONDS));
        }

        @Test
        void shouldNotAdmitAnUnnamedClientFromAnotherAddress() {
            // ARRANGE
            ApprovalAdmissionTest.this.prompt.answer = "allow";
            ApprovalAdmissionTest.this.admission.refusal(new Caller(Caller.UNNAMED, null, "127.0.0.1"),
                                                         "get_problems",
                                                         context());

            // ACT
            ApprovalAdmissionTest.this.admission.refusal(new Caller(Caller.UNNAMED, null, "10.0.0.9"),
                                                         "build",
                                                         context());

            // ASSERT
            assertEquals(2, ApprovalAdmissionTest.this.prompt.shown);
        }
    }

    private void awaitQuestion() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (this.prompt.open == null && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    private Prompt.Responder openQuestion() {
        Prompt.Responder responder = this.prompt.open;
        if (responder == null) {
            throw new AssertionError("No question was shown");
        }

        return responder;
    }

    private CallContext context() {
        RequestMeta meta = new RequestMeta("2026-07-28", new JsonObject(), null, new JsonPrimitive("p1"));
        return CallContext.of(meta, this.progress::add, this.cancelled::get, "172.17.0.2");
    }

    private static void assertRefusal(String expected, @Nullable String refusal) {
        assertTrue(refusal != null && refusal.contains(expected), String.valueOf(refusal));
    }
}
